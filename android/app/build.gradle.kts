import java.util.Properties

plugins {
    id("com.android.application")
}

// Release signing credentials live outside the repo:
//   ~/.config/pdf-watermark/signing.properties (0600)  — or the PDFWM_* env vars.
// Never commit the keystore or its passwords.
val signingPropsFile = File(System.getProperty("user.home"), ".config/pdf-watermark/signing.properties")
val signingProps = Properties().apply {
    if (signingPropsFile.isFile) {
        signingPropsFile.inputStream().use { load(it) }
    }
}
fun signingValue(key: String, env: String): String? =
    System.getenv(env) ?: signingProps.getProperty(key)

val releaseKeystore = signingValue("storeFile", "PDFWM_KEYSTORE")

android {
    namespace = "com.jiadaoz22.pdfwatermark"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.jiadaoz22.pdfwatermark"
        minSdk = 29
        targetSdk = 37
        versionCode = 1
        versionName = "1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    signingConfigs {
        if (!releaseKeystore.isNullOrBlank()) {
            create("release") {
                storeFile = file(releaseKeystore)
                storePassword = signingValue("storePassword", "PDFWM_STORE_PASSWORD")
                keyAlias = signingValue("keyAlias", "PDFWM_KEY_ALIAS")
                keyPassword = signingValue("keyPassword", "PDFWM_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            if (!releaseKeystore.isNullOrBlank()) {
                signingConfig = signingConfigs.getByName("release")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
}

dependencies {
    implementation("androidx.appcompat:appcompat:1.8.0")
    implementation("androidx.core:core:1.20.0")
    implementation("androidx.activity:activity:1.13.1")
    implementation("androidx.constraintlayout:constraintlayout:2.2.2")
    implementation("androidx.documentfile:documentfile:1.1.0")
    implementation("com.google.android.material:material:1.14.0")
    implementation("com.tom-roush:pdfbox-android:2.0.27.0")

    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
}
