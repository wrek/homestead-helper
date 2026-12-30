import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Upload endpoint + token are baked at build time from a local
// properties file that is never committed anywhere public.
val uploadProps = Properties()
val uploadFile = rootProject.file("upload.properties")
if (uploadFile.exists()) {
    uploadProps.load(uploadFile.inputStream())
}

android {
    namespace = "com.homesteadhelper"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.homesteadhelper"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"
        buildConfigField("String", "UPLOAD_URL",
            "\"${uploadProps.getProperty("upload.url", "")}\"")
        buildConfigField("String", "UPLOAD_TOKEN",
            "\"${uploadProps.getProperty("upload.token", "")}\"")
    }

    buildFeatures {
        buildConfig = true
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

// No external dependencies: framework APIs only, so the app can
// also be built with the plain kotlinc + build-tools pipeline
// (see ../build-apk.sh) where Gradle cannot run.
dependencies {
}
