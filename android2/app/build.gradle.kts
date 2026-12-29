import java.security.MessageDigest
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.magnity.viewer"
    compileSdk = 35

    defaultConfig {
        // own domain (delphicchen.github.io), not the vendor's: com.magnity.viewer up to 2.13.3.
        // Code keeps the com.magnity.viewer namespace — only the installed id changed.
        applicationId = "io.github.delphicchen.openthermal"
        minSdk = 29
        targetSdk = 35
        versionCode = 144
        versionName = "2.28-test5"
        ndk { abiFilters += "arm64-v8a" }
        externalNativeBuild {
            cmake { arguments += listOf("-DANDROID_STL=c++_shared") }
        }
    }

    ndkVersion = "27.0.12077973"
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    androidResources {
        // model files stay stored: ncnn and LiteRT map them straight from the APK. The per-SoC
        // Snapdragon ones (packed as xz) and the 320x240 / 384x288 canvas ones (`.npu`, deflated) are
        // unpacked at first use (LiteRtSr.load).
        // Native libraries are deflated since 2.17.20 (useLegacyPackaging below extracts them
        // at install anyway; storing them was for a 7z'd test APK's 30 MB upload limit).
        noCompress += listOf("param", "bin", "tflite", "xz")
    }

    defaultConfig.manifestPlaceholders["appLabel"] = "LibreTherm"

    // Snapdragon NPU (PLAN_NPU_SR.md, stage 2): Qualcomm's QAIRT libraries and the SR models
    // compiled ahead of time per SoC, made by tools/qnn_prepare.py into app/qnn/ — never
    // committed (Qualcomm AI Stack License: object code inside an application only). Without
    // that directory the app builds as before, with no Snapdragon NPU. Releases come in two
    // APKs (README: which APK; tools/build_release_apks.sh): the Snapdragon one with them, and
    // the general one without (`-Plibretherm.snapdragon=false`), about half the size.
    if (findProperty("libretherm.snapdragon") != "false") {
        sourceSets["main"].jniLibs.srcDir("qnn/jniLibs")
        sourceSets["main"].assets.srcDir("qnn/assets")
        // no micro SR model in the Snapdragon APK (2.17.19): it is for phones too slow for lite
        // at 256×192, and an 8 Gen 2+ never is — the size menu greys it out there. Only when
        // app/qnn/ is there, so a build from source without it keeps micro.
        // Nor the plain .tflite / .npu models, which only MediaTek phones compile (2.19): the two medium
        // fp32 ones stay as the AI speed test's reference.
        if (file("qnn/jniLibs").exists())
            androidResources.ignoreAssetsPatterns += listOf("model-micro", "thermal_sr_micro_*",
                "*.npu", "*_a16w8.tflite", "align_30x40_fp32.tflite", "align_wide_fp32.tflite", "*x192_fp32.tflite", "*x256_fp32.tflite",
                "*light_160x120_fp32.tflite", "*light_120x160_fp32.tflite", "thermal_sr_160x120_fp32.tflite", "thermal_sr_120x160_fp32.tflite",
                "*lite_160x120_fp32.tflite", "*lite_120x160_fp32.tflite")
    }

    // Publishing: releases are the `release` build type (tools/build_release_apks.sh). Not
    // debuggable: ART runs the app's Kotlin noticeably faster (Xiaomi 14T Pro + MAG160: UI
    // thread −30 %, pre-processing 4 → 1 ms a frame). Gradle signs it with the debug key;
    // from 2.17.15 the script re-signs the published APKs with LibreTherm's release key,
    // rotated from that debug key (tools/sign_release.sh), so older installs update in place.

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug")
        }
        // Side-by-side test build: own application id, so it installs next to the stable
        // app (separate settings and model dir) and is labelled "LibreTherm β".
        create("beta") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".beta"
            versionNameSuffix = "-beta"
            manifestPlaceholders["appLabel"] = "LibreTherm β"
            matchingFallbacks += listOf("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
        // LiteRT 2.4.1 (NPU probe) is built with Kotlin 2.4; ours is 2.0 — we only call its
        // plain methods / enums, which read fine without the metadata version check
        freeCompilerArgs += "-Xskip-metadata-version-check"
    }
    buildFeatures { compose = true }
    // lintVitalAnalyzeRelease crashes inside lint's Kotlin analysis ("Found class
    // KaCallableMemberCall, but interface was expected") — a lint bug, not a finding
    lint { checkReleaseBuilds = false }
    packaging {
        // the AC020 SDK ships its own libc++_shared (older NDK); ours from CMake wins
        jniLibs.pickFirsts += "**/libc++_shared.so"
        // both InfiRay SDKs (AC020, IRUVC) ship an LLVM OpenMP runtime; one copy is packaged
        jniLibs.pickFirsts += "**/libomp.so"
        // Huawei NPU runtime inside the AC020 AAR: no other library links or names it
        // (readelf DT_NEEDED + strings) — 2.5 MB. libopencv_java4 / libMNN* must stay:
        // libAC020sdk.so lists them as DT_NEEDED.
        jniLibs.excludes += listOf("**/libcpucl.so", "**/libhcl.so")
        // the Guide (MobIR) and AC020 AARs both ship a libyuv.so; either copy exports what
        // the other's users import (checked with nm), so one is packaged
        jniLibs.pickFirsts += "**/libyuv.so"
        // LiteRT finds the MediaTek NPU dispatch / compiler plugin by listing a directory
        // (Environment DispatchLibraryDir): the .so files must be extracted at install
        // (PLAN_NPU_SR.md)
        jniLibs.useLegacyPackaging = true
        // dex deflated too (minSdk 29 stores it by default, for Play's own download
        // compression): APKs here are downloaded as they are, 26 → 9 MB (2.17.20)
        dex.useLegacyPackaging = true
        // Qualcomm's libraries go in as shipped: the Hexagon (DSP) skeletons are not ARM code
        // and are not to be stripped, nor are the others altered
        jniLibs.keepDebugSymbols += listOf("**/libQnn*.so", "**/libqc_litert_dispatch.so")
    }
}

