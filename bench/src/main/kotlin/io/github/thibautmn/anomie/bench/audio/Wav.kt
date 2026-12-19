package io.github.thibautmn.anomie.bench.audio

import io.github.thibautmn.anomie.core.audio.FREQUENCE_HZ
import io.github.thibautmn.anomie.core.audio.FormatWav
import io.github.thibautmn.anomie.core.audio.IdMicro
import io.github.thibautmn.anomie.core.audio.SourceAudio
import io.github.thibautmn.anomie.core.audio.Trame
import java.io.File

/** Fichiers WAV PCM 16 bits : le format lui-même est dans `:core` ([FormatWav]). */
object Wav {
    fun lire(fichier: File): ShortArray = FormatWav.decoder(fichier.readBytes(), fichier.name)

    fun ecrire(fichier: File, echantillons: ShortArray) {
        fichier.parentFile?.mkdirs()
        fichier.writeBytes(FormatWav.encoder(echantillons))
    }

    fun versFlottants(e: ShortArray): FloatArray = FloatArray(e.size) { e[it] / 32768f }
}

/**
 * Source audio lue dans un fichier WAV, en trames de 32 ms (512 échantillons, la fenêtre de Silero).
 * Le temps est simulé : la trame n est datée de n × 32 ms après [origineMs].
 */
class SourceWav(
    private val echantillons: ShortArray,
    private val micro: IdMicro = IdMicro.TELEPHONE,
    private val origineMs: Long = 0,
    private val tailleTrame: Int = 512,
) : SourceAudio {
    constructor(fichier: File, micro: IdMicro = IdMicro.TELEPHONE) : this(Wav.lire(fichier), micro)

    private var position = 0
    val dureeMs: Long get() = echantillons.size * 1000L / FREQUENCE_HZ

    override fun lire(): Trame? {
        if (position >= echantillons.size) return null
        val fin = minOf(position + tailleTrame, echantillons.size)
        val trame = Trame(origineMs + position * 1000L / FREQUENCE_HZ, echantillons.copyOfRange(position, fin), micro)
        position = fin
        return trame
    }

    override fun close() {
        position = echantillons.size
    }
}
