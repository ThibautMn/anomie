package io.github.thibautmn.anomie.core.evenements

import io.github.thibautmn.anomie.core.audio.IdMicro
import io.github.thibautmn.anomie.core.audio.MotReconnu
import io.github.thibautmn.anomie.core.blocage.ModeTri
import io.github.thibautmn.anomie.core.blocage.RegleBlocage
import io.github.thibautmn.anomie.core.conversation.Reglages
import io.github.thibautmn.anomie.core.voix.Voix
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class CodecJsonlTest {
    @Test
    fun `format d'une ligne`() {
        val ligne = CodecJsonl.encoder(
            Evenement.Morceau(
                t = 3150, micro = IdMicro.TELEPHONE, debut = 1520, fin = 3110, texte = "je vais chez",
                voix = Voix.ELLE, ressemblance = 0.71f, volumeDb = -23.4f, moteur = "vosk",
                mots = listOf(MotReconnu("chez", 2900, 3080, 0.62f)),
            ),
        )
        assertEquals(
            """{"type":"morceau","t":3150,"micro":"telephone","debut":1520,"fin":3110,"texte":"je vais chez",""" +
                """"voix":"elle","ressemblance":0.71,"volume_db":-23.4,"moteur":"vosk","mots":[{"m":"chez","d":2900,"f":3080,"c":0.62}]}""",
            ligne,
        )
    }

    @Test
    fun `aller-retour de tous les types utiles au rejeu`() {
        val evenements = listOf(
            Evenement.Session(0, "2026-12-19T14:03:00+01:00", "0.1.0", Reglages().enJson(), mapOf("modele" to "x")),
            Evenement.ParoleDebut(1520, IdMicro.JACK),
            Evenement.Morceau(3150, IdMicro.JACK, 1520, 3110, "chez", Voix.INCONNUE),
            Evenement.Blocage(5200, RegleBlocage.MOT_OUTIL_SILENCE, ModeTri.PRUDENT, "je vais chez", 2050),
            Evenement.LlmFin(6000, 1, true, null, listOf("Marie"), 800, 60, 0.0002, 790, "{}"),
        )
        val texte = evenements.joinToString("\n") { CodecJsonl.encoder(it) }
        assertEquals(evenements, CodecJsonl.decoderTout(texte).evenements)
    }

    @Test
    fun `lecture tolérante d'un journal abîmé`() {
        val texte = """
            {"type":"parole_debut","t":10,"micro":"telephone"}
            {"type":"nouveau_type_futur","t":20}
            {"type":"parole_debut","t":30,"mic
        """.trimIndent()
        val lecture = CodecJsonl.decoderTout(texte, tolerant = true)
        assertEquals(1, lecture.evenements.size)
        assertEquals(listOf(2, 3), lecture.lignesIgnorees)
        assertFailsWith<IllegalArgumentException> { CodecJsonl.decoderTout(texte) }
    }

    @Test
    fun `réglages partiels, les champs absents gardent leur valeur par défaut`() {
        val r = Reglages.depuisJson("""{"blocage":{"silenceMotOutilMs":2500}}""")
        assertEquals(2500, r.blocage.silenceMotOutilMs)
        assertEquals(Reglages().voix, r.voix)
        assertTrue(r.blocage.motsRemplacement.contains("truc"))
    }
}
