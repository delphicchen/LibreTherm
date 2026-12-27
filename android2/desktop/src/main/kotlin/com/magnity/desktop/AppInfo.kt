package com.magnity.desktop

/** This build's version, written into the jar by processResources (build.gradle.kts). */
object AppInfo {
    val version: String by lazy {
        AppInfo::class.java.getResource("/version.txt")?.readText()?.trim()?.ifEmpty { null } ?: "?"
    }
}
