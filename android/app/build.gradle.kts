plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.orbita.sol"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.orbita.sol"
        minSdk = 26
        targetSdk = 35
        versionCode = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()
        versionName = "1." + (System.getenv("GITHUB_RUN_NUMBER") ?: "0")
        buildConfigField("String", "REPO", "\"" + (System.getenv("GITHUB_REPOSITORY") ?: "") + "\"")
    }

    // Chave fixa de assinatura (vem de um segredo do GitHub): permite atualizar o app sem desinstalar
    val solKs = rootProject.file("assinatura/sol.jks")
    signingConfigs {
        if (solKs.exists()) create("sol") {
            storeFile = solKs
            storePassword = System.getenv("SOL_KS_SENHA")?.takeIf { it.isNotBlank() } ?: "orbita-sol"
            keyAlias = "sol"
            keyPassword = System.getenv("SOL_KS_SENHA")?.takeIf { it.isNotBlank() } ?: "orbita-sol"
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName(if (solKs.exists()) "sol" else "debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true; buildConfig = true }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.10.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // Frase de chamada reconhecida no próprio celular (sem conta, sem chave)
    implementation("net.java.dev.jna:jna:5.13.0@aar")
    implementation("com.alphacephei:vosk-android:0.3.47@aar")
    // Leitura do QR Code de pareamento
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")
}
