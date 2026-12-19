package io.github.thibautmn.anomie.core.prediction

import io.github.thibautmn.anomie.core.Fixtures
import io.github.thibautmn.anomie.core.Fixtures.MARIE
import io.github.thibautmn.anomie.core.Fixtures.MARTINE
import io.github.thibautmn.anomie.core.Fixtures.PIERRE
import io.github.thibautmn.anomie.core.prediction.LecteurCandidatsFlux.Resultat
import io.github.thibautmn.anomie.core.prediction.LecteurCandidatsFlux.Signal
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

class LecteurJsonIncrementalTest {
    private fun lire(vararg morceaux: String): List<EvenementJson> {
        val evenements = mutableListOf<EvenementJson>()
        val lecteur = LecteurJsonIncremental { evenements += it }
        morceaux.forEach { lecteur.ajouter(it) }
        lecteur.terminer()
        return evenements
    }

    @Test
    fun `valeurs, échappements et chemins, quel que soit le découpage`() {
        val json = """{"a":[1,-2.5e3,true,null],"b":"x\"yé\n","c":{}}"""
        val entier = lire(json)
        val caractereParCaractere = lire(*json.map { it.toString() }.toTypedArray())
        assertEquals(entier, caractereParCaractere)
        val valeurs = entier.filterIsInstance<EvenementJson.Valeur>()
        assertEquals(listOf(Segment.Cle("a"), Segment.Index(1)), valeurs[1].chemin)
        assertEquals(-2500.0, valeurs[1].valeur.content.toDouble())
        assertEquals(JsonPrimitive("x\"yé\n"), valeurs[4].valeur)
    }

    @Test
    fun `tolère une clôture Markdown autour du document`() {
        val evenements = lire("```json\n{\"a\":1}\n```")
        assertEquals(3, evenements.size)
    }

    @Test
    fun `erreurs de syntaxe`() {
        assertFailsWith<ErreurJson> { lire("Voici : {\"a\":1}") }
        assertFailsWith<ErreurJson> { lire("{\"a\":1,}") }
        assertFailsWith<ErreurJson> { lire("{\"a\":1} et voilà") }
        assertFailsWith<ErreurJson> { lire("{\"a\":tru}") }
        assertFailsWith<ErreurJson> { lire("{\"a\":1") }
    }
}

class LecteurCandidatsFluxTest {
    @Test
    fun `le début du premier candidat est signalé avant la fin de ce candidat`() {
        val json = Fixtures.json(MARIE, PIERRE, MARTINE)
        val lecteur = LecteurCandidatsFlux()
        val finDebut = json.indexOf("\"Ma\"") + 4
        val signaux1 = lecteur.ajouter(json.substring(0, finDebut))
        assertEquals(listOf<Signal>(Signal.DebutRecu(0, "Ma")), signaux1)
        val signaux2 = lecteur.ajouter(json.substring(finDebut))
        assertEquals(Signal.CandidatRecu(0, MARIE), signaux2.first())
        assertEquals(3, signaux2.count { it is Signal.CandidatRecu })
        val r = lecteur.terminer()
        assertIs<Resultat.Valide>(r)
        assertEquals(listOf(MARIE, PIERRE, MARTINE), r.candidatsValides)
    }

    @Test
    fun `validation stricte, nombre de candidats`() {
        val lecteur = LecteurCandidatsFlux()
        lecteur.ajouter(Fixtures.json(MARIE, PIERRE))
        val r = lecteur.terminer()
        assertIs<Resultat.Invalide>(r)
        assertEquals(2, r.candidatsValides.size, "les candidats valides restent utilisables")
    }

    @Test
    fun `validation stricte, champs exacts et chaînes non vides`() {
        fun raison(json: String): String {
            val lecteur = LecteurCandidatsFlux(ReglagesPrediction(candidatsMin = 1))
            lecteur.ajouter(json)
            return (lecteur.terminer() as Resultat.Invalide).raison
        }
        assertTrue("absent" in raison("""{"candidats":[{"mot":"a","debut":"a","variantes":[]}]}"""))
        assertTrue("vide" in raison("""{"candidats":[{"mot":" ","debut":"a","indice_sens":"b","variantes":[]}]}"""))
        assertTrue("inconnu" in raison("""{"candidats":[{"mot":"a","debut":"a","indice_sens":"b","variantes":[],"proba":0.9}]}"""))
        assertTrue("chaîne" in raison("""{"candidats":[{"mot":1,"debut":"a","indice_sens":"b","variantes":[]}]}"""))
        assertTrue("tableau" in raison("""{"candidats":[{"mot":"a","debut":"a","indice_sens":"b","variantes":"a"}]}"""))
        assertTrue("racine" in raison("""{"candidats":[],"commentaire":"x"}"""))
        assertTrue("double" in raison("""{"candidats":[{"mot":"a","debut":"a","indice_sens":"b","variantes":[]},{"mot":"A","debut":"a","indice_sens":"b","variantes":[]}]}"""))
        assertTrue("trop long" in raison("""{"candidats":[{"mot":"a","debut":"abcdefghij","indice_sens":"b","variantes":[]}]}"""))
        assertTrue("absent" in raison("""{}"""))
    }

    @Test
    fun `erreur de syntaxe au fil du flux`() {
        val lecteur = LecteurCandidatsFlux()
        val signaux = lecteur.ajouter("Bien sûr ! {")
        assertIs<Signal.FluxInvalide>(signaux.single())
        assertTrue(lecteur.ajouter("\"candidats\":[]}").isEmpty(), "plus rien n'est lu après l'erreur")
        assertIs<Resultat.Invalide>(lecteur.terminer())
        assertEquals("Bien sûr ! {\"candidats\":[]}", lecteur.texteBrut)
    }

    @Test
    fun `variantes, le mot lui-même est toujours cherché`() {
        assertEquals(listOf("Marie", "Mari"), MARIE.variantesEtMot)
        assertEquals(listOf("Pierre"), PIERRE.variantesEtMot)
    }
}
