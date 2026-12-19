package io.github.thibautmn.anomie.core.audio

import io.github.thibautmn.anomie.core.evenements.Evenement
import io.github.thibautmn.anomie.core.voix.ReferencesVoix
import io.github.thibautmn.anomie.core.voix.ReglagesVoix
import io.github.thibautmn.anomie.core.voix.TriVoix
import io.github.thibautmn.anomie.core.voix.Voix
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Moteurs factices : le détecteur suit un programme, la reconnaissance compte les trames reçues. */
class ChaineAudioTest {
    private val micro = IdMicro.TELEPHONE

    private class DetecteurProgramme(private val debuts: Set<Long>, private val fins: Map<Long, Long>) : DetecteurParole {
        var reinitialisations = 0
        override fun analyser(trame: Trame): List<TransitionParole> = buildList {
            if (trame.debutMs in debuts) add(TransitionParole.Debut(trame.debutMs))
            fins[trame.debutMs]?.let { debut ->
                add(TransitionParole.Fin(MorceauAudio(debut, trame.finMs, FloatArray(160) { 0.1f }, trame.micro)))
            }
        }
        override fun reinitialiser() { reinitialisations++ }
    }

    private class SttComptable : SpeechToText {
        override val nom = "factice"
        var trames = 0
        var abandons = 0
        override fun debutMorceau(tMs: Long) { trames = 0 }
        override fun accepter(trame: Trame): List<ResultatStt.Partiel> {
            trames++
            return listOf(ResultatStt.Partiel("je vais", trame.finMs))
        }
        override fun finMorceau(tMs: Long) = ResultatStt.Final(listOf(MotReconnu("je", 0, 100), MotReconnu("vais", 100, 300)), tMs)
        override fun abandonner() { abandons++ }
    }

    private class EmpreinteFixe(private val v: FloatArray) : EmpreinteVocale {
        override val modele = "fixe"
        override fun calculer(morceau: MorceauAudio) = v
    }

    private fun trame(debut: Long) = Trame(debut, ShortArray(160), micro) // 10 ms

    private fun chaine(detecteur: DetecteurParole, stt: SpeechToText) = ChaineAudio(
        detecteur, stt, EmpreinteFixe(floatArrayOf(1f, 0f)),
        TriVoix(ReglagesVoix(), ReferencesVoix("fixe", mapOf(micro to floatArrayOf(1f, 0f)))),
        ReglagesChaine(preRollMs = 30),
    )

    @Test
    fun `début, partiels, puis morceau avec voix, volume et mots`() {
        val stt = SttComptable()
        val c = chaine(DetecteurProgramme(setOf(100L), mapOf(200L to 100L)), stt)
        val evenements = (0L..300L step 10).flatMap { c.traiter(trame(it)) }

        assertEquals(Evenement.ParoleDebut(100, micro), evenements.first())
        assertEquals(1, evenements.count { it is Evenement.SttPartiel }, "partiel identique écrit une seule fois")
        val m = evenements.filterIsInstance<Evenement.Morceau>().single()
        assertEquals("je vais", m.texte)
        assertEquals(Voix.ELLE, m.voix)
        assertEquals(1f, m.ressemblance)
        assertEquals(-20f, m.volumeDb!!, 0.01f)
        assertEquals("factice", m.moteur)
        // Pré-enregistrement : les trames 70, 80, 90 (30 ms) + 100 à 200 = 14 trames.
        assertEquals(14, stt.trames)
    }

    @Test
    fun `pendant la synthèse, les trames sont ignorées et le morceau en cours abandonné`() {
        val stt = SttComptable()
        val detecteur = DetecteurProgramme(setOf(100L), mapOf(300L to 100L))
        val c = chaine(detecteur, stt)
        val avant = (0L..150L step 10).flatMap { c.traiter(trame(it)) }
        c.ignorerJusqua(Long.MAX_VALUE)
        val pendant = (160L..250L step 10).flatMap { c.traiter(trame(it)) }
        c.ignorerJusqua(260)
        val apres = (260L..400L step 10).flatMap { c.traiter(trame(it)) }

        assertTrue(avant.any { it is Evenement.ParoleDebut })
        assertTrue(pendant.isEmpty())
        assertTrue(apres.none { it is Evenement.Morceau }, "le morceau commencé avant la synthèse est perdu")
        assertEquals(1, stt.abandons)
        assertEquals(1, detecteur.reinitialisations)
    }
}

class FormatWavTest {
    @Test
    fun `un WAV ecrit se relit a l'identique`() {
        val e = ShortArray(1600) { (it * 37 % 2000 - 1000).toShort() }
        val relu = FormatWav.decoder(FormatWav.encoder(e))
        kotlin.test.assertContentEquals(e, relu)
    }

    @Test
    fun `un WAV a 32 kHz est ramene a 16 kHz`() {
        val e = ShortArray(3200) { 1000 }
        val relu = FormatWav.decoder(FormatWav.encoder(e, frequence = 32_000))
        kotlin.test.assertEquals(1600, relu.size)
        kotlin.test.assertTrue(relu.all { it.toInt() == 1000 })
    }
}
