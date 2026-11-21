plugins {
    id("com.android.application")
}

android {
    namespace = "dev.wingmon.data"
    compileSdk = 36

    defaultConfig {
        applicationId = "dev.wingmon.data"
        minSdk = 33
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
    }
}

dependencies {
    implementation("androidx.wear.watchface:watchface-complications-data-source-ktx:1.3.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    // Opens a link on the paired phone ("Open on phone?").
    implementation("androidx.wear:wear-remote-interactions:1.2.0")
}
