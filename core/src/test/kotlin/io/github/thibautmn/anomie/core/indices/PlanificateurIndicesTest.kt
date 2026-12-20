package io.github.thibautmn.anomie.core.indices

import io.github.thibautmn.anomie.core.Fixtures.MARIE
import io.github.thibautmn.anomie.core.Fixtures.MARTINE
import io.github.thibautmn.anomie.core.Fixtures.PAUL
import io.github.thibautmn.anomie.core.Fixtures.PIERRE
import io.github.thibautmn.anomie.core.prediction.Candidat
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class PlanificateurIndicesTest {
    private fun plan(vararg c: Candidat, fini: Boolean = true) = PlanificateurIndices(candidatsSansReactionMax = 10).apply {
        c.forEachIndexed { i, cand -> candidatRecu(i, cand) }
        if (fini) terminerFlux()
    }

    private fun Decision.resume(): String = when (this) {
        is Decision.Prononcer -> etape.type.name.lowercase() + ":" + if (etape.type == TypeEtape.DEBUT) etape.debut else etape.candidat?.mot
        Decision.Attendre -> "attendre"
        Decision.Fin -> "fin"
    }

    @Test
    fun `le début du premier candidat peut être donné avant le reste du candidat`() {
        val p = PlanificateurIndices()
        assertEquals(Decision.Attendre, p.demarrer())
        p.debutRecu(0, "Ma")
        val d = p.demarrer()
        assertIs<Decision.Prononcer>(d)
        assertEquals(Etape(0, TypeEtape.DEBUT, "Ma", null), d.etape)
        assertEquals("attendre", p.apresSilence().resume(), "le sens attend le candidat complet")
        p.candidatRecu(0, MARIE)
        assertEquals("sens:Marie", p.reprendre().resume())
    }

    @Test
    fun `silence, début, sens, mot, puis candidats regroupés par début commun`() {
        // Ordre du LLM : Marie (Ma), Pierre (Pi), Martine (Ma), Paul (Po).
        val p = plan(MARIE, PIERRE, MARTINE, PAUL)
        val suite = mutableListOf(p.demarrer().resume())
        repeat(9) { suite += p.apresSilence().resume() }
        assertEquals(
            listOf(
                "debut:Ma", "sens:Marie", "mot:Marie",
                "sens:Martine", "mot:Martine", // même début : pas de nouveau « Ma… »
                "debut:Pi", "sens:Pierre", "mot:Pierre",
                "debut:Po", "sens:Paul",
            ),
            suite,
        )
    }

    @Test
    fun `non après un début écarte tout le groupe de ce début`() {
        val p = plan(MARIE, PIERRE, MARTINE)
        assertEquals("debut:Ma", p.demarrer().resume())
        assertEquals("debut:Pi", p.apresNon().resume())
        assertEquals(listOf("ma", "pi"), p.debutsDonnes())
    }

    @Test
    fun `non après le mot écarte seulement ce candidat`() {
        val p = plan(MARIE, PIERRE, MARTINE)
        p.demarrer(); p.apresSilence(); p.apresSilence()
        assertEquals("sens:Martine", p.apresNon().resume())
    }

    @Test
    fun `oui après un début ou un sens, le mot entier tout de suite`() {
        val p = plan(MARIE, PIERRE, MARTINE)
        p.demarrer()
        assertEquals("mot:Marie", p.apresOui().resume(), "oui après le début")
        val q = plan(MARIE, PIERRE, MARTINE)
        q.demarrer()
        assertEquals("sens:Marie", q.apresSilence().resume())
        assertEquals("mot:Marie", q.apresOui().resume(), "oui après le sens")
    }

    @Test
    fun `arrêt après trop de candidats sans réaction`() {
        val p = PlanificateurIndices(candidatsSansReactionMax = 1).apply {
            candidatRecu(0, MARIE); candidatRecu(1, PIERRE); terminerFlux()
        }
        p.demarrer(); p.apresSilence(); p.apresSilence()
        assertEquals(Decision.Fin, p.apresSilence())
        assertNull(p.etapeCourante)
    }

    @Test
    fun `candidat invalide ou flux fini sans lui`() {
        val p = PlanificateurIndices()
        p.debutRecu(0, "Ma")
        p.demarrer()
        p.candidatInvalide(0)
        p.candidatRecu(1, PIERRE)
        assertEquals("debut:Pi", p.apresSilence().resume())
        val q = PlanificateurIndices()
        q.debutRecu(0, "Ma")
        q.demarrer()
        q.terminerFlux()
        assertEquals(Decision.Fin, q.apresSilence())
    }

    @Test
    fun `candidats au-delà du maximum ignorés, débuts comparés sans casse ni ponctuation`() {
        val p = PlanificateurIndices(candidatsMax = 1)
        p.candidatRecu(0, MARIE)
        p.candidatRecu(1, PIERRE)
        assertEquals(listOf(MARIE), p.candidatsRecus())
        assertEquals("ma", PlanificateurIndices.normaliserDebut(" MA… "))
        assertEquals("ché", PlanificateurIndices.normaliserDebut("Ché-"))
    }
}
