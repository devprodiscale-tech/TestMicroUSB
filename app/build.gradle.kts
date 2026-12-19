import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// ---- Numéro de version
// Sur GitHub Actions : 100 + numéro de compilation (toujours croissant) ; en local : 1.
val buildNumber = (System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull()?.plus(100)) ?: 1

// ---- Signature de publication
// Sur GitHub : variables d'environnement (secrets). En local : fichier keystore.properties (jamais publié),
// dont le chemin est donné par la variable TMU_KEYSTORE_PROPERTIES ou placé à la racine du projet.
val keystoreProps = Properties().apply {
    val path = System.getenv("TMU_KEYSTORE_PROPERTIES") ?: rootProject.file("keystore.properties").path
    val file = File(path)
    if (file.exists()) file.inputStream().use { load(it) }
}
fun signingValue(env: String, prop: String): String? = System.getenv(env) ?: keystoreProps.getProperty(prop)
val releaseStoreFile = signingValue("TMU_STORE_FILE", "storeFile")

android {
    namespace = "com.testmicro.usb"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.testmicro.usb"
        minSdk = 29
        targetSdk = 34
        versionCode = buildNumber
        versionName = "1.$buildNumber"
    }

    signingConfigs {
        if (releaseStoreFile != null) {
            create("release") {
                storeFile = file(releaseStoreFile)
                storePassword = signingValue("TMU_STORE_PASSWORD", "storePassword")
                keyAlias = signingValue("TMU_KEY_ALIAS", "keyAlias")
                keyPassword = signingValue("TMU_KEY_PASSWORD", "keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release")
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
