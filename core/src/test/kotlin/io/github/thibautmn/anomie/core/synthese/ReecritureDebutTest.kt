package io.github.thibautmn.anomie.core.synthese

import kotlin.test.Test
import kotlin.test.assertEquals

/** Les 8 débuts épelés ou mal lus par Google TTS sur le XCover 7 (Phase 2, § 3.4), et ceux bien lus. */
class ReecritureDebutTest {
    private fun r(d: String) = ReecritureDebut.pourSynthese(d)

    @Test
    fun `les débuts épelés reçoivent une graphie de mot`() {
        assertEquals("ède", r("èd"))
        assertEquals("hé", r("é"))
        assertEquals("sein", r("cein"))
        assertEquals("frai", r("frè"))
        assertEquals("ai", r("è"))
        assertEquals("ju", r("jû"))
        assertEquals("ré vèye", r("ré vèy"))
        assertEquals("vère", r("vèr"))
        assertEquals("tête", r("têt"), "ê suivi d'une consonne")
    }

    @Test
    fun `les débuts bien lus ne changent pas, ou gardent leur son`() {
        for (d in listOf("coi", "kwa", "far", "pié", "ma", "ché", "pi", "ès", "bou")) assertEquals(d, r(d))
        assertEquals("mai", r("mè"), "même son que « mè »")
        assertEquals("lai", r("lè"))
    }

    @Test
    fun `exceptions réglables`() {
        assertEquals("pin", ReecritureDebut.pourSynthese("pin", emptyMap()))
        assertEquals("pain", ReecritureDebut.pourSynthese("pin", mapOf("pin" to "pain")))
    }
}
