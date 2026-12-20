package io.github.thibautmn.anomie.core.conversation

import io.github.thibautmn.anomie.core.Fixtures
import io.github.thibautmn.anomie.core.Fixtures.MARIE
import io.github.thibautmn.anomie.core.Fixtures.MARTINE
import io.github.thibautmn.anomie.core.Fixtures.PAUL
import io.github.thibautmn.anomie.core.Fixtures.PIERRE
import io.github.thibautmn.anomie.core.Fixtures.parole
import io.github.thibautmn.anomie.core.blocage.ModeTri
import io.github.thibautmn.anomie.core.blocage.RegleBlocage
import io.github.thibautmn.anomie.core.evenements.Evenement
import io.github.thibautmn.anomie.core.evenements.LlmScripte
import io.github.thibautmn.anomie.core.evenements.ReponseScriptee
import io.github.thibautmn.anomie.core.evenements.Rejeu
import io.github.thibautmn.anomie.core.indices.TypeEtape
import io.github.thibautmn.anomie.core.prediction.Candidat
import io.github.thibautmn.anomie.core.reponse.NatureReponse
import io.github.thibautmn.anomie.core.voix.Voix
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Scénarios en temps simulé. Repères communs :
 * - elle dit « je vais chez » de 0 à 1 500 ms (reconnu à 1 700 ms) ;
 * - silence de 2 s : blocage décidé à 3 500 ms, appel du LLM ;
 * - le LLM répond 600 ms plus tard, 8 caractères toutes les 20 ms : le `debut` du premier
 *   candidat est complet à 4 200 ms ;
 * - la synthèse de « ma… » dure de 4 350 à 4 750 ms ; le micro rouvre à 5 050 ms ;
 * - fenêtre d'écoute après le début : jusqu'à 7 750 ms.
 */
class MachineConversationTest {

    private val blocageChez = parole(0, 1_500, "je vais chez")
    private val reponseMarie = ReponseScriptee(Fixtures.json(MARIE, PIERRE, MARTINE))

    private fun rejouer(entrees: List<Entree>, vararg reponses: ReponseScriptee, reglages: Reglages = Fixtures.REGLAGES) =
        Rejeu(Fixtures.machine(reglages), LlmScripte(*reponses)).executer(entrees)

    private fun Rejeu.Resultat.indices() = evenements<Evenement.Indice>()

    @Test
    fun `nominal, blocage, début dès sa réception, elle termine sa phrase`() {
        val r = rejouer(blocageChez + parole(5_300, 5_800, "chez Marie"), reponseMarie)

        val blocage = r.evenements<Evenement.Blocage>().single()
        assertEquals(3_500, blocage.t)
        assertEquals(RegleBlocage.MOT_OUTIL_SILENCE, blocage.regle)
        assertEquals(ModeTri.EMPREINTE, blocage.mode)
        assertEquals(2_000, blocage.silenceMs)

        val premier = r.indices().first()
        assertEquals(4_200, premier.t)
        assertEquals("ma…", premier.texte)
        assertTrue(premier.t < r.evenements<Evenement.LlmFin>().single().t, "début prononcé avant la fin du JSON")
        assertEquals(850, r.evenements<Evenement.SyntheseDebut>().first().latenceBlocageMs)

        val resultat = r.evenements<Evenement.Resultat>().single()
        assertEquals(IssueRecherche.VALIDE, resultat.issue)
        assertEquals(TypeValidation.COMPLETEE, resultat.validation)
        assertEquals("Marie", resultat.mot)
        assertEquals(Effet.Afficher(Ecran.Mot("Marie")), r.effetsDe<Effet.Afficher>().first().second)
    }

    @Test
    fun `le micro est ignoré pendant la synthèse, puis rouvert avec une marge`() {
        val r = rejouer(blocageChez + parole(5_300, 5_800, "chez Marie"), reponseMarie)
        val micro = r.effetsDe<Effet.IgnorerMicro>()
        assertEquals(4_200L to Effet.IgnorerMicro(Long.MAX_VALUE), micro[0])
        assertEquals(4_750L to Effet.IgnorerMicro(5_050), micro[1])
    }

