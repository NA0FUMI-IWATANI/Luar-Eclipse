plugins {
    id("com.android.application")
}

android {
    namespace = "app.luar.controle"
    compileSdk = 36

    defaultConfig {
        applicationId = "app.luar.controle"
        minSdk = 29
        targetSdk = 35
        versionCode = 22
        versionName = "1.8.8"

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
}
