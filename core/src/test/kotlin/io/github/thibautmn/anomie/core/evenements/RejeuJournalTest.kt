package io.github.thibautmn.anomie.core.evenements

import io.github.thibautmn.anomie.core.Fixtures
import io.github.thibautmn.anomie.core.Fixtures.MARIE
import io.github.thibautmn.anomie.core.Fixtures.MARTINE
import io.github.thibautmn.anomie.core.Fixtures.PIERRE
import io.github.thibautmn.anomie.core.blocage.ReglagesBlocage
import io.github.thibautmn.anomie.core.conversation.Reglages
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Rejeu fidèle : un journal « du téléphone » (entrées + décisions) se rejoue à l'identique. */
class RejeuJournalTest {

    /** Une séance simulée, journalisée comme au téléphone : entrées de la chaîne audio, puis décisions. */
    private fun seance(llm: LlmSimule, synthese: SyntheseSimulee = SyntheseSimulee(latenceMs = 180, msParCaractere = 65)): List<Evenement> {
        val texte = javaClass.getResourceAsStream("/scenarios/visite_tele.jsonl")!!.use { it.readBytes().toString(Charsets.UTF_8) }
        val entrees = CodecJsonl.decoderTout(texte).evenements
        val decisions = Rejeu(Fixtures.machine(), llm, synthese).executer(Rejeu.entreesDuJournal(entrees)).journal
        return (entrees + decisions).sortedBy { it.t }
    }

    @Test
    fun `avec les réglages de la séance, mêmes décisions aux mêmes heures`() {
        val journal = seance(LlmScripte(ReponseScriptee(Fixtures.json(MARIE, PIERRE, MARTINE), premierFragmentMs = 830, intervalleMs = 35)))
        val r = RejeuJournal.rejouer(journal, Fixtures.machine(), toleranceMs = 0)
        assertTrue(r.attendues.any { it is Evenement.Blocage } && r.attendues.any { it is Evenement.Resultat })
        assertTrue(r.identique, "écarts : " + r.ecarts)
        assertEquals(0, r.decalageMaxMs)
    }

    @Test
    fun `une réponse invalide suivie du réessai se rejoue aussi`() {
        val journal = seance(LlmScripte(ReponseScriptee("""{"candidats":[{"mot":"Marie""""), ReponseScriptee(Fixtures.json(MARIE, PIERRE, MARTINE))))
        assertEquals(2, journal.filterIsInstance<Evenement.LlmRequete>().size)
        val r = RejeuJournal.rejouer(journal, Fixtures.machine(), toleranceMs = 0)
        assertTrue(r.identique, "écarts : " + r.ecarts)
    }

    @Test
    fun `avec un autre seuil, le rejeu montre ce qui aurait changé`() {
        val journal = seance(LlmScripte(ReponseScriptee(Fixtures.json(MARIE, PIERRE, MARTINE))))
        val autre = Reglages(blocage = ReglagesBlocage(silenceMotOutilMs = 6_000))
        val r = RejeuJournal.rejouer(journal, Fixtures.machine(autre))
        assertTrue(r.obtenues.none { it is Evenement.Blocage }, "elle a repris la parole avant 6 s")
        assertEquals(0, r.ecarts.first().rang)
    }

    @Test
    fun `le résumé affiché ne contient pas les phrases entendues`() {
        val journal = seance(LlmScripte(ReponseScriptee(Fixtures.json(MARIE, PIERRE, MARTINE))))
        val blocage = journal.filterIsInstance<Evenement.Blocage>().single()
        assertTrue(blocage.phrase !in RejeuJournal.resume(blocage))
    }
}
