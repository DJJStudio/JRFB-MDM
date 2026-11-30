plugins {
    id("com.android.application")
}

android {
    namespace = "com.office.mdm"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.office.mdm"
        minSdk = 29
        targetSdk = 36
        versionCode = 5
        versionName = "1.5.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // ใช้ debug key ไปก่อน — เปลี่ยนเป็น keystore ของบริษัทก่อนใช้งานจริง
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    buildFeatures {
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.6.1")
}
