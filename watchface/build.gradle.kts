plugins {
    id("com.android.application")
}

android {
    namespace = "dev.wingmon.face"
    compileSdk = 36

    defaultConfig {
        applicationId = "dev.wingmon.face"
        // Wear OS 5 (API 34): the face uses Watch Face Format 2. The Pixel Watch 2 has had it since 2024.
        minSdk = 34
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
    }
}