    @Test
    fun `la télé pendant son silence ne l'interrompt pas, un proche qui parle annule`() {
        val tele = parole(1_800, 2_600, "et maintenant la météo", Voix.AUTRE, volume = -40f)
        assertEquals(1, rejouer(blocageChez + tele, reponseMarie).evenements<Evenement.Blocage>().size)

        val proche = parole(1_800, 2_600, "chez qui", Voix.AUTRE, volume = -18f)
        assertTrue(rejouer(blocageChez + proche, reponseMarie).evenements<Evenement.Blocage>().isEmpty())
    }

    @Test
    fun `elle reprend la parole pendant la prédiction, on se tait`() {
        val lent = reponseMarie.copy(premierFragmentMs = 2_500)
        val r = rejouer(blocageChez + parole(4_000, 5_000, "ah oui chez Marie"), lent)
        assertEquals("reprise", r.evenements<Evenement.LlmAbandon>().single().raison)
        assertTrue(r.effetsDe<Effet.Prononcer>().isEmpty())
        assertTrue(r.effetsDe<Effet.AnnulerLlm>().isNotEmpty())
    }

    @Test
    fun `pas de réponse du LLM, silence complet et abandon à 6 s`() {
        val r = rejouer(blocageChez)
        val abandon = r.evenements<Evenement.LlmAbandon>().single()
        assertEquals(9_500, abandon.t)
        assertEquals("delai", abandon.raison)
        assertTrue(r.effetsDe<Effet.Prononcer>().isEmpty())
    }

    @Test
    fun `réponse tardive entre 3 et 6 s, encore donnée si elle n'a pas repris la parole`() {
        val r = rejouer(blocageChez, reponseMarie.copy(premierFragmentMs = 4_000))
        val latence = r.evenements<Evenement.SyntheseDebut>().first().latenceBlocageMs!!
        assertTrue(latence in 3_001..6_000, "latence $latence")
    }

    @Test
    fun `JSON invalide, un réessai, puis abandon s'il échoue encore`() {
        val invalide = ReponseScriptee("Désolé, je ne peux pas répondre.")
        val r = rejouer(blocageChez, invalide, reponseMarie)
        assertEquals(listOf(1, 2), r.evenements<Evenement.LlmRequete>().map { it.essai })
        assertEquals(listOf(1, 2), r.effetsDe<Effet.AppelerLlm>().map { it.second.essai }, "l'application choisit le modèle de repli au réessai")
        assertEquals("ma…", r.indices().first().texte)

        val r2 = rejouer(blocageChez, invalide, invalide)
        assertEquals(2, r2.evenements<Evenement.LlmRequete>().size)
        assertEquals("json_invalide", r2.evenements<Evenement.LlmAbandon>().single().raison)
        assertTrue(r2.effetsDe<Effet.Prononcer>().isEmpty())
    }

    @Test
    fun `erreur réseau après le premier début, on continue avec les candidats reçus`() {
        val coupe = ReponseScriptee(Fixtures.json(MARIE, PIERRE, MARTINE).take(150), erreur = "connexion perdue")
        val r = rejouer(blocageChez, coupe)
        assertEquals(1, r.evenements<Evenement.LlmRequete>().size, "pas de réessai : un indice a déjà été donné")
        assertEquals(listOf("ma…", MARIE.indiceSens, "Marie ?"), r.indices().map { it.texte })
        assertEquals(IssueRecherche.ECHEC, r.evenements<Evenement.Resultat>().single().issue)
    }

    @Test
    fun `silence, début, sens, mot, puis candidat de même début, puis arrêt`() {
        val r = rejouer(blocageChez, reponseMarie)
        assertEquals(
            listOf("ma…", MARIE.indiceSens, "Marie ?", MARTINE.indiceSens, "Martine ?"),
            r.indices().map { it.texte },
        )
        assertEquals(listOf(TypeEtape.DEBUT, TypeEtape.SENS, TypeEtape.MOT, TypeEtape.SENS, TypeEtape.MOT), r.indices().map { it.etape })
        val fin = r.evenements<Evenement.Resultat>().single()
        assertEquals(IssueRecherche.ECHEC, fin.issue)
        assertEquals("candidats_epuises", fin.raison)
        assertEquals(Effet.Afficher(Ecran.Vide), r.effetsDe<Effet.Afficher>().last().second)
    }

