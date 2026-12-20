// :llm — client Mammouth (compatible OpenAI), JVM : partagé par :app et :bench.
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

dependencies {
    api(libs.kotlinx.coroutines.core)
    api(libs.kotlinx.serialization.json)
    api(libs.okhttp) // ClientMammouth accepte un OkHttpClient : il fait partie de son API

    testImplementation(kotlin("test"))
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(project(":core")) // sonde : prompt réel et lecture du flux
    testRuntimeOnly(libs.junit.platform.launcher)
}

// La sonde appelle la vraie API Mammouth (payante) : jamais lancée par défaut.
//   ./gradlew :llm:test -Psonde --tests '*Sonde*'
// Seul le chemin de local.properties est transmis, pour que la clé n'entre
// jamais dans le cache de configuration de Gradle.
val sonde = providers.gradleProperty("sonde").isPresent
tasks.test {
    useJUnitPlatform {
        if (sonde) includeTags("sonde") else excludeTags("sonde")
    }
    if (sonde) {
        systemProperty("anomie.localProperties", rootProject.file("local.properties").absolutePath)
        outputs.upToDateWhen { false }
        testLogging { showStandardStreams = true }
    }
}
