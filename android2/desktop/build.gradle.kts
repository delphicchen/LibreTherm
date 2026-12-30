import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.jetbrains.kotlin.gradle.plugin.KotlinPlatformType
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

plugins {
    kotlin("jvm") version "2.0.21"
    id("org.jetbrains.kotlin.plugin.compose") version "2.0.21"
    id("org.jetbrains.compose") version "1.7.3"
}

group = "io.github.delphicchen.openthermal"
version = "0.3.22"

/** The phone app's sources: only the platform-free pipeline files below are compiled here. */
val phoneSrc = "../app/src/main/java"

kotlin {
    jvmToolchain(21)
    sourceSets["main"].kotlin.apply {
        srcDir(phoneSrc)
        include(
            "com/magnity/desktop/**",
            "android/**",                     // stand-ins for the Android classes the phone sources name
            "com/magnity/viewer/usb/ThermalSourcesDesktop.kt",   // ThermalSources: the desktop's own
            "com/magnity/viewer/pipeline/Palettes.kt",
            "com/magnity/viewer/pipeline/ImageOps.kt",
            "com/magnity/viewer/pipeline/TemporalDenoise.kt",
            "com/magnity/viewer/pipeline/TempUnit.kt",      // °C / °F, display only
            "com/magnity/viewer/pipeline/FlatField.kt",     // a bigger lens's ring, per camera
            "com/magnity/viewer/pipeline/DetailEnhance.kt",
            "com/magnity/viewer/pipeline/AutoDisplay.kt",   // auto range glide, AUTO γ
            "com/magnity/viewer/ui/SettingsKit.kt",         // the settings cards, sliders, switches
            "com/magnity/viewer/media/MgtFormat.kt",        // the .mgt format, read and written
            // the HIK 4117 (Hik) and Seek Compact/PRO (Seek), on the Android USB stand-ins (android/hardware/usb)
            "com/magnity/viewer/usb/ThermalSource.kt",
            "com/magnity/viewer/usb/Hik4117Source.kt",
            "com/magnity/viewer/usb/ThermalMasterSource.kt",     // Thermal Master P3 / P1 (TmSource)
            "com/magnity/viewer/usb/ThermalMasterProtocol.kt",
            "com/magnity/viewer/usb/SeekProtocol.kt",
            "com/magnity/viewer/usb/SeekSource.kt",
        )
    }
    // Tests (`./gradlew test`, src/test/kotlin): the shared pipeline as compiled above, plus
    // phone-only files that are plain Kotlin (fusion calibration, measurements).
    sourceSets["test"].kotlin.apply {
        srcDir(phoneSrc)
        include(
            "com/magnity/**/*Test.kt",
            "com/magnity/viewer/pipeline/FusionCalibration.kt",
            "com/magnity/viewer/pipeline/Measure.kt",
            "com/magnity/viewer/pipeline/ModelPack.kt",      // the Snapdragon model packs
            "com/magnity/viewer/pipeline/NpuCanvas.kt",      // which NPU model a frame shape runs on
            "com/magnity/viewer/pipeline/VisiblePhoto.kt",   // the photo saved with a fused one
            "com/magnity/viewer/pipeline/FusionTurn.kt",
            "com/magnity/viewer/pipeline/EdgeGate.kt",
            "com/magnity/viewer/pipeline/LatestOnly.kt",
            "com/magnity/viewer/usb/X3Frames.kt",            // what the Thermal Master X3 sends
            "com/magnity/viewer/usb/X3Calibration.kt",       // the user's temperature points for it
            "com/magnity/viewer/usb/RawPictures.kt",         // and its pictures as a .zip
        )
    }
}

/** Windows build from this Linux machine (windowsDist): the same jars with skiko's Windows natives. */
val windowsRuntime: Configuration by configurations.creating {
    isCanBeConsumed = false
    // resolved as the JVM runtime classpath is (skiko also publishes an Android variant)
    attributes {
        attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME))
        attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category.LIBRARY))
        attribute(TargetJvmEnvironment.TARGET_JVM_ENVIRONMENT_ATTRIBUTE, objects.named(TargetJvmEnvironment.STANDARD_JVM))
        attribute(KotlinPlatformType.attribute, KotlinPlatformType.jvm)
    }
}

