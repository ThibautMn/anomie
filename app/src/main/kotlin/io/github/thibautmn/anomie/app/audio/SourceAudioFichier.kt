package io.github.thibautmn.anomie.app.audio

import android.os.SystemClock
import io.github.thibautmn.anomie.core.audio.FREQUENCE_HZ
import io.github.thibautmn.anomie.core.audio.FormatWav
import io.github.thibautmn.anomie.core.audio.IdMicro
import io.github.thibautmn.anomie.core.audio.SourceAudio
import io.github.thibautmn.anomie.core.audio.Trame
import java.io.File

/**
 * Essai de bout en bout sur le téléphone, sans parler : des fichiers WAV joués au rythme réel
 * à la place du micro, séparés par [pauseMs] de silence, puis du silence sans fin. Tout le
 * reste est la vraie application (gain, Silero, Vosk, empreinte, machine, LLM sur le réseau
 * du téléphone, synthèse) : on mesure ainsi le délai réel entre le blocage et le premier indice.
 *
 * Comme pour le micro, les trames qui arrivent pendant la synthèse sont ignorées par la chaîne.
 */
class SourceAudioFichier(
    fichiers: List<File>,
    private val origineMs: Long,
    private val micro: IdMicro = IdMicro.TELEPHONE,
    pauseMs: Long = 20_000,
    private val tailleTrame: Int = 512,
    /** Appelé au début de chaque fichier (nom, date de session) : écrit dans le journal. */
    private val surFichier: (String, Long) -> Unit = { _, _ -> },
) : SourceAudio {
    private class Morceau(val nom: String?, val echantillons: ShortArray)

    private val programme: List<Morceau> = fichiers.flatMap { f ->
        listOf(Morceau(f.nameWithoutExtension, FormatWav.decoder(f.readBytes(), f.name)), Morceau(null, ShortArray((pauseMs * FREQUENCE_HZ / 1000).toInt())))
    }

    @Volatile
    private var ferme = false
    private var indexMorceau = 0
    private var position = 0
    private var lus = 0L
    private val debutMs = SystemClock.elapsedRealtime() - origineMs

    override fun lire(): Trame? {
        if (ferme) return null
        val t = debutMs + lus * 1000 / FREQUENCE_HZ
        // Au rythme réel : on attend que la trame soit « enregistrée ».
        val attente = t + tailleTrame * 1000L / FREQUENCE_HZ - (SystemClock.elapsedRealtime() - origineMs)
        if (attente > 0) Thread.sleep(attente)
        if (ferme) return null
        val e = ShortArray(tailleTrame)
        var rempli = 0
        while (rempli < tailleTrame && indexMorceau < programme.size) {
            val m = programme[indexMorceau]
            if (position == 0 && m.nom != null) surFichier(m.nom, t + rempli * 1000L / FREQUENCE_HZ)
            val n = minOf(tailleTrame - rempli, m.echantillons.size - position)
            m.echantillons.copyInto(e, rempli, position, position + n)
            rempli += n
            position += n
            if (position >= m.echantillons.size) {
                indexMorceau++
                position = 0
            }
        }
        lus += tailleTrame
        return Trame(t, e, micro)
    }

    override fun close() {
        ferme = true
    }
}
