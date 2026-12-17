// Só para o teste no telemóvel virtual: finge o Duolingo (2 ecrãs) e um relógio que grava um treino no Health Connect.
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.duolingo"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.duolingo"
        minSdk = 31
        targetSdk = 36
        versionCode = 1
        versionName = "teste"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    implementation("androidx.health.connect:connect-client:1.1.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
}
