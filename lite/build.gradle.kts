import java.util.Properties

plugins {
    id("com.android.application")
}

// อ่านค่า keystore จาก keystore.properties (ไม่ขึ้น git) หรือจาก ENV (ใช้บน CI) — คีย์เดียวกับแอปเต็ม
// ถ้าไม่มีทั้งคู่ จะ fallback ไปเซ็นด้วย debug key (build ในเครื่อง/PR ยังทำงานได้)
val keystorePropsFile = rootProject.file("keystore.properties")
val keystoreProps = Properties().apply {
    if (keystorePropsFile.exists()) keystorePropsFile.inputStream().use { load(it) }
}
fun signProp(key: String, env: String): String? =
    (keystoreProps[key] as String?) ?: System.getenv(env)
val storePath = signProp("storeFile", "KEYSTORE_FILE")?.takeIf { it.isNotBlank() }
val hasReleaseKey = storePath != null && rootProject.file(storePath).exists()

// JRFB MDM Lite — สำหรับ Android 4.0+ (ไม่ใช้ AndroidX เพื่อให้รันบนเครื่องเก่าได้)
android {
    namespace = "com.office.mdm.lite"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.office.mdm.lite"
        minSdk = 15          // Android 4.0.3 (ติดตั้งบนเครื่องเก่าได้)
        targetSdk = 24       // ขั้นต่ำที่ Android ใหม่ยอมให้ติดตั้ง; บน Android 4 พฤติกรรมเหมือนเดิม
        versionCode = 7
        versionName = "1.6"
    }

    signingConfigs {
        if (hasReleaseKey) {
            create("release") {
                storeFile = rootProject.file(signProp("storeFile", "KEYSTORE_FILE")!!)
                storePassword = signProp("storePassword", "KEYSTORE_PASSWORD")
                keyAlias = signProp("keyAlias", "KEY_ALIAS")
                keyPassword = signProp("keyPassword", "KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // เซ็นด้วยคีย์บริษัท ไม่งั้นบน CI ได้ debug key สุ่มทุกรอบ → อัปเดตทับของเดิมไม่ได้
            signingConfig = if (hasReleaseKey) signingConfigs.getByName("release")
                            else signingConfigs.getByName("debug")
        }
    }

    // targetSdk ต่ำโดยตั้งใจ (เครื่องเก่า, ไม่ขึ้น Play Store) — ไม่ให้ lint ขวาง release build
    lint {
        disable += "ExpiredTargetSdkVersion"
        checkReleaseBuilds = false
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
