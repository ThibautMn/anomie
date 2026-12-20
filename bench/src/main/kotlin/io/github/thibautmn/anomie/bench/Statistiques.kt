package io.github.thibautmn.anomie.bench

import java.util.Locale
import kotlin.math.ceil
import kotlin.math.floor

object Statistiques {

    /**
     * Centile par interpolation linéaire entre les rangs voisins (méthode par défaut de numpy).
     * Avec 40 valeurs, le 95e centile tombe entre la 38e et la 39e : c'est un ordre de grandeur.
     */
    fun centile(valeurs: List<Double>, p: Double): Double? {
        if (valeurs.isEmpty()) return null
        require(p in 0.0..100.0) { "Centile hors de 0..100 : $p" }
        val tries = valeurs.sorted()
        val position = (tries.size - 1) * p / 100.0
        val bas = floor(position).toInt()
        val haut = ceil(position).toInt()
        return tries[bas] + (tries[haut] - tries[bas]) * (position - bas)
    }

    fun moyenne(valeurs: List<Double>): Double? = if (valeurs.isEmpty()) null else valeurs.sum() / valeurs.size

    /** Part en pourcentage, arrondie à l'unité : « 37/40 (93 %) ». */
    fun part(n: Int, total: Int): String =
        if (total == 0) "—" else "$n/$total (${Math.round(100.0 * n / total)} %)"

    fun ms(v: Double?): String = v?.let { Math.round(it).toString() } ?: "—"

    fun dollars(v: Double?, decimales: Int = 5): String = v?.let { String.format(Locale.ROOT, "%.${decimales}f", it) } ?: "—"
}
