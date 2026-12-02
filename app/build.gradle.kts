import java.util.Properties

plugins {
    id("com.android.application")
}

// à¸­à¹ˆà¸²à¸™à¸„à¹ˆà¸² keystore à¸ˆà¸²à¸ keystore.properties (à¹„à¸¡à¹ˆà¸‚à¸¶à¹‰à¸™ git) à¸«à¸£à¸·à¸­à¸ˆà¸²à¸ ENV (à¹ƒà¸Šà¹‰à¸šà¸™ CI)
// à¸–à¹‰à¸²à¹„à¸¡à¹ˆà¸¡à¸µà¸—à¸±à¹‰à¸‡à¸„à¸¹à¹ˆ à¸ˆà¸° fallback à¹„à¸›à¹€à¸‹à¹‡à¸™à¸”à¹‰à¸§à¸¢ debug key (build à¹ƒà¸™à¹€à¸„à¸£à¸·à¹ˆà¸­à¸‡/PR à¸¢à¸±à¸‡à¸—à¸³à¸‡à¸²à¸™à¹„à¸”à¹‰)
val keystorePropsFile = rootProject.file("keystore.properties")
val keystoreProps = Properties().apply {
    if (keystorePropsFile.exists()) keystorePropsFile.inputStream().use { load(it) }
}
fun signProp(key: String, env: String): String? =
    (keystoreProps[key] as String?) ?: System.getenv(env)
// à¸¡à¸µà¸„à¸µà¸¢à¹Œà¸ˆà¸£à¸´à¸‡à¹€à¸¡à¸·à¹ˆà¸­: à¸¡à¸µ keystore.properties à¸«à¸£à¸·à¸­ ENV KEYSTORE_FILE à¸Šà¸µà¹‰à¹„à¸Ÿà¸¥à¹Œà¸—à¸µà¹ˆà¸¡à¸µà¸­à¸¢à¸¹à¹ˆà¸ˆà¸£à¸´à¸‡ (à¸šà¸™ CI)
// à¸à¸±à¸™à¸à¸£à¸“à¸µ ENV à¹€à¸›à¹‡à¸™à¸ªà¸•à¸£à¸´à¸‡à¸§à¹ˆà¸²à¸‡ "" (à¸•à¸­à¸™ CI à¹„à¸¡à¹ˆà¸¡à¸µ secret) à¹„à¸¡à¹ˆà¸‡à¸±à¹‰à¸™à¸ˆà¸°à¹€à¸‚à¹‰à¸²à¹ƒà¸ˆà¸œà¸´à¸”à¸§à¹ˆà¸²à¸¡à¸µà¸„à¸µà¸¢à¹Œ
val storePath = signProp("storeFile", "KEYSTORE_FILE")?.takeIf { it.isNotBlank() }
val hasReleaseKey = storePath != null && rootProject.file(storePath).exists()

android {
    namespace = "com.office.mdm"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.office.mdm"
        minSdk = 28
        targetSdk = 36
        versionCode = 19
        versionName = "1.6.13"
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
            // à¹€à¸‹à¹‡à¸™à¸”à¹‰à¸§à¸¢ keystore à¸‚à¸­à¸‡à¸šà¸£à¸´à¸©à¸±à¸—à¸–à¹‰à¸²à¸¡à¸µ à¹„à¸¡à¹ˆà¸‡à¸±à¹‰à¸™ fallback à¹€à¸›à¹‡à¸™ debug key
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
