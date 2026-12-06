plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.limbus.giftoverlay"
    compileSdk = 35

    val githubRepo = System.getenv("GITHUB_REPOSITORY")?.takeIf { it.contains("/") } ?: "dbsyhz/Geodeonbar"

    defaultConfig {
        // UI 미리보기 브랜치: 실제 앱과 나란히 설치되도록 패키지명을 분리한다
        applicationId = "com.limbus.giftoverlay.uipreview"
        buildConfigField("String", "GITHUB_REPO", "\"$githubRepo\"")
        minSdk = 29
        targetSdk = 35
        versionCode = 6
        versionName = "1.0.5-uipreview"
    }

    val keystorePath = System.getenv("SIGNING_KEYSTORE_PATH")
    val keystoreFile = if (!keystorePath.isNullOrBlank()) file(keystorePath) else null
    val hasCustomSigning = keystoreFile != null && keystoreFile.exists()

    signingConfigs {
        if (hasCustomSigning) {
            create("geodeonbar") {
                storeFile = keystoreFile
                storePassword = System.getenv("SIGNING_STORE_PASSWORD") ?: ""
                keyAlias = System.getenv("SIGNING_KEY_ALIAS") ?: "geodeonbar"
                keyPassword = System.getenv("SIGNING_KEY_PASSWORD") ?: ""
            }
        }
    }

    buildTypes {
        debug {
            if (hasCustomSigning) {
                signingConfig = signingConfigs.getByName("geodeonbar")
            }
        }
        release {
            isMinifyEnabled = false
            if (hasCustomSigning) {
                signingConfig = signingConfigs.getByName("geodeonbar")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        viewBinding = true
        buildConfig = true
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("com.google.code.gson:gson:2.11.0")
    // On-device Korean OCR (offline, free, fast)
    implementation("com.google.mlkit:text-recognition-korean:16.0.1")
}
