package io.github.thibautmn.anomie.core.audio

import kotlin.math.log10
import kotlin.math.sqrt

/** Volume moyen en dB relatifs à la pleine échelle (0 dBFS = maximum, silence ≈ -90). */
object Volume {
    const val SILENCE_DB = -90f

    fun dbfs(echantillons: FloatArray): Float {
        if (echantillons.isEmpty()) return SILENCE_DB
        var somme = 0.0
        for (e in echantillons) somme += e.toDouble() * e
        val rms = sqrt(somme / echantillons.size)
        if (rms <= 1e-9) return SILENCE_DB
        return (20 * log10(rms)).toFloat().coerceAtLeast(SILENCE_DB)
    }
}
