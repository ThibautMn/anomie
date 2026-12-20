package io.github.thibautmn.anomie.core.texte

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NormalisationTest {
    @Test
    fun `découpe la ponctuation, les traits d'union et les élisions`() {
        assertEquals(listOf("passe", "moi", "l", "eau"), Normalisation.tokens("Passe-moi l’eau !"))
        assertEquals(listOf("je", "vais", "chez", "euh"), Normalisation.tokens("Je vais chez… euh"))
        assertEquals(listOf("c", "est", "aujourd'hui"), Normalisation.tokens("C'est aujourd'hui."))
        assertEquals(listOf("jusqu", "à", "demain"), Normalisation.tokens("jusqu'à demain"))
    }

    @Test
    fun `retire accents et ligatures`() {
        assertEquals("secateur", Normalisation.sansAccents("Sécateur"))
        assertEquals("oeuf", Normalisation.cle("Œuf"))
        assertEquals("Ecole", Normalisation.sansDiacritiques("École"))
    }
}

class DistanceEditionTest {
    @Test
    fun `distances usuelles`() {
        assertEquals(0, DistanceEdition.distance("marie", "marie"))
        assertEquals(1, DistanceEdition.distance("marie", "mari"))
        assertEquals(1, DistanceEdition.distance("secateur", "secatuer")) // transposition
        assertEquals(3, DistanceEdition.distance("", "abc"))
        assertEquals(3, DistanceEdition.distance("chien", "chat"))
    }
}

class PhonetiqueTest {
    private fun memeSon(a: String, b: String) = assertEquals(Phonetique.cle(a), Phonetique.cle(b), "$a / $b")
    private fun sonsDifferents(a: String, b: String) =
        assertNotEquals(Phonetique.cle(a), Phonetique.cle(b), "$a / $b")

    @Test
    fun `homophones et fautes de reconnaissance`() {
        memeSon("Marie", "mari")
        memeSon("pain", "pin")
        memeSon("chaise", "chaises")
        memeSon("sécateur", "sécatteur")
        memeSon("téléphone", "téléfone")
        memeSon("Pierre", "pierres")
        memeSon("marcher", "marché")
        memeSon("cinéma", "sinéma")
    }

    @Test
    fun `mots proches à l'écrit mais pas à l'oreille`() {
        sonsDifferents("Martine", "Martin")
        sonsDifferents("chaise", "chemise")
        sonsDifferents("poisson", "poison")
    }

    @Test
    fun `mot vide`() {
        assertEquals("", Phonetique.cle(""))
        assertEquals("", Phonetique.cle("…"))
    }
}

class ComparaisonMotsTest {
    @Test
    fun `tolère les fautes, pas les mots courts différents`() {
        assertTrue(ComparaisonMots.proches("Marie", "marie"))
        assertTrue(ComparaisonMots.proches("mari", "Marie"))
        assertTrue(ComparaisonMots.proches("sécatuer", "sécateur"))
        assertFalse(ComparaisonMots.proches("la", "ma"))
        assertFalse(ComparaisonMots.proches("chemise", "chaise"))
        // Journal du 2026-12-20 : « est-ce que tu » validait « test ». Le premier son doit être le même.
        assertFalse(ComparaisonMots.proches("est", "test"))
        assertFalse(ComparaisonMots.proches("porte", "sorte"))
        assertTrue(ComparaisonMots.proches("farmacie", "pharmacie"), "même premier son, écrit autrement")
    }

    @Test
    fun `cherche une expression de plusieurs mots, sans son déterminant`() {
        val entendus = Normalisation.tokens("oui la pomme de terre voilà")
        assertEquals(2..4, ComparaisonMots.chercher(entendus, "pomme de terre"))
        assertEquals(2..2, ComparaisonMots.chercher(Normalisation.tokens("passe le sécateur"), "le sécateur"))
        assertNull(ComparaisonMots.chercher(entendus, "carotte"))
        assertEquals(0..1, ComparaisonMots.chercher(Normalisation.tokens("Jean Pierre"), "Jean-Pierre"))
    }

    @Test
    fun `commence par le début prononcé`() {
        assertTrue(ComparaisonMots.commencePar("chaise", "ché"))
        assertFalse(ComparaisonMots.commencePar("chemise", "ché"))
        assertTrue(ComparaisonMots.commencePar("Martine", "Ma"))
        assertTrue(ComparaisonMots.commencePar("sécateur", "sé"))
        assertFalse(ComparaisonMots.commencePar("ma", "Ma"))
        // Débuts réellement proposés par les modèles pour « coiffeur » (sonde du 2026-12-19).
        for (debut in listOf("kwa", "koi", "coi", "coif")) assertTrue(ComparaisonMots.commencePar("coiffeur", debut), debut)
        assertFalse(ComparaisonMots.commencePar("coiffeur", "co"))
    }
}
