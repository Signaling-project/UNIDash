// Top-level build file where you can add configuration options common to all sub-projects/modules.
plugins {
    alias(libs.plugins.android.application) apply false

    id("com.google.gms.google-services") version "4.5.0" apply false
}

// OneDrive turns files inside build folders into cloud placeholders, which
// breaks Gradle ("Cannot snapshot ... not a regular file"). When the project
// is inside OneDrive, keep build output on the local disk instead.
if (rootDir.absolutePath.contains("OneDrive", ignoreCase = true)) {
    // The folder name includes a hash of the project path, so two copies of this
    // project (for example ms3 and ms4) can never overwrite each other's APK.
    val projectKey = Integer.toHexString(rootDir.absolutePath.lowercase().hashCode())
    val localBuildRoot = File(System.getProperty("java.io.tmpdir"), "UNIDash-build-$projectKey")
    allprojects {
        layout.buildDirectory.set(File(localBuildRoot, name))
    }
}