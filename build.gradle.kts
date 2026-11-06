// Top-level build file where you can add configuration options common to all sub-projects/modules.
plugins {
    alias(libs.plugins.android.application) apply false

    id("com.google.gms.google-services") version "4.5.0" apply false
}

// OneDrive turns files inside build folders into cloud placeholders, which
// breaks Gradle ("Cannot snapshot ... not a regular file"). When the project
// is inside OneDrive, keep build output on the local disk instead.
if (rootDir.absolutePath.contains("OneDrive", ignoreCase = true)) {
    val localBuildRoot = File(System.getProperty("java.io.tmpdir"), "UNIDash-build")
    allprojects {
        layout.buildDirectory.set(File(localBuildRoot, name))
    }
}