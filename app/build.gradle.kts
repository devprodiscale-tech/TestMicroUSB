plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.testmicro.usb"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.testmicro.usb"
        minSdk = 29
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"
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

dependencies {
    // IA hors ligne : moteur d'inférence LLM de Google (MediaPipe), gratuit, tourne dans le téléphone.
    implementation("com.google.mediapipe:tasks-genai:0.10.24")
    // Type de retour de generateResponseAsync (ListenableFuture).
    implementation("com.google.guava:guava:33.3.1-android")
}