dependencies {
    implementation(compose.desktop.common)
    implementation(compose.material3)
    runtimeOnly(compose.desktop.currentOs)
    windowsRuntime(compose.desktop.windows_x64)
    windowsRuntime(compose.material3)
    testImplementation(kotlin("test"))
    testImplementation("org.tukaani:xz:1.10")            // ModelPack.kt, as in the phone app
}

tasks.test {
    useJUnitPlatform()
    testLogging { events("failed"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
}

/** A full JDK 21 with jmods (jpackage / jlink): -PjdkLinux=…, -PjdkWindows=… (PLAN_DESKTOP.md). */
val jdkLinux = providers.gradleProperty("jdkLinux").orNull
val jdkWindows = providers.gradleProperty("jdkWindows").orNull

/** What the app needs of the JDK (compose's suggestRuntimeModules, plus prefs). */
val runtimeModules = listOf("java.base", "java.desktop", "java.prefs", "java.logging", "java.management",
                            "java.naming", "jdk.unsupported", "jdk.crypto.ec", "jdk.accessibility", "jdk.zipfs")

compose.desktop {
    application {
        mainClass = "com.magnity.desktop.MainKt"
        jdkLinux?.let { javaHome = it }
        nativeDistributions {
            targetFormats(TargetFormat.Deb)
            packageName = "LibreTherm"
            packageVersion = project.version.toString()
            description = "Thermal camera viewer"
            vendor = "LibreTherm"
            modules(*runtimeModules.toTypedArray())
            linux { shortcut = true; menuGroup = "Graphics"; iconFile.set(project.file("src/main/resources/icon.png")) }
            appResourcesRootDir.set(layout.buildDirectory.dir("app-res"))   // legal/ (appLegal)
        }
    }
}

/** The camera library (native/, UvcRaw): Linux with this machine's g++, Windows with MinGW-w64
 *  in Docker; both ride in the jar under /native/<os>-x64/, so either OS's build has both. */
val nativeOut = layout.buildDirectory.dir("native-res/native")
fun nativeTask(os: String, jdk: () -> String?) = tasks.register<Exec>("native${os.replaceFirstChar { it.uppercase() }}") {
    dependsOn("winMlFetch")
    inputs.files(fileTree("native") { exclude("*/third_party/**", "*/build*/**") })
    inputs.files("../app/src/main/cpp/sr_core.h", "../app/src/main/cpp/v8_align.h", "../app/src/main/cpp/row_pool.h",
                 "../app/src/main/cpp/frame_interp.cpp")
    outputs.dir(nativeOut.map { it.dir("$os-x64") })
    doFirst { require(jdk() != null) { "pass -PjdkLinux=… -PjdkWindows=… (their include/ has jni.h)" } }
    executable = "sh"
    argumentProviders.add(CommandLineArgumentProvider {
        listOf("native/build.sh", os, jdk() ?: "", nativeOut.get().asFile.path)
    })
}
/** Windows ML's run time and headers (WinMl.kt): the headers for both systems' builds, the DLLs
 *  beside the jars of the Windows package. */
val winMlDir = file("native/sr/third_party/winml")
val winMlFetch = tasks.register<Exec>("winMlFetch") {
    onlyIf { !File(winMlDir, "bin/onnxruntime.dll").isFile || !File(winMlDir, "include/onnxruntime_c_api.h").isFile }
    commandLine("sh", "native/sr/fetch_winml.sh")
}
val nativeLinux = nativeTask("linux") { jdkLinux }
val nativeWindows = nativeTask("windows") { jdkWindows }
sourceSets["main"].resources.srcDir(layout.buildDirectory.dir("native-res"))
/** Thermal SR, into the jar under /sr/ (ThermalSr): v8, v8c's full model for 160×120; v8t, the one
 *  for 256×192 (the graphs take any size) — the phone's until 2.25, models/v8c; it runs v9 since,
 *  which needs the averaged picture as well — and v6's medium / lite versions from the phone's APK. */
val srModels = tasks.register<Sync>("srModels") {
    from("models/v8c") {
        include("thermal_160x120_fp16.param", "thermal_160x120_fp16.bin")
        rename("thermal_(.*)", "thermal_v8_$1")
    }
    from("models/v8c") {
        include("thermal_256x192_fp16.param", "thermal_256x192_fp16.bin")
        rename("thermal_(.*)", "thermal_v8t_$1")
    }
    from("../app/src/main/assets/model-medium") {
        include("thermal_160x120_fp16.param", "thermal_160x120_fp16.bin")
        rename("thermal_(.*)", "thermal_v6medium_$1")
    }
    from("../app/src/main/assets/model-lite") {
        include("thermal_160x120_fp16.param", "thermal_160x120_fp16.bin")
        rename("thermal_(.*)", "thermal_v6lite_$1")
    }
    into(layout.buildDirectory.dir("sr-res/sr"))
}
sourceSets["main"].resources.srcDir(layout.buildDirectory.dir("sr-res"))
/** `./gradlew test` alone: the tests need no native library or model in the jar. */
val testsOnly = gradle.startParameter.taskNames.let { t ->
    val tasks = t.filterIndexed { i, s -> !s.startsWith("-") && (i == 0 || t[i - 1] != "--tests") }
    tasks.isNotEmpty() && tasks.all { it == "test" || it.endsWith(":test") }
}
tasks.processResources { if (!testsOnly) dependsOn(nativeLinux, nativeWindows, srModels) }

/** version.txt in the jar (AppInfo): the Windows package has no jpackage property to ask. */
val versionFile = tasks.register("versionFile") {
    val v = project.version.toString(); val out = layout.buildDirectory.dir("version-res")
    inputs.property("version", v); outputs.dir(out)
    doLast { out.get().file("version.txt").asFile.writeText(v) }
}
sourceSets["main"].resources.srcDir(versionFile)

/** The bundled libraries' licences and THIRD_PARTY_NOTICES.md: legal/ in every package. */
val appLegal = tasks.register<Sync>("appLegal") {
    from("packaging/legal")
    from("../THIRD_PARTY_NOTICES.md")
    dependsOn("openVinoFetch")
    from("native/sr/third_party/openvino/licenses") { rename { "openvino-$it" } }
    dependsOn("winMlFetch")
    from("native/sr/third_party/winml/licenses") { rename { "windows-ml-$it" } }
    into(layout.buildDirectory.dir("app-res/common/legal"))
}
/** OpenVINO's libraries (OpenVino.kt), one OS's in each package: Linux's among the app
 *  resources, Windows' beside the jars. */
val openVinoDir = file("native/sr/third_party/openvino")
val openVinoFetch = tasks.register<Exec>("openVinoFetch") {
    onlyIf { !File(openVinoDir, "windows/openvino_c.dll").isFile || !File(openVinoDir, "licenses/LICENSE").isFile }
    commandLine("sh", "native/sr/fetch_openvino.sh")
}
val openVinoLinux = tasks.register<Sync>("openVinoLinux") {
    dependsOn(openVinoFetch)
    from("native/sr/third_party/openvino/linux")
    into(layout.buildDirectory.dir("app-res/linux-x64/openvino"))
}
tasks.matching { it.name == "prepareAppResources" }.configureEach { dependsOn(appLegal, openVinoLinux) }

/** Linux: the app image (createDistributable) as a tar.gz. */
tasks.register<Tar>("linuxTarGz") {
    dependsOn("createDistributable")
    from(layout.buildDirectory.dir("compose/binaries/main/app"))
    archiveFileName.set("LibreTherm-desktop-${project.version}-linux-x64.tar.gz")
    destinationDirectory.set(layout.buildDirectory.dir("dist"))
    compression = Compression.GZIP
}

/**
 * Linux: the .deb (packageDeb, jpackage), made to install anywhere:
 * - built here on Debian 13 it names the 64-bit-time libraries (libasound2t64, libpng16-16t64),
 *   which Debian 12 / Ubuntu 22.04 call libasound2 / libpng16-16; either now satisfies it;
 * - its scripts ran xdg-desktop-menu, which fails (and leaves the package half installed) where
 *   there is no menu folder yet: the menu entry is a plain file of the package instead;
 * - the MAG160 (magbridge) and the HIK 4117 / Thermal Master (ltusb): libusb, and a udev rule giving the
 *   logged-in user those cameras.
 */
tasks.register<Exec>("linuxDeb") {
    dependsOn("packageDeb")
    val tmp = layout.buildDirectory.dir("deb-fix").get().asFile
    val out = layout.buildDirectory.file("dist/LibreTherm-desktop-${project.version}-linux-amd64.deb").get().asFile
    inputs.dir(layout.buildDirectory.dir("compose/binaries/main/deb"))   // else a stale .deb counts as done
    outputs.file(out)
    commandLine("sh", "-c", """
        set -e
        deb=$(ls build/compose/binaries/main/deb/*.deb)
        rm -rf "$1"; dpkg-deb -R "${'$'}deb" "$1"
        sed -i -E '/^Depends:/ s/(lib[a-z0-9.-]+)t64([,]|${'$'})/\1t64 | \1\2/g; /^Depends:/ s/, xdg-utils//' "$1/DEBIAN/control"
        sed -i '/xdg-desktop-menu/d' "$1/DEBIAN/postinst" "$1/DEBIAN/prerm"
        sed -i -E '/^Depends:/ s/$/, libusb-1.0-0/; /^Depends:/ s/(, )?ocl-icd-libopencl1( \| [a-z0-9.-]+)*//; /^Depends:/ s/(cuda|nvidia)[a-z0-9.-]*( \| [a-z0-9.-]+)*, //g; /^Depends:/ a Recommends: ocl-icd-libopencl1, intel-opencl-icd' "$1/DEBIAN/control"
        # jpackage names whichever package owns a library on the building machine (0.3.10 asked for its CUDA)
        if sed -n 's/^Depends: //p' "$1/DEBIAN/control" | tr ',|' '\n\n' | grep -vE '^ *(lib[a-z0-9.+-]+|zlib1g) *$'; then echo 'unexpected package in Depends' >&2; exit 1; fi
        mkdir -p "$1/usr/lib/udev/rules.d"
        printf '%s\n' '# LibreTherm: the logged-in user may open a Magnity MAG160 (USB 833c), a HIK 4117 (2bdf:0101), a Thermal Master P3 / P1 (3474) and a Seek Compact / PRO (289d)' \
            'SUBSYSTEM=="usb", ATTR{idVendor}=="833c", MODE="0660", TAG+="uaccess"' \
            'SUBSYSTEM=="usb", ATTR{idVendor}=="2bdf", ATTR{idProduct}=="0101", MODE="0660", TAG+="uaccess"' \
            'SUBSYSTEM=="usb", ATTR{idVendor}=="3474", ATTR{idProduct}=="45a2", MODE="0660", TAG+="uaccess"' \
            'SUBSYSTEM=="usb", ATTR{idVendor}=="3474", ATTR{idProduct}=="45c2", MODE="0660", TAG+="uaccess"' \
            'SUBSYSTEM=="usb", ATTR{idVendor}=="289d", ATTR{idProduct}=="0010", MODE="0660", TAG+="uaccess"' \
            'SUBSYSTEM=="usb", ATTR{idVendor}=="289d", ATTR{idProduct}=="0011", MODE="0660", TAG+="uaccess"' \
            > "$1/usr/lib/udev/rules.d/70-libretherm-mag160.rules"
        sed -i '1a command -v udevadm > /dev/null \&\& { udevadm control --reload-rules; udevadm trigger --subsystem-match=usb --attr-match=idVendor=833c; udevadm trigger --subsystem-match=usb --attr-match=idVendor=2bdf; udevadm trigger --subsystem-match=usb --attr-match=idVendor=3474; udevadm trigger --subsystem-match=usb --attr-match=idVendor=289d; } || true' "$1/DEBIAN/postinst"
        mkdir -p "$1/usr/share/applications"
        sed 's/^Exec=.*/& %f/' "$1/opt/libretherm/lib/libretherm-LibreTherm.desktop" > "$1/usr/share/applications/libretherm.desktop"
        chmod -R go-w "$1/usr"
        dpkg-deb --root-owner-group -Zxz --build "$1" "$2" > /dev/null
        rm -rf "$1"
    """.trimIndent(), "sh", tmp.path, out.path)
}

/** Windows: a runtime made by jlink from the Windows JDK's jmods, the jars, a launcher. */
val windowsJre = tasks.register<Exec>("windowsJre") {
    val out = layout.buildDirectory.dir("windows/runtime").get().asFile
    onlyIf { jdkLinux != null && jdkWindows != null }
    doFirst { out.deleteRecursively() }
    executable = "$jdkLinux/bin/jlink"
    args("--module-path", "$jdkWindows/jmods", "--add-modules", runtimeModules.joinToString(","),
         "--output", out.path, "--strip-debug", "--no-header-files", "--no-man-pages", "--compress=zip-6")
}

/** LibreTherm.exe (packaging/windows/launcher): starts the runtime on the jars, no console window. */
val windowsLauncher = tasks.register<Exec>("windowsLauncher") {
    val out = layout.buildDirectory.dir("windows/launcher")
    inputs.files(fileTree("packaging/windows/launcher")); inputs.property("version", project.version)
    outputs.file(out.map { it.file("LibreTherm.exe") })
    executable = "sh"
    argumentProviders.add(CommandLineArgumentProvider {
        listOf("packaging/windows/launcher/build.sh", out.get().asFile.path, project.version.toString())
    })
}

/** The app folder's contents: the runtime and the jars (the launcher is added per layout). */
fun CopySpec.windowsApp() {
    into("runtime") { from(layout.buildDirectory.dir("windows/runtime")) }
    into("legal") { from(appLegal) }
    into("lib") {
        from(tasks.jar)
        from(windowsRuntime)
        into("openvino") { from("native/sr/third_party/openvino/windows") }
        into("winml") { from("native/sr/third_party/winml/bin") }
    }
}

/** The folder layout: LibreTherm\LibreTherm.exe next to runtime\ and lib\. */
tasks.register<Zip>("windowsDist") {
    dependsOn(windowsJre, tasks.jar, windowsLauncher, openVinoFetch, winMlFetch)
    doFirst { require(jdkLinux != null && jdkWindows != null) { "pass -PjdkLinux=… -PjdkWindows=…" } }
    into("LibreTherm") {
        windowsApp()
        from(windowsLauncher)
    }
    archiveFileName.set("LibreTherm-desktop-${project.version}-windows-x64.zip")
    destinationDirectory.set(layout.buildDirectory.dir("dist"))
}

/** The single-file layout's payload: the app folder as a zip, the same bytes for the same content. */
val windowsPayload = tasks.register<Zip>("windowsPayload") {
    dependsOn(windowsJre, tasks.jar, openVinoFetch, winMlFetch)
    windowsApp()
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
    archiveFileName.set("payload.zip")
    destinationDirectory.set(layout.buildDirectory.dir("windows"))
}

/**
 * One exe: LibreTherm.exe, the payload zip, then the 48-byte trailer launcher.c reads
 * (zip offset, zip size, the unpack folder's name "<version>-<hash>", "MVPACK01").
 */
tasks.register("windowsExe") {
    dependsOn(windowsLauncher, windowsPayload)
    val launcher = layout.buildDirectory.file("windows/launcher/LibreTherm.exe")
    val payload = layout.buildDirectory.file("windows/payload.zip")
    val out = layout.buildDirectory.file("dist/LibreTherm-desktop-${project.version}-windows-x64.exe")
    inputs.files(launcher, payload); outputs.file(out)
    doLast {
        val exe = launcher.get().asFile.readBytes()
        val zip = payload.get().asFile
        val hash = MessageDigest.getInstance("SHA-256").let { md ->
            zip.inputStream().use { s -> val b = ByteArray(1 shl 16); while (true) { val n = s.read(b); if (n < 0) break; md.update(b, 0, n) } }
            md.digest().take(4).joinToString("") { b: Byte -> "%02x".format(b) }
        }
        val tag = "${project.version}-$hash".toByteArray()
        require(tag.size < 24) { "tag too long: ${String(tag)}" }
        val trailer = ByteBuffer.allocate(48).order(ByteOrder.LITTLE_ENDIAN)
            .putLong(exe.size.toLong()).putLong(zip.length()).put(tag.copyOf(24)).put("MVPACK01".toByteArray())
        out.get().asFile.outputStream().use { o ->
            o.write(exe)
            zip.inputStream().use { it.copyTo(o) }
            o.write(trailer.array())
        }
    }
}