    @Test
    fun `non après le début, on passe au groupe suivant`() {
        val r = rejouer(blocageChez + parole(5_300, 5_600, "non"), reponseMarie)
        assertEquals(listOf("ma…", "pi…"), r.indices().take(2).map { it.texte })
        assertEquals(NatureReponse.NON, r.evenements<Evenement.Reponse>().first().nature)
    }

    @Test
    fun `oui après l'indice de sens, le mot entier tout de suite`() {
        // Sens prononcé à 7 750 ms ; sa synthèse finit à 10 070 ms.
        val r = rejouer(blocageChez + parole(10_600, 10_900, "oui"), reponseMarie)
        val mot = r.indices()[2]
        assertEquals(TypeEtape.MOT, mot.etape)
        assertEquals(11_100, mot.t)
    }

    @Test
    fun `oui après le mot entier, validé`() {
        // Mot entier « Marie ? » prononcé à 14 070 ms ; sa synthèse finit à 14 710 ms.
        val r = rejouer(blocageChez + parole(15_300, 15_700, "oui c'est ça"), reponseMarie)
        val resultat = r.evenements<Evenement.Resultat>().single()
        assertEquals(TypeValidation.OUI_DIT, resultat.validation)
        assertEquals("Marie", resultat.mot)
    }

    @Test
    fun `un autre mot qui commence par le début proposé est validé`() {
        val r = rejouer(blocageChez + parole(5_300, 5_800, "Martine"), ReponseScriptee(Fixtures.json(MARIE, PIERRE, PAUL)))
        val resultat = r.evenements<Evenement.Resultat>().single()
        assertEquals(TypeValidation.AUTRE_MOT, resultat.validation)
        assertEquals("martine", resultat.mot)
    }

    @Test
    fun `une autre voix pendant la fenêtre d'écoute est ignorée`() {
        val r = rejouer(blocageChez + parole(5_300, 5_700, "Marie", Voix.AUTRE), reponseMarie)
        assertEquals("autre_voix", r.evenements<Evenement.EntenduIgnore>().single().raison)
        assertEquals(TypeEtape.SENS, r.indices()[1].etape)
        assertEquals(7_400, r.indices()[1].t, "la fenêtre reprend 1,5 s après le morceau ignoré")
    }

    @Test
    fun `l'application ne s'entend pas elle-même`() {
        val echo = parole(4_300, 4_600, "ma")
        val r = rejouer(blocageChez + echo, reponseMarie)
        assertEquals("echo", r.evenements<Evenement.EntenduIgnore>().single().raison)
        assertTrue(r.evenements<Evenement.Reponse>().none { it.nature != NatureReponse.SILENCE })
    }

    @Test
    fun `premier début reçu pendant que la télé parle, prononcé à la fin du morceau`() {
        val tele = parole(4_000, 5_000, "la suite après la pub", Voix.AUTRE, volume = -40f)
        val r = rejouer(blocageChez + tele, reponseMarie)
        assertEquals(5_200, r.indices().first().t)
    }

    @Test
    fun `stop arrête les indices, pas l'écoute`() {
        val entrees = blocageChez +
            Entree.BoutonAppuye(4_300, TypeBouton.STOP) +
            parole(10_000, 11_500, "passe-moi le truc")
        val r = rejouer(entrees, reponseMarie)
        assertTrue(r.effetsDe<Effet.ArreterSynthese>().any { it.first == 4_300L })
        assertTrue(r.effetsDe<Effet.AnnulerLlm>().any { it.first == 4_300L })
        assertEquals(IssueRecherche.STOP, r.evenements<Evenement.Resultat>().first().issue)
        assertEquals(4_300L to Effet.IgnorerMicro(4_600), r.effetsDe<Effet.IgnorerMicro>()[1])
        val blocages = r.evenements<Evenement.Blocage>()
        assertEquals(2, blocages.size)
        assertEquals(RegleBlocage.MOT_REMPLACEMENT, blocages[1].regle)
        assertEquals(12_700, blocages[1].t, "silence de 1,2 s après un mot de remplacement")
    }

