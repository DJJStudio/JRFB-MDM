import java.util.Properties

plugins {
    id("com.android.application")
}

// อ่านค่า keystore จาก keystore.properties (ไม่ขึ้น git) หรือจาก ENV (ใช้บน CI)
// ถ้าไม่มีทั้งคู่ จะ fallback ไปเซ็นด้วย debug key (build ในเครื่อง/PR ยังทำงานได้)
val keystorePropsFile = rootProject.file("keystore.properties")
val keystoreProps = Properties().apply {
    if (keystorePropsFile.exists()) keystorePropsFile.inputStream().use { load(it) }
}
fun signProp(key: String, env: String): String? =
    (keystoreProps[key] as String?) ?: System.getenv(env)
// มีคีย์จริงเมื่อ: มี keystore.properties หรือ ENV KEYSTORE_FILE ชี้ไฟล์ที่มีอยู่จริง (บน CI)
// กันกรณี ENV เป็นสตริงว่าง "" (ตอน CI ไม่มี secret) ไม่งั้นจะเข้าใจผิดว่ามีคีย์
val storePath = signProp("storeFile", "KEYSTORE_FILE")?.takeIf { it.isNotBlank() }
val hasReleaseKey = storePath != null && rootProject.file(storePath).exists()

android {
    namespace = "com.office.mdm"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.office.mdm"
        minSdk = 29
        targetSdk = 36
        versionCode = 16
        versionName = "1.6.10"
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
            // เซ็นด้วย keystore ของบริษัทถ้ามี ไม่งั้น fallback เป็น debug key
            signingConfig = if (hasReleaseKey) signingConfigs.getByName("release")
                            else signingConfigs.getByName("debug")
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
