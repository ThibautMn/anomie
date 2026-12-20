package io.github.thibautmn.anomie.core.reponse

import io.github.thibautmn.anomie.core.Fixtures.MARIE
import io.github.thibautmn.anomie.core.Fixtures.MARTINE
import io.github.thibautmn.anomie.core.Fixtures.PHARMACIE
import io.github.thibautmn.anomie.core.Fixtures.PIERRE
import kotlin.test.Test
import kotlin.test.assertEquals

class ReconnaisseurReponseTest {
    private val r = ReconnaisseurReponse()
    private val contexte = ContexteReponse(MARIE, listOf(MARIE, PIERRE, PHARMACIE), listOf("ma"))

    private fun nature(texte: String, c: ContexteReponse = contexte) = r.reconnaitre(texte, c).nature

    @Test
    fun `oui et non simples`() {
        assertEquals(NatureReponse.OUI, nature("oui"))
        assertEquals(NatureReponse.OUI, nature("c'est ça"))
        assertEquals(NatureReponse.OUI, nature("euh voilà"))
        assertEquals(NatureReponse.NON, nature("non"))
        assertEquals(NatureReponse.NON, nature("non non pas ça"))
        assertEquals(NatureReponse.NON, nature("c'est pas ça"))
    }

    @Test
    fun `négation placée avant le mot`() {
        val rep = r.reconnaitre("non pas Marie", contexte)
        assertEquals(NatureReponse.REJET, rep.nature)
        assertEquals(MARIE, rep.candidat)
        assertEquals(NatureReponse.REJET, nature("c'est pas Pierre"))
    }

    @Test
    fun `elle termine sa phrase avec le mot, ou le répète seulement`() {
        val rep = r.reconnaitre("je vais chez Marie", contexte)
        assertEquals(NatureReponse.MOT_PROPOSE, rep.nature)
        assertEquals("Marie", rep.mot)
        assertEquals(NatureReponse.MOT_REPETE, nature("Marie"))
        assertEquals(NatureReponse.MOT_PROPOSE, nature("oui Marie"), "« oui, Marie » est une confirmation")
        assertEquals(NatureReponse.MOT_REPETE, nature("euh la pharmacie"))
    }

    @Test
    fun `tolère les fautes de la reconnaissance et enregistre le mot bien écrit`() {
        val rep = r.reconnaitre("chez mari", contexte)
        assertEquals(NatureReponse.MOT_PROPOSE, rep.nature)
        assertEquals("Marie", rep.mot)
    }

    @Test
    fun `un autre candidat que le courant`() {
        val rep = r.reconnaitre("non c'est Pierre que je cherchais", contexte)
        assertEquals(NatureReponse.REJET, rep.nature, "négation à moins de 3 mots avant Pierre")
        val rep2 = r.reconnaitre("ah c'est Pierre", contexte)
        assertEquals(NatureReponse.MOT_PROPOSE, rep2.nature)
        assertEquals(PIERRE, rep2.candidat)
    }

    @Test
    fun `un autre mot qui commence par le début proposé`() {
        val rep = r.reconnaitre("Martine", contexte.copy(candidats = listOf(MARIE)))
        assertEquals(NatureReponse.AUTRE_MOT_MEME_DEBUT, rep.nature)
        assertEquals("martine", rep.mot)
        assertEquals(NatureReponse.MOT_REPETE, nature("Martine", contexte.copy(candidats = listOf(MARIE, MARTINE))))
        assertEquals(NatureReponse.AUTRE, nature("ma fille est venue hier"), "« ma » est un mot-outil")
    }

    @Test
    fun `changement de sujet`() {
        assertEquals(NatureReponse.AUTRE, nature("il fait beau aujourd'hui"))
        assertEquals(NatureReponse.AUTRE, nature("euh"))
        assertEquals(NatureReponse.AUTRE, nature("je ne sais pas du tout ce que je voulais te raconter"))
    }

    @Test
    fun `un mot courant à une lettre du candidat ne le valide pas`() {
        val test = io.github.thibautmn.anomie.core.prediction.Candidat("test", "tèst", "Pour vérifier ?", listOf("tests"))
        val c = ContexteReponse(test, listOf(test), listOf("tèst"))
        assertEquals(NatureReponse.AUTRE, nature("est-ce que tu", c))
        assertEquals(NatureReponse.MOT_PROPOSE, nature("je vais refaire un test", c))
    }

    @Test
    fun `sa phrase d'origine redite vaut non, pas une phrase voisine`() {
        val ordinateur = io.github.thibautmn.anomie.core.prediction.Candidat("ordinateur", "or", "Pour écrire ?", listOf("ordinateurs"))
        val c = ContexteReponse(ordinateur, listOf(ordinateur), listOf("or"), phraseOrigine = "j'ai allumé le truc")
        for (redite in listOf("j'ai allumé le truc", "euh j'ai allumé le truc euh", "la souris enfin j'ai allumé le truc", "non j'ai allumé le truc")) {
            assertEquals(NatureReponse.PHRASE_REPETEE, nature(redite, c), redite)
        }
        assertEquals(NatureReponse.AUTRE, nature("j'ai allumé la télé", c), "elle finit autrement")
        assertEquals(NatureReponse.AUTRE, nature("le truc", c), "trop peu de sa phrase")
        assertEquals(NatureReponse.MOT_PROPOSE, nature("j'ai allumé l'ordinateur", c))
        assertEquals(NatureReponse.AUTRE, nature("j'ai allumé le truc", c.copy(phraseOrigine = null)))
    }
}
