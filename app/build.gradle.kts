plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
android {
    namespace = "nets.app"
    compileSdk = 35
    defaultConfig { applicationId = "com.mfirasat.netshot"; minSdk = 30; targetSdk = 35; versionCode = 1; versionName = "0.1" }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    lint { checkReleaseBuilds = false }
    buildTypes {
        // use this one to measure speed: a debug build runs several times slower
        create("fast") { initWith(getByName("release")); signingConfig = signingConfigs.getByName("debug"); matchingFallbacks += "release" }
    }
}
dependencies { implementation(project(":core")) }
