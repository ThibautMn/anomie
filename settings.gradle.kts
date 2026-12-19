rootProject.name = "anomie"

pluginManagement {
    repositories {
        google()
        gradlePluginPortal()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS
    repositories {
        google()
        mavenCentral()
    }
}

// Phase 1 : noyau et client LLM. Phase 2 : banc (CLI JVM) et application labo (Android).
include(":core", ":llm", ":bench")

// :app demande le SDK Android : il n'est inclus que si local.properties le désigne,
// pour que ./gradlew test continue de tourner sans SDK.
val proprietesLocales = java.util.Properties().apply {
    val f = file("local.properties")
    if (f.isFile) f.inputStream().use { load(it) }
}
if (proprietesLocales.getProperty("sdk.dir") != null || System.getenv("ANDROID_HOME") != null) include(":app")
