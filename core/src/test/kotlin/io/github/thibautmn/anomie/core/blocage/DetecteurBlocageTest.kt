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

    @Test
    fun `un euh mal transcrit après un mot-outil compte comme hésitation, avec le silence du mot-outil`() {
        val b = detecteur.analyser(Normalisation.tokens("je vais chez eux"))!!
        assertEquals(RegleBlocage.MOT_OUTIL_HESITATION, b.regle)
        assertEquals(2_000, b.silenceRequisMs, "phrase peut-être correcte : silence long")
        assertEquals(RegleBlocage.MOT_OUTIL_HESITATION, regle("j'ai mal au oh"))
        // Un vrai « euh » garde le silence court.
        assertEquals(1_200, detecteur.analyser(Normalisation.tokens("je vais chez euh"))!!.silenceRequisMs)
        // « eux » ailleurs qu'après un mot-outil n'est pas une hésitation.
        assertNull(regle("je les ai vus eux"))
        assertNull(DetecteurBlocage(ReglagesBlocage(hesitationsApresMotOutil = emptySet())).analyser(Normalisation.tokens("je vais chez eux")))
    }

    @Test
    fun `phrase arrêtée sur un pronom sujet, après un mot de liaison`() {
        // Journal du 2026-12-20 : ces phrases arrêtées n'avaient rien déclenché.
        val b = detecteur.analyser(Normalisation.tokens("je voudrais que tu"))!!
        assertEquals(RegleBlocage.PRONOM_SILENCE, b.regle)
        assertEquals(2_000, b.silenceRequisMs)
        for (phrase in listOf("est-ce que tu", "il faut qu'il", "moi je", "et puis on", "quand elle", "pourquoi vous", "mais je euh")) {
            assertEquals(RegleBlocage.PRONOM_SILENCE, regle(phrase), phrase)
        }
    }

    @Test
    fun `pronom final dans une phrase complète`() {
        // Questions inversées : le pronom suit un verbe.
        for (phrase in listOf("comment allez-vous", "va-t-elle", "que fais-tu", "où vas-tu", "qu'en dit-il", "asseyez-vous")) {
            assertNull(regle(phrase), phrase)
        }
        // Pronoms toniques.
        for (phrase in listOf("c'est pour vous", "je vais chez elle", "avec nous", "Pierre et elle", "je suis fatiguée comme vous", "c'est elle")) {
            assertNull(regle(phrase), phrase)
        }
        assertNull(regle("tu"), "un mot seul")
        assertNull(DetecteurBlocage(ReglagesBlocage(pronomsSujetsFinaux = emptySet())).analyser(Normalisation.tokens("je voudrais que tu")))
    }

    @Test
    fun `le mot de remplacement et ce qui l'entoure`() {
        assertEquals(Remplacement("passe-moi le ", "truc", " pour couper les roses"), detecteur.remplacement("passe-moi le truc pour couper les roses"))
        assertEquals(Remplacement("la souris enfin j'ai allumé le ", "truc", ""), detecteur.remplacement("la souris enfin j'ai allumé le truc"))
        assertEquals("machin", detecteur.remplacement("le truc avec le machin")?.mot, "le dernier")
        assertNull(detecteur.remplacement("je voudrais quelque chose"))
        assertNull(detecteur.remplacement("le truc tu sais je l'ai rangé dans le garage hier soir avec les outils"), "trop loin")
    }

    @Test
    fun `truc entendu passe avant le mot-outil final`() {
        assertEquals(RegleBlocage.MOT_REMPLACEMENT, regle("j'ai mis le truc dans le euh"))
        assertEquals(RegleBlocage.MOT_REMPLACEMENT, regle("passe-moi le truc pour le"))
    }
}
