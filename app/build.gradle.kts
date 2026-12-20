// :app — Android. Phase 3 : application minimale (écran d'accueil, écoute permanente,
// indices vocaux, journal), avec le labo de la Phase 2 gardé pour le diagnostic.
//
//   ./gradlew :app:installDebug              compile et installe sur le téléphone branché
//   ./gradlew :app:configurerTelephone       envoie la configuration du LLM (clé comprise) au téléphone
//   ./gradlew :app:installDebug -PembarquerModeles   embarque Silero, campplus et Vosk dans l'APK
//
// Sans -PembarquerModeles, les modèles sont poussés par adb dans
// /sdcard/Android/data/io.github.thibautmn.anomie/files/modeles/ (voir app/README.md).
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// Modèles embarqués dans l'APK (son téléphone) : Silero, empreinte campplus, Vosk (environ 75 Mo).
// Par défaut non : les installations de mise au point restent rapides, modèles poussés par adb.
val embarquerModeles = providers.gradleProperty("embarquerModeles").isPresent
val modelesEmbarques = layout.buildDirectory.dir("modeles-embarques")
val copierModelesEmbarques = tasks.register<Sync>("copierModelesEmbarques") {
    from(rootProject.file("modeles")) {
        include("silero_vad.onnx", "3dspeaker_speech_campplus_sv_en_voxceleb_16k.onnx", "vosk-model-small-fr-0.22/**")
    }
    into(modelesEmbarques.map { it.dir("modeles") })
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
        versionCode = 3
        versionName = "0.3.0"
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
    // Modèles embarqués (option) : copiés dans files/modeles/ au premier démarrage.
    if (embarquerModeles) sourceSets.getByName("main").assets.directories += modelesEmbarques.get().asFile.path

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
    implementation(project(":llm"))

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

tasks.named("preBuild") {
    dependsOn(":telechargerAarAndroid")
    if (embarquerModeles) dependsOn(copierModelesEmbarques)
}

// ---------------------------------------------------------------------------------------
// Configuration du téléphone : URL, modèle, modèle de repli, clé Mammouth et code de la porte,
// lus dans local.properties À L'EXÉCUTION (jamais comme entrée de tâche : le cache de
// configuration de Gradle les écrirait sur le disque). Le texte passe par l'entrée standard
// d'adb, directement dans le stockage privé de l'application (run-as) : aucun fichier en clair
// sur le PC ni sur la mémoire partagée du téléphone. L'application chiffre la clé (Android
// Keystore) et efface le fichier au démarrage suivant de l'écoute, provoqué à la fin.
//
// Propriétés lues : mammouth.baseUrl, mammouth.cle, mammouth.raisonnement (facultatif),
// appli.modele (sinon mammouth.modele), appli.repli (sinon mammouth.repli), appli.codePorte.
// ---------------------------------------------------------------------------------------
val fichierLocal: File = rootProject.file("local.properties")
tasks.register("configurerTelephone") {
    group = "anomie"
    description = "Envoie la configuration du LLM au téléphone branché (clé chiffrée par le téléphone)."
    notCompatibleWithConfigurationCache("lit la clé à l'exécution, pour qu'elle ne soit jamais mise en cache")
    doLast {
        val p = Properties().apply { fichierLocal.inputStream().use { load(it) } }
        fun valeur(nom: String) = p.getProperty(nom)?.trim()?.takeIf { it.isNotEmpty() }
        val sdk = valeur("sdk.dir") ?: System.getenv("ANDROID_HOME") ?: throw GradleException("sdk.dir absent de local.properties")
        val adb = File(sdk, "platform-tools/adb").path
        val modele = valeur("appli.modele") ?: valeur("mammouth.modele") ?: throw GradleException("appli.modele ou mammouth.modele absent")
        val repli = valeur("appli.repli") ?: valeur("mammouth.repli")
        val lignes = buildList {
            add("mammouth.baseUrl=" + (valeur("mammouth.baseUrl") ?: throw GradleException("mammouth.baseUrl absent")))
            add("mammouth.modele=$modele")
            repli?.let { add("mammouth.repli=$it") }
            p.getProperty("mammouth.raisonnement")?.let { add("mammouth.raisonnement=${it.trim()}") }
            add("mammouth.cle=" + (valeur("mammouth.cle") ?: throw GradleException("mammouth.cle absent")))
            valeur("appli.codePorte")?.let { add("porte.code=$it") }
        }
        val paquet = "io.github.thibautmn.anomie"
        val envoi = ProcessBuilder(adb, "exec-in", "run-as $paquet sh -c 'umask 077 && mkdir -p files/import && cat > files/import/config.properties'")
            .redirectErrorStream(true).start()
        envoi.outputStream.use { it.write(lignes.joinToString("\n", postfix = "\n").toByteArray()) }
        val sortie = envoi.inputStream.bufferedReader().readText()
        if (envoi.waitFor() != 0 || sortie.isNotBlank()) throw GradleException("Échec de l'envoi par adb : $sortie")
        // L'écran d'accueil relance l'écoute, qui importe la configuration et efface le fichier.
        ProcessBuilder(adb, "shell", "am", "start", "-n", "$paquet/$paquet.app.accueil.AccueilActivity", "--ez", "relancer", "true")
            .redirectErrorStream(true).start().waitFor()
        logger.lifecycle("Configuration envoyée au téléphone : modèle $modele, repli ${repli ?: "aucun"}" +
            if (valeur("appli.codePorte") != null) ", code de la porte personnalisé" else ", code de la porte par défaut")
    }
}
