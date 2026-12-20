package io.github.thibautmn.anomie.core.protocole

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ProtocoleTest {
    @Test
    fun `le protocole se lit ligne a ligne`() {
        val jsonl = """
            {"id":"a","type":"scenario","conditions":"pres","consigne":"Lire","reference":"je vais chez","blocage":true,"inconnu":1}

            {"id":"b","type":"alternance","conditions":"tele","consigne":"Parler","duree_s":64,"periode_s":8}
        """.trimIndent()
        val p = ElementProtocole.lire(jsonl)
        assertEquals(listOf("a", "b"), p.map { it.id })
        assertTrue(p[0].blocage)
        assertEquals(8, p[1].periodeS)
    }

    @Test
    fun `les etiquettes disent si le morceau tombe dans un intervalle PARLEZ`() {
        val e = Etiquettes.decoder(Etiquettes(listOf(listOf(0L, 8000L), listOf(16000L, 24000L))).encoder())
        assertTrue(e.parle(1000, 3000))
        assertTrue(e.parle(6000, 9000))
        assertFalse(e.parle(7000, 12000))
        assertFalse(e.parle(9000, 15000))
    }

    @Test
    fun `les erreurs se comptent par mot sans accents ni majuscules`() {
        assertEquals(0, Transcription.erreurs("Je vais à la pharmacie", "je vais a la pharmacie"))
        assertEquals(1, Transcription.erreurs("je vais chez le coiffeur", "je vais chez coiffeur"))
        assertEquals(2, Transcription.erreurs("il est là", "il était là bas"))
        assertEquals("chez", Transcription.dernierMot("je vais chez euh"))
    }

    @Test
    fun `l'empreinte moyenne est normalisee`() {
        val v = EmpreinteMoyenne.calculer(listOf(floatArrayOf(2f, 0f), floatArrayOf(0f, 5f), FloatArray(0)))
        assertEquals(0.7071f, v[0], 1e-3f)
        assertEquals(0.7071f, v[1], 1e-3f)
    }
}
