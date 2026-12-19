import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension

plugins {
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.android.application) apply false
}

// Réglages communs aux modules JVM : compilés avec le JDK 21 installé,
// bytecode JVM 17 pour rester utilisables depuis :app (Android).
subprojects {
    plugins.withId("org.jetbrains.kotlin.jvm") {
        extensions.configure<JavaPluginExtension> {
            sourceCompatibility = JavaVersion.VERSION_17
            targetCompatibility = JavaVersion.VERSION_17
        }
        extensions.configure<KotlinJvmProjectExtension> {
            compilerOptions {
                jvmTarget.set(JvmTarget.JVM_17)
                allWarningsAsErrors.set(true)
            }
        }
        tasks.withType<Test>().configureEach {
            useJUnitPlatform()
        }
    }
}

// ---------------------------------------------------------------------------------------
// Modèles et bibliothèques audio, téléchargés dans modeles/ (exclu de git), somme SHA-256
// vérifiée. Liste : gradle/modeles.tsv.
//   ./gradlew telechargerModeles                      tout
//   ./gradlew telechargerModeles -Pgroupes=jvm,vad    seulement ces groupes
// ---------------------------------------------------------------------------------------
abstract class TelechargerModeles @Inject constructor(
    private val archives: ArchiveOperations,
) : DefaultTask() {
    @get:InputFile
    abstract val manifeste: RegularFileProperty

    @get:Input
    abstract val groupes: ListProperty<String>

    @get:Internal
    abstract val dossier: DirectoryProperty

    @TaskAction
    fun telecharger() {
        val racine = dossier.get().asFile.apply { mkdirs() }
        val voulus = groupes.get().toSet()
        val lignes = manifeste.get().asFile.readLines().filter { it.isNotBlank() && !it.startsWith("#") }
        for (ligne in lignes) {
            val (groupe, nom, url, sha256, extraction) = ligne.split('\t').map { it.trim() }
            if (voulus.isNotEmpty() && groupe !in voulus) continue
            val cible = File(racine, nom)
            if (cible.exists()) continue
            val archive = File(racine, ".telechargement/" + url.substringAfterLast('/')).apply { parentFile.mkdirs() }
            if (!archive.isFile) {
                logger.lifecycle("Téléchargement de $nom…")
                val partiel = File(archive.path + ".partiel")
                val connexion = java.net.URI(url).toURL().openConnection().apply {
                    setRequestProperty("User-Agent", "gradle-telechargement/1.0")
                    connectTimeout = 30_000
                    readTimeout = 60_000
                }
                connexion.getInputStream().use { entree -> partiel.outputStream().use { entree.copyTo(it) } }
                partiel.renameTo(archive)
            }
            val calcule = java.security.MessageDigest.getInstance("SHA-256").let { md ->
                archive.inputStream().use { flux ->
                    val tampon = ByteArray(1 shl 16)
                    while (true) {
                        val n = flux.read(tampon)
                        if (n < 0) break
                        md.update(tampon, 0, n)
                    }
                }
                md.digest().joinToString("") { "%02x".format(it) }
            }
            if (sha256 == "?") {
                logger.warn("$nom : aucune somme publiée. Somme calculée, à figer dans gradle/modeles.tsv : $calcule")
            } else if (calcule != sha256) {
                archive.delete()
                throw GradleException("$nom : somme SHA-256 inattendue ($calcule au lieu de $sha256). Fichier supprimé.")
            }
            when (extraction) {
                "-" -> archive.copyTo(cible)
                "zip", "tar.bz2" -> {
                    val temporaire = File(racine, ".extraction-$nom").apply { deleteRecursively(); mkdirs() }
                    val arbre = if (extraction == "zip") archives.zipTree(archive) else archives.tarTree(archives.bzip2(archive))
                    arbre.visit {
                        val destination = File(temporaire, relativePath.pathString)
                        if (isDirectory) destination.mkdirs() else { destination.parentFile.mkdirs(); copyTo(destination) }
                    }
                    val contenu = temporaire.listFiles().orEmpty()
                    val source = if (contenu.size == 1 && contenu[0].isDirectory) contenu[0] else temporaire
                    check(source.renameTo(cible)) { "Impossible de placer $nom" }
                    temporaire.deleteRecursively()
                }
                else -> throw GradleException("$nom : extraction inconnue « $extraction »")
            }
            archive.delete()
            logger.lifecycle("$nom : prêt.")
        }
    }
}

tasks.register<TelechargerModeles>("telechargerModeles") {
    group = "anomie"
    description = "Télécharge les modèles audio et sherpa-onnx dans modeles/ (somme SHA-256 vérifiée)."
    manifeste.set(layout.projectDirectory.file("gradle/modeles.tsv"))
    groupes.set(providers.gradleProperty("groupes").map { it.split(',').map(String::trim) }.orElse(emptyList()))
    dossier.set(layout.projectDirectory.dir("modeles"))
}

// Bibliothèque sherpa-onnx pour le banc (absente de Maven Central) : nécessaire à la compilation de :bench.
tasks.register<TelechargerModeles>("telechargerBibliothequesJvm") {
    group = "anomie"
    description = "Télécharge sherpa-onnx JVM dans modeles/ (somme SHA-256 vérifiée)."
    manifeste.set(layout.projectDirectory.file("gradle/modeles.tsv"))
    groupes.set(listOf("jvm"))
    dossier.set(layout.projectDirectory.dir("modeles"))
}

// AAR sherpa-onnx pour l'application Android : nécessaire à la compilation de :app.
tasks.register<TelechargerModeles>("telechargerAarAndroid") {
    group = "anomie"
    description = "Télécharge l'AAR sherpa-onnx dans modeles/ (somme SHA-256 vérifiée)."
    manifeste.set(layout.projectDirectory.file("gradle/modeles.tsv"))
    groupes.set(listOf("android"))
    dossier.set(layout.projectDirectory.dir("modeles"))
}