// ---- supply chain (docs/SUPPLY_CHAIN.md) --------------------------------------------------
// Vendor SDKs come from module vendors and users. Every vendor binary must match its hash in
// ../vendor-blobs.sha256, and the merged manifest may hold only the permissions in
// permissions.txt (no INTERNET); either check failing stops the build.

val verifyVendorBlobs by tasks.registering {
    val root = rootProject.projectDir
    val list = File(root, "vendor-blobs.sha256")
    val dirs = listOf("app/libs", "lib", "app/src/main/jniLibs", "app/qnn/jniLibs").map { File(root, it) }
    val exts = setOf("aar", "so", "a", "jar")
    val stamp = layout.buildDirectory.file("supply-chain/vendor-blobs.ok")
    inputs.file(list)
    dirs.forEach { d -> inputs.files(fileTree(d) { exts.forEach { include("**/*.$it") } }) }
    outputs.file(stamp)
    doLast {
        fun sha256(f: File): String {
            val md = MessageDigest.getInstance("SHA-256")
            f.inputStream().use { s ->
                val buf = ByteArray(1 shl 16)
                while (true) { val n = s.read(buf); if (n < 0) break; md.update(buf, 0, n) }
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        }
        // An AAR or jar can bring code that runs on this machine during the build: a lint.jar
        // (lint loads its checks in lintVital, part of assembleRelease) or an annotation
        // processor. No vendor SDK needs either, so one showing up stops the build even when
        // its hash is listed.
        val services = setOf(
            "META-INF/services/javax.annotation.processing.Processor",
            "META-INF/services/com.android.tools.lint.client.api.IssueRegistry",
        )
        fun buildTimeCode(f: File): List<String> = ZipFile(f).use { z ->
            z.entries().asSequence().flatMap { e ->
                val n = e.name
                when {
                    n == "lint.jar" || n.endsWith("/lint.jar") || n in services -> listOf(n)
                    n.endsWith(".jar") -> ZipInputStream(z.getInputStream(e)).use { j ->
                        generateSequence { j.nextEntry }.map { it.name }
                            .filter { it in services }.map { "$n!/$it" }.toList()
                    }
                    else -> emptyList()
                }.asSequence()
            }.toList()
        }
        val want = list.readLines().map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .associate { it.substringAfter(" ").trim() to it.substringBefore(" ") }
        val bad = mutableListOf<String>()
        dirs.filter { it.isDirectory }.forEach { d ->
            d.walkTopDown().filter { it.isFile && it.extension in exts }.forEach { f ->
                val rel = f.relativeTo(root).invariantSeparatorsPath
                val sum = sha256(f)
                when (val w = want[rel]) {
                    sum -> {}
                    null -> bad += "not listed: $rel  ($sum)"
                    else -> bad += "changed:    $rel  (now $sum, listed $w)"
                }
                if (f.extension == "aar" || f.extension == "jar")
                    buildTimeCode(f).forEach { bad += "build-time code: $rel  ($it)" }
            }
        }
        if (bad.isNotEmpty()) throw GradleException(
            "vendor binaries differ from vendor-blobs.sha256 — check them before you list " +
                "them (docs/SUPPLY_CHAIN.md):\n  " + bad.joinToString("\n  "))
        stamp.get().asFile.apply { parentFile.mkdirs(); writeText("ok\n") }
    }
}
tasks.named("preBuild") { dependsOn(verifyVendorBlobs) }

/** Compares the uses-permission names of a merged manifest with permissions.txt. */
abstract class CheckPermissions : DefaultTask() {
    @get:InputFile abstract val manifest: RegularFileProperty
    @get:InputFile abstract val allowed: RegularFileProperty
    @get:Input abstract val appId: Property<String>
    @get:OutputFile abstract val stamp: RegularFileProperty

    @TaskAction fun run() {
        val have = Regex("""<uses-permission(?:-sdk-23)?\s[^>]*android:name="([^"]+)"""")
            .findAll(manifest.get().asFile.readText()).map { it.groupValues[1] }.toSortedSet()
        val want = allowed.get().asFile.readLines().map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .map { it.replace("\${applicationId}", appId.get()) }.toSortedSet()
        val msg = mutableListOf<String>()
        if ("android.permission.INTERNET" in have) msg += "INTERNET is not allowed: a library " +
            "added it (build/outputs/logs/manifest-merger-*-report.txt names it); strip it with " +
            "tools:node=\"remove\" in AndroidManifest.xml, or drop the library"
        (have - want).forEach { msg += "new:  $it" }
        (want - have).forEach { msg += "gone: $it" }
        if (msg.isNotEmpty()) throw GradleException(
            "merged manifest permissions differ from app/permissions.txt — update the list only " +
                "once you know which library asks and why (docs/SUPPLY_CHAIN.md):\n  " +
                msg.joinToString("\n  "))
        stamp.get().asFile.apply { parentFile.mkdirs(); writeText(have.joinToString("\n") + "\n") }
    }
}

androidComponents {
    onVariants { variant ->
        val cap = variant.name.replaceFirstChar { it.uppercase() }
        val check = tasks.register<CheckPermissions>("check${cap}Permissions") {
            manifest.set(variant.artifacts.get(com.android.build.api.artifact.SingleArtifact.MERGED_MANIFEST))
            allowed.set(layout.projectDirectory.file("permissions.txt"))
            appId.set(variant.applicationId)
            stamp.set(layout.buildDirectory.file("supply-chain/permissions-${variant.name}.txt"))
        }
        tasks.matching { it.name == "assemble$cap" || it.name == "install$cap" }
            .configureEach { dependsOn(check) }
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.10.01")
    implementation(composeBom)
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.core:core-ktx:1.15.0")
    // visible-camera fusion: phone camera luma stream via CameraX ImageAnalysis
    implementation("androidx.camera:camera-core:1.4.1")
    implementation("androidx.camera:camera-camera2:1.4.1")
    implementation("androidx.camera:camera-lifecycle:1.4.1")
    // InfiRay Tiny2C (AC020 UVC) — vendor SDK 1.1.5 from Tiny-2C/SDK/Android/sdk/
    implementation(files("libs/ac020/libAC020sdk_USB_IR_UVC_1.1.5.aar",
                         "libs/ac020/libcommon_1.2.0_2409191614.aar",
                         "libs/ac020/libirutils_1.2.1.aar"))
    // InfiRay Tiny1C / Tiny1B (IRUVC) — vendor SDK 1.4.2 from Tiny1C-SDK.zip
    implementation(files("libs/iruvc/libusbirsdk_1.4.2_2407111936_standard.aar"))
    // Guide Sensmart MobIR 2S / 2T (ZX05A) — zm04c AAR from the ZM11A Android SDK 1.5.0.6
    implementation(files("libs/guide/zm04c_v2.0.24_20251114_release.aar"))
    // NPU probe (PLAN_NPU_SR.md): LiteRT CompiledModel + the MediaTek NeuroPilot runtime
    // (dispatch + on-device compiler plugin; it uses the phone's own NeuroPilot libraries)
    implementation("com.google.ai.edge.litert:litert:2.4.1")
    implementation("org.tukaani:xz:1.10")          // XZ for Java (0BSD): the Snapdragon model packs
    implementation("com.google.ai.edge.litert:litert-npu-runtime-mediatek:2.4.1")
    // LiteRT's GPU engine (OpenCL, 3.4 MB): Thermal SR on phones without a usable NPU. Not in
    // the Snapdragon APK, which leaves out the plain models it runs
    if (findProperty("libretherm.snapdragon") == "false" || !file("qnn/jniLibs").exists())
        implementation("com.google.ai.edge.litert:litert-gpu:2.4.1")
}
