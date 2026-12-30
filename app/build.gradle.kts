plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// GitHub Actions sabit imza anahtarını geri yüklediyse bu değişken dolu gelir
val keystorePath: String? = System.getenv("KEYSTORE_FILE")

android {
    namespace = "com.example.ipscanner"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.example.ipscanner"
        minSdk = 24
        targetSdk = 34
        versionCode = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1
        versionName = "2.0"
    }

    if (keystorePath != null) {
        signingConfigs {
            create("fixed") {
                storeFile = file(keystorePath!!)
                storePassword = "ipscanner"
                keyAlias = "ipscanner"
                keyPassword = "ipscanner"
                storeType = "pkcs12"
            }
        }
        buildTypes {
            getByName("debug") {
                signingConfig = signingConfigs.getByName("fixed")
            }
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

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")

    val camerax = "1.3.4"
    implementation("androidx.camera:camera-core:$camerax")
    implementation("androidx.camera:camera-camera2:$camerax")
    implementation("androidx.camera:camera-lifecycle:$camerax")
    implementation("androidx.camera:camera-view:$camerax")

    // Cihaz üzerinde (çevrimdışı) metin tanıma
    implementation("com.google.mlkit:text-recognition:16.0.1")
}
