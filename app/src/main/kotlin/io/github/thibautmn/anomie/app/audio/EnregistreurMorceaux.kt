package io.github.thibautmn.anomie.app.audio

import io.github.thibautmn.anomie.core.audio.FormatWav
import io.github.thibautmn.anomie.core.audio.MorceauAudio
import java.io.File
import java.time.LocalDate

/**
 * Enregistrement optionnel, **désactivé par défaut** : l'audio de chaque morceau de parole,
 * pour constituer plus tard un jeu de test avec sa voix (avec son accord). Un fichier par
 * morceau, `enregistrements/ecoute-AAAA-MM-JJ/m-<début>.wav`, où `<début>` est la date `debut`
 * du morceau dans le journal. Après le gain de la chaîne (écrit dans l'en-tête du journal).
 *
 * Appelé sur le fil du micro : l'écriture d'un morceau de quelques secondes (100 Ko) est brève.
 */
class EnregistreurMorceaux(private val racine: File) {
    fun enregistrer(m: MorceauAudio) {
        val dossier = File(racine, "ecoute-${LocalDate.now()}").apply { mkdirs() }
        val e = ShortArray(m.echantillons.size) { (m.echantillons[it] * 32767f).toInt().coerceIn(-32768, 32767).toShort() }
        File(dossier, "m-${m.debutMs}.wav").writeBytes(FormatWav.encoder(e))
    }
}
