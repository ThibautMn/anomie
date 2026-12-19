package io.github.thibautmn.anomie.core.texte

import java.text.Normalizer

/**
 * Découpage et normalisation du texte reconnu.
 *
 * - Minuscules, apostrophes typographiques ramenées à « ' ».
 * - Découpage sur les espaces, la ponctuation et les traits d'union (« passe-moi » → passe, moi).
 * - Élision : « l'eau » → « l », « eau » (le mot-outil élidé garde sa lettre seule),
 *   sauf pour quelques mots où l'apostrophe est interne (« aujourd'hui »).
 * - Les accents sont conservés : [sansAccents] sert aux comparaisons.
 */
object Normalisation {

    private val apostropheInterne = setOf("aujourd'hui", "quelqu'un", "quelqu'une", "presqu'île", "prud'homme")

    private val separateurs = Regex("[^\\p{L}\\p{N}']+")

    fun tokens(texte: String): List<String> {
        val resultat = mutableListOf<String>()
        val brut = texte.lowercase().replace('’', '\'').replace('`', '\'')
        for (morceau in brut.split(separateurs)) {
            if (morceau.isEmpty()) continue
            decouperElision(morceau.trim('\''), resultat)
        }
        return resultat
    }

    private fun decouperElision(mot: String, sortie: MutableList<String>) {
        if (mot.isEmpty()) return
        if (mot in apostropheInterne || '\'' !in mot) {
            sortie += mot
            return
        }
        val i = mot.indexOf('\'')
        val avant = mot.substring(0, i)
        if (avant.isNotEmpty()) sortie += avant
        decouperElision(mot.substring(i + 1), sortie)
    }

    /** Minuscules sans accents ni ligatures : « Sécateur » → « secateur », « œuf » → « oeuf ». */
    fun sansAccents(texte: String): String =
        sansDiacritiques(texte.lowercase().replace("œ", "oe").replace("æ", "ae"))

    /** Retire les accents sans changer la casse. */
    fun sansDiacritiques(texte: String): String =
        Normalizer.normalize(texte, Normalizer.Form.NFD).replace(diacritiques, "")

    private val diacritiques = Regex("\\p{M}+")

    /** Clé de comparaison d'un mot : sans accents, lettres et chiffres seulement. */
    fun cle(mot: String): String = sansAccents(mot).filter { it.isLetterOrDigit() }
}
