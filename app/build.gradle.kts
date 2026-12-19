// :app — Android. Phase 2 : application « labo » pour l'essai audio sur le XCover 7
// (enregistrement du protocole, vitesse des moteurs, synthèse vocale, SpeechRecognizer,
// écoute continue). Elle servira de base à la Phase 3.
//
//   ./gradlew :app:installDebug          compile et installe sur le téléphone branché
//
// Les modèles ne sont pas dans l'APK pendant la Phase 2 : ils sont poussés par adb dans
// /sdcard/Android/data/io.github.thibautmn.anomie/files/modeles/ (voir bench/README.md).
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "io.github.thibautmn.anomie.app"
    // Les bibliothèques AndroidX de décembre 2026 exigent de compiler avec l'API 37.2 (Android 17).
    // Cela ne change pas le comportement : la cible reste Android 16 (targetSdk 36), celle du XCover 7.
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "io.github.thibautmn.anomie"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "0.2.0-labo"
        ndk {
            // Téléphone (arm64) et émulateur (x86_64) seulement : sherpa-onnx pèse lourd par ABI.
            abiFilters += listOf("arm64-v8a", "x86_64")
        }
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

    buildFeatures {
        compose = true
    }

    // Le protocole d'essai audio, partagé avec le banc (pas de prompt : il peut être embarqué).
    sourceSets.getByName("main").assets.directories += rootProject.file("bench/audio").path

    packaging {
        jniLibs {
            // sherpa-onnx et Vosk embarquent chacun leurs bibliothèques natives.
            pickFirsts += listOf("**/libc++_shared.so")
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
        allWarningsAsErrors.set(true)
    }
}

dependencies {
    implementation(project(":core"))

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.service)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)

    // sherpa-onnx (Silero, empreinte, reconnaissances) : AAR de GitHub, somme SHA-256 vérifiée.
    implementation(files(rootProject.file("modeles/sherpa-onnx-2.0.4.aar")))
    // Vosk natif (Kaldi), candidat principal de la spécification, comparé à sa version ONNX.
    implementation(libs.vosk.android)
}

tasks.named("preBuild") { dependsOn(":telechargerAarAndroid") }
