plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.assistant.exon"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.assistant.exon"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"
    }

    flavorDimensions += "voice"
    productFlavors {
        // slim: ~5 MB, listens through the system recogniser or Gemini
        create("slim") {
            dimension = "voice"
            versionNameSuffix = "-slim"
        }
        // full: bundles an on-device Hindi STT model in src/full/assets (about 60-90 MB),
        // so listening works offline. Model is not in git; see README.
        create("full") {
            dimension = "voice"
            versionNameSuffix = "-full"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
}
