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

class GainNumeriqueTest {
    @Test
    fun `+12 dB multiplie par 4 environ et écrête`() {
        val e = shortArrayOf(1000, -1000, 10_000, -10_000, 0)
        val g = GainNumerique.appliquer(e, 12.0)
        assertEquals(3981, g[0].toInt())
        assertEquals(-3981, g[1].toInt())
        assertEquals(32767, g[2].toInt())
        assertEquals(-32768, g[3].toInt())
        assertEquals(0, g[4].toInt())
        kotlin.test.assertSame(e, GainNumerique.appliquer(e, 0.0), "gain nul : pas de copie")
    }
}

/**
 * Empreinte sur la fenêtre du tour : l'empreinte factice code la durée d'audio reçue et le
 * premier échantillon, pour vérifier ce que la chaîne lui donne.
 */
class FenetreEmpreinteTest {
    private val micro = IdMicro.TELEPHONE

    /** Rend (1, durée en s) : même direction pour tous, sauf si le premier échantillon est négatif (« autre »). */
    private class EmpreinteEspion : EmpreinteVocale {
        override val modele = "espion"
        val durees = mutableListOf<Long>()
        override fun calculer(morceau: MorceauAudio): FloatArray {
            durees += morceau.echantillons.size * 1000L / FREQUENCE_HZ
            return if (morceau.echantillons.first() < 0) floatArrayOf(0f, 1f) else floatArrayOf(1f, 0f)
        }
    }

    /** Détecteur qui rend, à la trame donnée, le morceau programmé. */
    private class DetecteurMorceaux(private val morceaux: Map<Long, MorceauAudio>) : DetecteurParole {
        override fun analyser(trame: Trame): List<TransitionParole> {
            val m = morceaux[trame.debutMs] ?: return emptyList()
            return listOf(TransitionParole.Debut(m.debutMs), TransitionParole.Fin(m))
        }
        override fun reinitialiser() {}
    }

    private class SttMuet : SpeechToText {
        override val nom = "muet"
        override fun debutMorceau(tMs: Long) {}
        override fun accepter(trame: Trame) = emptyList<ResultatStt.Partiel>()
        override fun finMorceau(tMs: Long) = ResultatStt.Final(listOf(MotReconnu("mot", 0, 1)), tMs)
        override fun abandonner() {}
    }

    private fun morceau(debut: Long, fin: Long, signe: Float = 1f) =
        MorceauAudio(debut, fin, FloatArray(((fin - debut) * FREQUENCE_HZ / 1000).toInt()) { signe * 0.1f }, micro)

    private fun passer(vararg morceaux: MorceauAudio, reglages: ReglagesVoix = ReglagesVoix()): Pair<List<Evenement.Morceau>, EmpreinteEspion> {
        val espion = EmpreinteEspion()
        val chaine = ChaineAudio(
            DetecteurMorceaux(morceaux.associateBy { it.finMs }), SttMuet(), espion,
            TriVoix(reglages, ReferencesVoix("espion", mapOf(micro to floatArrayOf(1f, 0f)))),
            ReglagesChaine(gainDbParMicro = emptyMap()),
        )
        val fin = morceaux.maxOf { it.finMs }
        val evenements = (0L..fin step 10).flatMap { chaine.traiter(Trame(it, ShortArray(160), micro)) }
        return evenements.filterIsInstance<Evenement.Morceau>() to espion
    }

    @Test
    fun `un morceau court du même locuteur est jugé sur les 3 dernières secondes du tour`() {
        val (m, espion) = passer(morceau(0, 2_000), morceau(2_500, 3_300))
        assertEquals(listOf(2_000L, 800L, 2_800L), espion.durees, "morceau 1, puis morceau 2 seul, puis fenêtre")
        assertEquals(null, m[0].fenetreMs)
        assertEquals(2_800L, m[1].fenetreMs)
        assertEquals(1f, m[1].ressemblanceMorceau)
        assertEquals(Voix.ELLE, m[1].voix)
    }

    @Test
    fun `la fenêtre est limitée à 3 s, et un long morceau est coupé à 3 s`() {
        val (_, espion) = passer(morceau(0, 5_000), morceau(5_500, 6_500))
        assertEquals(listOf(3_000L, 1_000L, 3_000L), espion.durees)
    }

    @Test
    fun `pas de fenêtre après un changement de locuteur ou un long silence`() {
        val (m1, e1) = passer(morceau(0, 2_000, signe = -1f), morceau(2_500, 3_300))
        assertEquals(listOf(2_000L, 800L), e1.durees, "autre voix avant : morceau seul")
        assertEquals(null, m1[1].fenetreMs)

        val (_, e2) = passer(morceau(0, 2_000), morceau(8_000, 8_800))
        assertEquals(listOf(2_000L, 800L), e2.durees, "6 s d'écart : nouveau tour")
    }
}
