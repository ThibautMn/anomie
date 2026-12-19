// :bench — CLI JVM : banc des modèles Mammouth et rejeu de fichiers audio.
// Il réutilise :core et :llm, pour mesurer le code qui tourne dans l'application.
//
//   ./gradlew :bench:run --args="modeles --limite 3"     essai rapide (payant, quelques dixièmes de centime)
//   ./gradlew :bench:run --args="modeles"                banc complet (voir bench/README.md)
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    application
}

dependencies {
    implementation(project(":core"))
    implementation(project(":llm"))
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.okhttp) // fermeture des connexions neuves du banc

    // Audio sur PC : Vosk (Kaldi, natif par JNA) et sherpa-onnx (Silero, empreinte, autres reconnaissances).
    // sherpa-onnx n'est pas sur Maven Central : fichiers de GitHub, téléchargés avec leur somme SHA-256.
    implementation(libs.vosk)
    implementation(files(rootProject.file("modeles/sherpa-onnx-jvm-2.0.4.jar")))
    runtimeOnly(files(rootProject.file("modeles/sherpa-onnx-native-lib-linux-x64-2.0.4.jar")))

    testImplementation(kotlin("test"))
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.named("compileKotlin") { dependsOn(":telechargerBibliothequesJvm") }

application {
    mainClass.set("io.github.thibautmn.anomie.bench.PrincipalKt")
}

// Seul le chemin de local.properties est transmis, pour que la clé n'entre jamais
// dans le cache de configuration de Gradle. Les chemins relatifs partent de la racine du dépôt.
tasks.named<JavaExec>("run") {
    workingDir = rootProject.projectDir
    systemProperty("anomie.localProperties", rootProject.file("local.properties").absolutePath)
    jvmArgs("-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8")
}
