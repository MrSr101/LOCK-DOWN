plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "pt.lockdown.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "pt.lockdown.app"
        minSdk = 31
        targetSdk = 36
        versionCode = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1
        versionName = "0.4"
        // O S25 FE (e quase todos os telemóveis recentes) é arm64: assim a app fica mais pequena.
        ndk { abiFilters += "arm64-v8a" }
    }

    // O modelo que reconhece os objetos da foto tem de ficar sem compressão.
    androidResources { noCompress += "tflite" }

    // A chave vem de variáveis de ambiente (segredos do GitHub). Sem elas, usa a chave de depuração.
    val keystorePath = System.getenv("LOCKDOWN_KEYSTORE")
    signingConfigs {
        if (keystorePath != null) {
            create("lockdown") {
                storeFile = file(keystorePath)
                storePassword = System.getenv("LOCKDOWN_KEYSTORE_PASSWORD")
                keyAlias = "lockdown"
                keyPassword = System.getenv("LOCKDOWN_KEYSTORE_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            // R8 tira o código que não é usado (a app fica muito mais pequena). Sem mudar nomes: ver proguard-rules.pro.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = if (keystorePath != null) signingConfigs.getByName("lockdown")
            else signingConfigs.getByName("debug")
        }
    }

    lint { textReport = true; abortOnError = false; checkReleaseBuilds = false; warningsAsErrors = false }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.health.connect:connect-client:1.1.0")
    implementation("com.google.android.gms:play-services-location:21.3.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    // Desafio da foto: câmara dentro da app (nada é gravado) e um modelo que compara objetos.
    implementation("androidx.camera:camera-camera2:1.4.2")
    implementation("androidx.camera:camera-lifecycle:1.4.2")
    implementation("androidx.camera:camera-view:1.4.2")
    // ListenableFuture da CameraX (antes vinha com a MediaPipe; o R8 deixa só o que é usado)
    implementation("com.google.guava:guava:33.4.0-android")
    // Modelo da foto: LiteRT que vem com o Google Play (a MediaPipe punha 14 MB de biblioteca na app)
    implementation("com.google.android.gms:play-services-tflite-java:16.5.0")
    // QR do autenticador da pessoa de confiança (emergência)
    implementation("com.google.zxing:core:3.5.3")
    // Idiomas: tradução no telemóvel (o modelo de cada língua é transferido quando a escolhes)
    implementation("com.google.mlkit:translate:17.0.3")
    testImplementation("junit:junit:4.13.2")
}