    @Test
    fun `boutons Oui et Non pendant les indices`() {
        val non = rejouer(blocageChez + Entree.BoutonAppuye(5_500, TypeBouton.NON), reponseMarie)
        assertEquals(listOf("ma…", "pi…"), non.indices().take(2).map { it.texte })
        // Mot entier « Marie ? » prononcé à 14 070 ms : Oui pendant sa synthèse.
        val oui = rejouer(blocageChez + Entree.BoutonAppuye(14_300, TypeBouton.OUI), reponseMarie)
        val resultat = oui.evenements<Evenement.Resultat>().single()
        assertEquals(TypeValidation.OUI_BOUTON, resultat.validation)
        assertTrue(oui.effetsDe<Effet.ArreterSynthese>().isNotEmpty())
    }

    @Test
    fun `mode prudent, sans empreinte il faut une conversation qui alterne et une voix proche`() {
        val seule = parole(0, 1_500, "je vais chez", Voix.INCONNUE)
        assertTrue(rejouer(seule, reponseMarie).evenements<Evenement.Blocage>().isEmpty())

        val proche = parole(0, 1_000, "tu vas où", Voix.INCONNUE)
        val elle = parole(1_500, 2_800, "je vais chez", Voix.INCONNUE, ressemblancePrecedent = 0.1f)
        val b = rejouer(proche + elle, reponseMarie).evenements<Evenement.Blocage>().single()
        assertEquals(ModeTri.PRUDENT, b.mode)
        assertEquals(5_800, b.t, "silence requis multiplié par 1,5")

        val lointaine = parole(1_500, 2_800, "je vais chez", Voix.INCONNUE, volume = -45f, ressemblancePrecedent = 0.1f)
        assertTrue(rejouer(proche + lointaine, reponseMarie).evenements<Evenement.Blocage>().isEmpty())
    }

    @Test
    fun `un euh isolé après un long silence garde le blocage et repart de ce euh`() {
        val r = rejouer(blocageChez + parole(3_100, 3_400, "euh"), reponseMarie)
        val b = r.evenements<Evenement.Blocage>().single()
        assertEquals(4_600, b.t, "1,2 s après le « euh »")
        assertEquals("je vais chez", b.phrase)
    }

    @Test
    fun `parole coupée par le début d'un indice, la fenêtre d'écoute suivante fonctionne`() {
        // Elle commence à parler à 5 300 ms ; Non appuyé à 5 500 ms : « pi… » est prononcé,
        // le morceau en cours est abandonné par la chaîne audio (aucune fin reçue).
        val entrees = blocageChez + Entree.ParoleCommencee(5_300) + Entree.BoutonAppuye(5_500, TypeBouton.NON)
        val r = rejouer(entrees, reponseMarie)
        assertEquals(listOf("ma…", "pi…", PIERRE.indiceSens), r.indices().take(3).map { it.texte })
    }

    @Test
    fun `une autre voix seule ne déclenche jamais d'indice`() {
        val r = rejouer(parole(0, 1_500, "je vais chez", Voix.AUTRE, volume = -18f), reponseMarie)
        assertTrue(r.evenements<Evenement.Blocage>().isEmpty())
    }

    @Test
    fun `le contexte envoyé au LLM pondère les voix et exclut le bruit de fond`() {
        val entrees = parole(0, 1_500, "tu es allée où ce matin", Voix.AUTRE, volume = -20f) +
            parole(2_000, 3_500, "je vais chez", Voix.ELLE)
        val machine = Fixtures.machine()
        val r = Rejeu(machine, LlmScripte(reponseMarie)).executer(entrees)
        val appel = r.effetsDe<Effet.AppelerLlm>().single().second
        val contexte = appel.messages[1].contenu
        assertTrue(contexte.contains("P=je vais chez"))
        assertTrue(contexte.contains("AUTRE[1.0] tu es allée où ce matin"), contexte)
    }

    @Test
    fun `préchauffage de la connexion quand quelqu'un commence à parler, au plus une fois par minute`() {
        val r = rejouer(parole(0, 500, "bonjour") + parole(10_000, 10_500, "ça va") + parole(70_000, 70_500, "oui"))
        assertEquals(listOf(0L, 70_000L), r.effetsDe<Effet.PrechaufferLlm>().map { it.first })
    }

