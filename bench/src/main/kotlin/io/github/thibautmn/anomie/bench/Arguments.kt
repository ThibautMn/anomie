package io.github.thibautmn.anomie.bench

import io.github.thibautmn.anomie.llm.ConfigLlm
import java.io.File
import java.util.Properties

/** Arguments de la ligne de commande : `--nom valeur` ou `--drapeau`, plus des arguments libres. */
class Arguments(brut: List<String>) {
    private val options = mutableMapOf<String, String>()
    private val drapeaux = mutableSetOf<String>()
    val libres = mutableListOf<String>()

    init {
        var i = 0
        while (i < brut.size) {
            val a = brut[i]
            if (a.startsWith("--")) {
                val nom = a.removePrefix("--")
                val suivant = brut.getOrNull(i + 1)
                if (suivant != null && !suivant.startsWith("--")) {
                    options[nom] = suivant
                    i++
                } else {
                    drapeaux += nom
                }
            } else {
                libres += a
            }
            i++
        }
    }

    fun texte(nom: String): String? = options[nom]
    fun texte(nom: String, defaut: String): String = options[nom] ?: defaut
    fun entier(nom: String, defaut: Int): Int = options[nom]?.toIntOrNull() ?: defaut
    fun long(nom: String, defaut: Long): Long = options[nom]?.toLongOrNull() ?: defaut
    fun drapeau(nom: String): Boolean = nom in drapeaux
    fun liste(nom: String, defaut: List<String>): List<String> =
        options[nom]?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() } ?: defaut
}

/** Lecture de `local.properties` (clé Mammouth), dont le chemin est donné par Gradle. */
object ConfigurationLocale {
    fun proprietes(): Properties {
        val chemin = System.getProperty("anomie.localProperties") ?: "local.properties"
        val fichier = File(chemin)
        require(fichier.isFile) { "Configuration locale introuvable : $chemin" }
        return Properties().apply { fichier.inputStream().use { load(it) } }
    }

    fun llm(): ConfigLlm = ConfigLlm.depuisProprietes(proprietes())
}
