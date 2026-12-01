plugins {
    id("com.android.application")
}

// JRFB MDM Lite — สำหรับ Android 4.0+ (ไม่ใช้ AndroidX เพื่อให้รันบนเครื่องเก่าได้)
android {
    namespace = "com.office.mdm.lite"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.office.mdm.lite"
        minSdk = 15          // Android 4.0.3 (ติดตั้งบนเครื่องเก่าได้)
        targetSdk = 24       // ขั้นต่ำที่ Android ใหม่ยอมให้ติดตั้ง; บน Android 4 พฤติกรรมเหมือนเดิม
        versionCode = 2
        versionName = "1.1"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
