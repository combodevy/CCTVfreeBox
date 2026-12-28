plugins {
    id("com.android.application")
}

android {
    namespace = "com.example.cctvofficialnavigator"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.example.cctvofficialnavigator"
        minSdk = 23
        targetSdk = 34
        versionCode = 3
        versionName = "2.1.0"
    }

    val ksPath = System.getenv("SIGNING_KEYSTORE_PATH")
    val ksPassword = System.getenv("SIGNING_KEYSTORE_PASSWORD")
    val ksAlias = System.getenv("SIGNING_KEY_ALIAS")
    val ksKeyPassword = System.getenv("SIGNING_KEY_PASSWORD")
    val hasFixedSigning = !ksPath.isNullOrBlank()
            && file(ksPath).exists()
            && !ksPassword.isNullOrBlank()
            && !ksAlias.isNullOrBlank()
            && !ksKeyPassword.isNullOrBlank()

    signingConfigs {
        if (hasFixedSigning) {
            create("release") {
                storeFile = file(ksPath!!)
                storePassword = ksPassword
                keyAlias = ksAlias
                keyPassword = ksKeyPassword
            }
        }
    }

    buildTypes {
        getByName("release") {
            isMinifyEnabled = false
            isShrinkResources = false
            if (hasFixedSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
        getByName("debug") {
            if (hasFixedSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    compileOptions {
        // ExoPlayer 2.19.x 要求 Java 8+
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }
}

dependencies {
    // ExoPlayer 2.19.1 (最后一个 2.x 稳定版, minSdk=23)
    // 仅引入 core + hls 模块, MainActivity 直接使用原生 Activity + TextureView, 保持 APK 精简
    implementation("com.google.android.exoplayer:exoplayer-core:2.19.1")
    implementation("com.google.android.exoplayer:exoplayer-hls:2.19.1")
}
