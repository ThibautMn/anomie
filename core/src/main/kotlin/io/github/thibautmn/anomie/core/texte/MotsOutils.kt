package io.github.thibautmn.anomie.core.texte

/**
 * Listes de mots du français utilisées par plusieurs règles. Toutes les listes sont
 * en clés de comparaison ([Normalisation.cle] : minuscules, sans accents).
 *
 * Les listes qui décident d'un blocage sont dans les réglages (configurables) ;
 * celles-ci ne servent qu'à reconnaître la structure d'une phrase.
 */
object MotsOutils {

    /** Marques d'hésitation, telles que les reconnaissances vocales les écrivent. */
    val hesitations: Set<String> = setOf("euh", "euuh", "euhh", "heu", "hum", "hmm", "mmh", "bah", "ben")

    /** Déterminants : retirés quand on compare un mot entendu à un candidat (« le sécateur »). */
    val determinants: Set<String> = setOf(
        "le", "la", "les", "l", "un", "une", "des", "du", "de", "d",
        "mon", "ma", "mes", "ton", "ta", "tes", "son", "sa", "ses",
        "notre", "nos", "votre", "vos", "leur", "leurs", "ce", "cet", "cette", "ces",
    )

    /**
     * Mots grammaticaux au sens large : ils ne peuvent pas être « le mot cherché »
     * quand on regarde si elle a dit un mot qui commence par le début proposé.
     */
    val grammaticaux: Set<String> = determinants + setOf(
        "a", "au", "aux", "chez", "pour", "avec", "sans", "dans", "sur", "sous", "par", "vers", "entre", "en",
        "et", "ou", "mais", "donc", "or", "ni", "car", "que", "qu", "qui", "quoi", "dont", "si",
        "je", "j", "tu", "il", "elle", "on", "nous", "vous", "ils", "elles", "me", "m", "te", "t", "se", "s",
        "moi", "toi", "lui", "eux", "y", "c", "ca", "cela", "ceci", "n", "ne", "pas", "plus", "non", "oui",
        "est", "es", "suis", "sont", "etait", "ai", "as", "avait", "ont", "va", "vais", "vas", "fait",
        "tres", "bien", "alors", "voila", "aussi", "encore", "deja", "ici", "la", "tout", "tous", "toute",
        "quand", "comme", "comment", "ah", "oh", "eh", "hein",
    ) + hesitations

    fun estHesitation(cle: String): Boolean = cle in hesitations
}