    @Test
    fun `un début que la synthèse épellerait est réécrit, sauf si le réglage le coupe`() {
        val aide = Candidat("de l'aide", "èd", "Pour vous aider ?", listOf("aide"))
        val reponse = ReponseScriptee(Fixtures.json(aide, PIERRE, MARTINE))
        assertEquals("ède…", rejouer(blocageChez, reponse).indices().first().texte)

        val sans = Fixtures.REGLAGES.copy(indices = ReglagesIndices(reecrireDebuts = false))
        assertEquals("èd…", rejouer(blocageChez, reponse, reglages = sans).indices().first().texte)
    }

    // ------------------------------------------------ décisions du 2026-12-20 (essai au micro)

    @Test
    fun `oui après le début, le mot entier dit et affiché, puis validé par le silence`() {
        val r = rejouer(blocageChez + parole(5_300, 5_600, "oui"), reponseMarie)
        val mot = r.indices()[1]
        assertEquals(TypeEtape.MOT, mot.etape, "pas d'indice de sens après « oui »")
        assertEquals("Marie ?", mot.texte)
        assertTrue(r.effetsDe<Effet.Afficher>().any { it.second == Effet.Afficher(Ecran.Mot("Marie")) })
        val resultat = r.evenements<Evenement.Resultat>().single()
        assertEquals(IssueRecherche.VALIDE, resultat.issue)
        assertEquals(TypeValidation.OUI_DIT, resultat.validation)
        assertEquals("Marie", resultat.mot)
        assertEquals(2, r.indices().size, "rien après le mot validé")
    }

    @Test
    fun `bouton Oui sur le début, puis Non sur le mot, candidat suivant`() {
        // Oui pendant la fenêtre qui suit « ma… », puis Non pendant celle qui suit « Marie ? ».
        val r = rejouer(blocageChez + Entree.BoutonAppuye(5_500, TypeBouton.OUI) + Entree.BoutonAppuye(8_000, TypeBouton.NON), reponseMarie)
        // Martine partage le début « ma… », déjà donné : son indice de sens vient tout de suite.
        assertEquals(listOf(TypeEtape.DEBUT, TypeEtape.MOT, TypeEtape.SENS), r.indices().take(3).map { it.etape })
        assertEquals("Martine", r.indices()[2].mot)
        assertTrue(r.evenements<Evenement.Resultat>().none { it.issue == IssueRecherche.VALIDE })
    }

    @Test
    fun `sa phrase redite juste après la proposition vaut non`() {
        val r = rejouer(blocageChez + parole(5_300, 6_300, "je vais chez"), reponseMarie)
        assertEquals(NatureReponse.PHRASE_REPETEE, r.evenements<Evenement.Reponse>().first().nature)
        assertEquals(listOf("ma…", "pi…"), r.indices().take(2).map { it.texte })
    }

    @Test
    fun `sans contexte suffisant, le blocage est noté mais rien n'est proposé`() {
        val seule = rejouer(parole(0, 1_500, "j'ai allumé le truc"), reponseMarie, reglages = Reglages())
        val b = seule.evenements<Evenement.Blocage>().single()
        assertEquals(1, b.motsContexte)
        assertEquals("contexte_insuffisant", seule.evenements<Evenement.Resultat>().single().raison)
        assertTrue(seule.effetsDe<Effet.AppelerLlm>().isEmpty())
        assertTrue(seule.indices().isEmpty())

        // Le contexte vient aussi de ses interlocuteurs.
        val conversation = parole(0, 1_500, "tu as envoyé ton message à Pierre", Voix.AUTRE) + parole(2_000, 3_500, "j'ai allumé le truc")
        val avec = rejouer(conversation, reponseMarie, reglages = Reglages())
        assertEquals(4, avec.evenements<Evenement.Blocage>().single().motsContexte)
        assertEquals(1, avec.effetsDe<Effet.AppelerLlm>().size)
    }

    @Test
    fun `truc entendu, le LLM cherche le mot qu'il remplace`() {
        val r = rejouer(parole(0, 2_000, "passe-moi le truc pour couper les roses"), reponseMarie)
        val contexte = r.effetsDe<Effet.AppelerLlm>().single().second.messages[1].contenu
        assertTrue(contexte.contains("P=passe-moi le [truc] pour couper les roses"), contexte)
        val inachevee = rejouer(blocageChez, reponseMarie).effetsDe<Effet.AppelerLlm>().single().second.messages[1].contenu
        assertTrue(inachevee.contains("P=je vais chez"), inachevee)
    }
}
