plugins {
    id("com.android.application")
}

android {
    namespace = "app.eclipse.host"
    compileSdk = 36

    defaultConfig {
        applicationId = "app.eclipse.host"
        minSdk = 29
        targetSdk = 35
        versionCode = 21
        versionName = "1.7.8"

        // WebRTC traz arm64/armeabi/x86/x86_64; APK só com ARM para enxugar.
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
    }


    buildTypes {
        debug {
        }
        release {
            isMinifyEnabled = false
        }
    }

    buildFeatures {
        aidl = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
}

dependencies {
    // WebRTC (API org.webrtc) — SDK comunitário mantido, BSD-3.
    implementation("io.github.webrtc-sdk:android:150.7871.10")
    // Shizuku: gamepad de verdade injetado via shell/ADB (sem root).
    // App separado, instalado e ativado pelo usuário; sem ele, o
    // Eclipse volta ao modo toque/Bluetooth normalmente.
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
}
