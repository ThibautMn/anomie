package io.github.thibautmn.anomie.core.prompt

import io.github.thibautmn.anomie.core.Fixtures
import io.github.thibautmn.anomie.core.blocage.Remplacement
import io.github.thibautmn.anomie.core.voix.Voix
import java.time.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class GabaritTest {
    private val schema = mapOf("a" to setOf("x"), "b" to emptySet<String>())

    @Test
    fun `sections et champs`() {
        val g = Gabarit.lire("t", "=== a ===\nbonjour {{x}}\n\n=== b ===\nrien\n", schema)
        assertEquals("bonjour X", g.remplir("a", mapOf("x" to "X")))
        assertEquals("rien", g.section("b"))
    }

    @Test
    fun `une faute dans le gabarit est vue au chargement`() {
        assertFailsWith<IllegalArgumentException> { Gabarit.lire("t", "=== a ===\n{{y}}\n=== b ===\n", schema) }
        assertFailsWith<IllegalArgumentException> { Gabarit.lire("t", "=== a ===\n{{x}}\n", schema) }
        assertFailsWith<IllegalArgumentException> { Gabarit.lire("t", "=== a ===\n=== b ===\n=== c ===\n", schema) }
        assertFailsWith<IllegalArgumentException> { Gabarit.lire("t", "avant\n=== a ===\n=== b ===\n", schema) }
        assertFailsWith<IllegalArgumentException> {
            Gabarit.lire("t", "=== a ===\n=== b ===\n", schema, obligatoires = mapOf("a" to setOf("x")))
        }
    }

    @Test
    fun `un champ non fourni est une erreur, une valeur n'est pas relue comme gabarit`() {
        val g = Gabarit.lire("t", "=== a ===\n{{x}}\n=== b ===\n", schema)
        assertFailsWith<IllegalArgumentException> { g.remplir("a", emptyMap()) }
        assertEquals("{{x}} \$1", g.remplir("a", mapOf("x" to "{{x}} \$1")))
    }
}

class ConstructeurPromptTest {
    private val demande = DemandePrediction(
        phrase = "je vais chez",
        echanges = listOf(
            EchangeContexte(Voix.AUTRE, "tu as vu qui hier", 1.0, 20_000),
            EchangeContexte(Voix.AUTRE, "météo à la télé", 0.1, 15_000),
            EchangeContexte(Voix.ELLE, "oui", 1.0, 10_000),
            EchangeContexte(Voix.INCONNUE, "ah bon", 0.8, 5_000),
        ),
        externe = ContexteExterne(
            heureLocale = LocalDateTime.of(2026, 12, 17, 9, 5),
            proches = listOf(Proche("Marie", "fille")),
            motsMemoire = listOf("pharmacie", "jardin"),
            faits = listOf("Marie vient le jeudi"),
        ),
    )

    @Test
    fun `remplit le gabarit, sans les phrases de fond`() {
        val p = ConstructeurPrompt(Fixtures.gabarit()).construire(demande)
        assertEquals(RoleMessage.SYSTEME, p.messages[0].role)
        assertEquals("SYS 3-5", p.messages[0].contenu)
        assertEquals(
            """
            P=je vais chez
            E=AUTRE[1.0] tu as vu qui hier
            ELLE[1.0] oui
            INCONNU[0.8] ah bon
            R=Marie/fille
            M=pharmacie
            jardin
            F=Marie vient le jeudi
            H=09:05 jeudi
            """.trimIndent(),
            p.messages[1].contenu,
        )
        assertEquals(3, p.echangesRetenus)
        assertFalse(p.horsBudget)
    }

    @Test
    fun `listes vides`() {
        val p = ConstructeurPrompt(Fixtures.gabarit()).construire(DemandePrediction("le truc", emptyList(), ContexteExterne()))
        assertEquals("P=le truc\nE=-\nR=-\nM=-\nF=-\nH= ", p.messages[1].contenu)
    }

    @Test
    fun `budget dépassé, on retire d'abord les échanges les plus anciens, jamais la phrase`() {
        val budgetSerre = ReglagesPrompt(budgetTokens = 60)
        val p = ConstructeurPrompt(Fixtures.gabarit(), budgetSerre).construire(demande)
        assertTrue(p.echangesRetenus < 3)
        assertTrue(p.messages[1].contenu.contains("P=je vais chez"))
        if (p.echangesRetenus > 0) assertTrue(p.messages[1].contenu.contains("ah bon"), "le plus récent est gardé")
        val impossible = ConstructeurPrompt(Fixtures.gabarit(), ReglagesPrompt(budgetTokens = 5)).construire(demande)
        assertTrue(impossible.horsBudget)
        assertEquals(0, impossible.echangesRetenus)
        assertTrue(impossible.messages[1].contenu.contains("P=je vais chez"))
    }

    @Test
    fun `estimation des tokens`() {
        assertEquals(4, EstimateurTokens().estimer("je vais chez"))
        assertEquals(0, EstimateurTokens().estimer(""))
        assertEquals(6, EstimateurTokens(caracteresParToken = 2.2).estimer("je vais chez"))
    }

    @Test
    fun `truc dans la phrase, section du remplacement, et gabarit v1 encore lisible`() {
        val r = Remplacement("j'ai allumé le ", "truc", "")
        val p = ConstructeurPrompt(Fixtures.gabarit()).construire(DemandePrediction("j'ai allumé le truc", emptyList(), ContexteExterne(), r))
        assertTrue(p.messages[1].contenu.startsWith("P=j'ai allumé le [truc]\n"), p.messages[1].contenu)

        val v1 = Fixtures.GABARIT_FICTIF
            .replace("P={{phrase_bloquee}}", "P={{phrase}}")
            .substringBefore("=== phrase_inachevee ===").trimEnd()
        val g = Gabarit.lire("fictif_v1", v1, ConstructeurPrompt.SCHEMA_V1, ConstructeurPrompt.OBLIGATOIRES_V1)
        val p1 = ConstructeurPrompt(g).construire(DemandePrediction("j'ai allumé le truc", emptyList(), ContexteExterne(), r))
        assertTrue(p1.messages[1].contenu.startsWith("P=j'ai allumé le truc\n"), p1.messages[1].contenu)
    }
}
