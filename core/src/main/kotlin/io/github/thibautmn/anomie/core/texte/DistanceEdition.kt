package io.github.thibautmn.anomie.core.texte

import kotlin.math.min

/**
 * Distance d'édition entre deux chaînes (insertion, suppression, substitution,
 * et transposition de deux lettres voisines : « sécatuer » est à 1 de « sécateur »).
 */
object DistanceEdition {

    fun distance(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        // Trois lignes suffisent pour la transposition (alignement optimal de chaînes).
        var avantDerniere = IntArray(b.length + 1)
        var precedente = IntArray(b.length + 1) { it }
        var courante = IntArray(b.length + 1)
        for (i in 1..a.length) {
            courante[0] = i
            for (j in 1..b.length) {
                val cout = if (a[i - 1] == b[j - 1]) 0 else 1
                var d = min(min(precedente[j] + 1, courante[j - 1] + 1), precedente[j - 1] + cout)
                if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) {
                    d = min(d, avantDerniere[j - 2] + 1)
                }
                courante[j] = d
            }
            val recyclee = avantDerniere
            avantDerniere = precedente
            precedente = courante
            courante = recyclee
        }
        return precedente[b.length]
    }
}
