plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
android {
    namespace = "nets.app"
    compileSdk = 35
    defaultConfig { applicationId = "com.mfirasat.netshot"; minSdk = 30; targetSdk = 35; versionCode = 6; versionName = "0.7"
        // 64-bit phones and the emulator: the batter finder is large, so leave the others out
        // -Pshare makes a smaller file to send to someone: real phones only, and packed tighter
        ndk { abiFilters += if (project.hasProperty("share")) listOf("arm64-v8a") else listOf("arm64-v8a", "x86_64") }
    }
    if (project.hasProperty("share")) packaging { jniLibs.useLegacyPackaging = true; dex.useLegacyPackaging = true }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    lint { checkReleaseBuilds = false }
    buildTypes {
        // use this one to measure speed: a debug build runs several times slower
        create("fast") { initWith(getByName("release")); signingConfig = signingConfigs.getByName("debug"); matchingFallbacks += "release" }
    }
}
dependencies {
    implementation(project(":core"))
    implementation("androidx.activity:activity:1.10.1")
    implementation("androidx.camera:camera-camera2:1.4.2")
    implementation("androidx.camera:camera-lifecycle:1.4.2")
    implementation("androidx.camera:camera-view:1.4.2")
    // finds the batter; the model is inside the app, so it works with no signal
    implementation("com.google.mlkit:pose-detection:18.0.0-beta5")
}
