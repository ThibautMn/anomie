package io.github.thibautmn.anomie.core.audio

import kotlin.math.pow

/**
 * Gain numérique fixe, appliqué à chaque trame avant la chaîne (détecteur, reconnaissance,
 * empreinte, volume). La source VOICE_RECOGNITION n'a pas de gain automatique : sa voix
 * arrive à -26 à -40 dBFS, trop bas pour Vosk (Phase 2, § 6.1 : +12 dB font gagner 10 points).
 *
 * Écrêté : un échantillon qui dépasserait la pleine échelle est ramené au maximum.
 */
object GainNumerique {
    fun facteur(gainDb: Double): Double = 10.0.pow(gainDb / 20)

    fun appliquer(echantillons: ShortArray, gainDb: Double): ShortArray {
        if (gainDb == 0.0) return echantillons
        val g = facteur(gainDb)
        return ShortArray(echantillons.size) { (echantillons[it] * g).toInt().coerceIn(-32768, 32767).toShort() }
    }

    fun appliquer(trame: Trame, gainDb: Double): Trame =
        if (gainDb == 0.0) trame else Trame(trame.debutMs, appliquer(trame.echantillons, gainDb), trame.micro)
}
