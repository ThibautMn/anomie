rootProject.name = "anomie"

pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS
    repositories {
        mavenCentral()
    }
}

// Phase 1 : noyau et client LLM. :bench et :app viendront ensuite.
include(":core", ":llm")
