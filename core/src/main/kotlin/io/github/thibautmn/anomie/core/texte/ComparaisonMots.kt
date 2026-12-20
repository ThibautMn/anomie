package io.github.thibautmn.anomie.core.texte

/**
 * Comparaison tolérante entre ce que la reconnaissance a entendu et un mot attendu :
 * même clé, ou distance d'édition faible avec le même premier son, ou même prononciation.
 */
object ComparaisonMots {

    /**
     * Distance d'édition tolérée selon la longueur du mot attendu : aucune pour les
     * mots très courts (« Ma » ne doit pas valoir « la »), 1 jusqu'à 6 lettres, 2 au-delà.
     */
    fun distanceToleree(longueur: Int): Int = when {
        longueur <= 3 -> 0
        longueur <= 6 -> 1
        else -> 2
    }

    fun proches(entendu: String, attendu: String): Boolean {
        val a = Normalisation.cle(entendu)
        val b = Normalisation.cle(attendu)
        if (a.isEmpty() || b.isEmpty()) return false
        if (a == b) return true
        val pa = Phonetique.cle(entendu)
        val pb = Phonetique.cle(attendu)
        // La tolérance ne vaut qu'entre mots qui commencent par le même son : le début est ce qu'on
        // lui a soufflé. Sans cela, « est » (dans « est-ce que ») valait « test », à une lettre près.
        val memeDebut = pa.isNotEmpty() && pb.isNotEmpty() && pa[0] == pb[0]
        if (memeDebut && DistanceEdition.distance(a, b) <= distanceToleree(b.length)) return true
        return pa.length >= 2 && pa == pb
    }

    /**
     * Cherche une expression (un ou plusieurs mots : « pomme de terre ») dans une suite
     * de mots entendus. Les déterminants en tête de l'expression sont ignorés.
     * Renvoie la position du premier mot trouvé, ou null.
     */
    fun chercher(tokensEntendus: List<String>, expression: String): IntRange? {
        val attendus = Normalisation.tokens(expression).dropWhile { Normalisation.cle(it) in MotsOutils.determinants }
        if (attendus.isEmpty() || tokensEntendus.size < attendus.size) return null
        val attenduColle = attendus.joinToString("")
        for (debut in 0..tokensEntendus.size - attendus.size) {
            val fenetre = tokensEntendus.subList(debut, debut + attendus.size)
            if (proches(fenetre.joinToString(""), attenduColle)) return debut until debut + attendus.size
        }
        return null
    }

    /**
     * Vrai si le mot commence, à l'oreille, par le début de mot prononcé :
     * « ché » → « chaise » oui, « chemise » non ; « Ma » → « Martine » oui.
     */
    fun commencePar(mot: String, debut: String): Boolean {
        val cleMot = Phonetique.cle(mot)
        val cleDebut = Phonetique.cle(debut)
        if (cleDebut.isEmpty() || cleMot.length <= cleDebut.length) return false
        return cleMot.startsWith(cleDebut)
    }
}
