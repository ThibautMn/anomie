package io.github.thibautmn.anomie.core.blocage

import io.github.thibautmn.anomie.core.texte.Normalisation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DetecteurBlocageTest {
    private val detecteur = DetecteurBlocage()

    private fun regle(phrase: String, confiance: Float? = null) = detecteur.analyser(Normalisation.tokens(phrase), confiance)?.regle

    @Test
    fun `mot de remplacement`() {
        assertEquals(RegleBlocage.MOT_REMPLACEMENT, regle("passe-moi le truc pour couper"))
        assertEquals(RegleBlocage.MOT_REMPLACEMENT, regle("où est le machin"))
        assertEquals(RegleBlocage.MOT_REMPLACEMENT, regle("tu sais la chose"))
    }

    @Test
    fun `expressions normales avec chose`() {
        assertNull(regle("je voudrais quelque chose"))
        assertNull(regle("c'est autre chose"))
        assertNull(regle("il n'y a pas grand-chose"))
    }

    @Test
    fun `mot de remplacement trop loin dans le tour, elle a continué seule`() {
        assertNull(regle("le truc tu sais je l'ai rangé dans le garage hier soir avec les outils"))
    }

    @Test
    fun `phrase arrêtée sur un mot-outil`() {
        val b = detecteur.analyser(Normalisation.tokens("je vais chez"))!!
        assertEquals(RegleBlocage.MOT_OUTIL_SILENCE, b.regle)
        assertEquals(2_000, b.silenceRequisMs)
        assertEquals(RegleBlocage.MOT_OUTIL_SILENCE, regle("j'ai besoin de"))
        assertEquals(RegleBlocage.MOT_OUTIL_SILENCE, regle("on va à"))
    }

    @Test
    fun `« a » du verbe avoir n'est pas « à »`() {
        assertNull(regle("qu'est-ce qu'il a"))
    }

    @Test
    fun `mot-outil suivi d'hésitations, silence plus court`() {
        val b = detecteur.analyser(Normalisation.tokens("je vais chez euh"))!!
        assertEquals(RegleBlocage.MOT_OUTIL_HESITATION, b.regle)
        assertEquals(1_200, b.silenceRequisMs)
    }

    @Test
    fun `hésitations répétées en fin de phrase`() {
        assertEquals(RegleBlocage.HESITATIONS, regle("je voudrais euh euh"))
        assertEquals(RegleBlocage.HESITATIONS, regle("il faut euh appeler appeler"))
        assertNull(regle("je voudrais euh du pain"), "hésitation au milieu d'une phrase complète")
    }

    @Test
    fun `phrases complètes, mots isolés`() {
        assertNull(regle("je vais chez Marie"))
        assertNull(regle("bonjour"))
        assertNull(regle("le"), "Vosk entend parfois « le » dans un bruit")
        assertNull(regle("euh euh"))
    }

    @Test
    fun `confiance trop faible sur le dernier mot`() {
        val d = DetecteurBlocage(ReglagesBlocage(confianceMinDernierMot = 0.5f))
        assertNull(d.analyser(Normalisation.tokens("je vais chez"), 0.3f))
        assertEquals(RegleBlocage.MOT_OUTIL_SILENCE, d.analyser(Normalisation.tokens("je vais chez"), 0.8f)?.regle)
    }
}
