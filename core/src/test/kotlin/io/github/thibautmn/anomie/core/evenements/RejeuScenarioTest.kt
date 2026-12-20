package io.github.thibautmn.anomie.core.evenements

import io.github.thibautmn.anomie.core.Fixtures
import io.github.thibautmn.anomie.core.Fixtures.MARIE
import io.github.thibautmn.anomie.core.Fixtures.MARTINE
import io.github.thibautmn.anomie.core.Fixtures.PIERRE
import io.github.thibautmn.anomie.core.blocage.ReglagesBlocage
import io.github.thibautmn.anomie.core.conversation.IssueRecherche
import io.github.thibautmn.anomie.core.conversation.Reglages
import io.github.thibautmn.anomie.core.conversation.TypeValidation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Rejeu d'un journal JSONL écrit à la main, au même format que ceux du téléphone. */
class RejeuScenarioTest {

    private fun journal(nom: String): List<Evenement> {
        val texte = javaClass.getResourceAsStream("/scenarios/$nom.jsonl")!!.use { it.readBytes().toString(Charsets.UTF_8) }
        return CodecJsonl.decoderTout(texte).evenements
    }

    private fun rejouer(reglages: Reglages = Fixtures.REGLAGES): Rejeu.Resultat {
        val entrees = Rejeu.entreesDuJournal(journal("visite_tele"))
        return Rejeu(Fixtures.machine(reglages), LlmScripte(ReponseScriptee(Fixtures.json(MARIE, PIERRE, MARTINE)))).executer(entrees)
    }

    @Test
    fun `visite avec la télé, blocage malgré la télé, puis elle termine sa phrase`() {
        val r = rejouer()
        val blocage = r.evenements<Evenement.Blocage>().single()
        assertEquals(8_000, blocage.t, "2 s après la fin de sa phrase : la télé lointaine ne compte pas comme une reprise")
        assertEquals("je vais aller chez", blocage.phrase)

        val appel = r.effets.map { it.second }.filterIsInstance<io.github.thibautmn.anomie.core.conversation.Effet.AppelerLlm>().single()
        val contexte = appel.messages[1].contenu
        assertTrue("et cet après-midi tu vas où" in contexte, "le proche qui lui parle est dans le contexte")
        assertTrue("météo" !in contexte, "la télé n'y est pas (score « adressée à elle » trop faible)")

        val resultat = r.evenements<Evenement.Resultat>().single()
        assertEquals(IssueRecherche.VALIDE, resultat.issue)
        assertEquals(TypeValidation.COMPLETEE, resultat.validation)
        assertEquals("Marie", resultat.mot)
    }

    @Test
    fun `le même journal rejoué avec un autre seuil`() {
        // Silence requis de 6 s : elle a repris la parole (« chez Marie ») avant, pas de blocage.
        val r = rejouer(Reglages(blocage = ReglagesBlocage(silenceMotOutilMs = 6_000)))
        assertTrue(r.evenements<Evenement.Blocage>().isEmpty())
    }

    @Test
    fun `le journal produit se relit au même format`() {
        val r = rejouer()
        val texte = r.journal.joinToString("\n") { CodecJsonl.encoder(it) }
        assertEquals(r.journal, CodecJsonl.decoderTout(texte).evenements)
    }
}
