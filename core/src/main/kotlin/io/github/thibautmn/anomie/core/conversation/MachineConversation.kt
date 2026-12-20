package io.github.thibautmn.anomie.core.conversation

import io.github.thibautmn.anomie.core.blocage.DetecteurBlocage
import io.github.thibautmn.anomie.core.blocage.ModeTri
import io.github.thibautmn.anomie.core.blocage.RegleBlocage
import io.github.thibautmn.anomie.core.evenements.Evenement
import io.github.thibautmn.anomie.core.indices.Decision
import io.github.thibautmn.anomie.core.indices.Etape
import io.github.thibautmn.anomie.core.indices.PlanificateurIndices
import io.github.thibautmn.anomie.core.indices.TypeEtape
import io.github.thibautmn.anomie.core.prediction.Candidat
import io.github.thibautmn.anomie.core.prediction.LecteurCandidatsFlux
import io.github.thibautmn.anomie.core.prompt.ConstructeurPrompt
import io.github.thibautmn.anomie.core.prompt.ContexteExterne
import io.github.thibautmn.anomie.core.prompt.DemandePrediction
import io.github.thibautmn.anomie.core.prompt.EchangeContexte
import io.github.thibautmn.anomie.core.prompt.SourceContexte
import io.github.thibautmn.anomie.core.reponse.ContexteReponse
import io.github.thibautmn.anomie.core.reponse.NatureReponse
import io.github.thibautmn.anomie.core.reponse.ReconnaisseurReponse
import io.github.thibautmn.anomie.core.synthese.Enonce
import io.github.thibautmn.anomie.core.synthese.ReecritureDebut
import io.github.thibautmn.anomie.core.texte.MotsOutils
import io.github.thibautmn.anomie.core.texte.Normalisation
import io.github.thibautmn.anomie.core.voix.ChronologieVoix
import io.github.thibautmn.anomie.core.voix.MorceauEntendu
import io.github.thibautmn.anomie.core.voix.ScoreAdresse
import io.github.thibautmn.anomie.core.voix.Tour
import io.github.thibautmn.anomie.core.voix.Voix
import java.util.EnumMap

/**
 * Déroulement de la conversation : une machine à états qui reçoit des entrées horodatées
 * et rend des effets. Elle n'a ni horloge, ni coroutine, ni entrée/sortie : le rejeu d'un
 * journal et les tests en temps simulé donnent exactement le même résultat que l'application.
 *
 * ```
 * ÉCOUTE ── blocage (sa voix, ou mode prudent) + silence + contexte suffisant ──▶ PRÉDICTION
 *   (contexte insuffisant : blocage noté au journal, rien n'est dit)
 * PRÉDICTION ── 1er début reçu ──▶ INDICE (début du 1er candidat)
 * PRÉDICTION ── 6 s, erreur, ou elle reprend la parole ──▶ ÉCOUTE (rien n'est dit)
 * INDICE : synthèse ── fin + marge ──▶ fenêtre d'écoute
 *   mot proposé, autre mot au même début, « oui » après le mot ──▶ validé ──▶ ÉCOUTE
 *   « oui » après un début ou un sens ──▶ mot entier tout de suite (dit et affiché) ;
 *     silence ensuite ──▶ validé
 *   « non », négation, ou sa phrase redite ──▶ candidat suivant (regroupés par début), ou ÉCOUTE
 *   silence ──▶ étape suivante (DÉBUT → SENS → MOT), puis candidat suivant
 *   autre chose ──▶ ÉCOUTE (échec)
 * Stop, depuis n'importe quel état ──▶ ÉCOUTE (l'écoute continue)
 * ```
 */
class MachineConversation(
    private val reglages: Reglages,
    private val constructeur: ConstructeurPrompt,
    private val sourceContexte: SourceContexte = SourceContexte { ContexteExterne() },
) {
    enum class Phase { ECOUTE, PREDICTION, INDICE }

    private enum class Minuterie { BLOCAGE, DELAI_LLM, ETAPE, EFFACER_ECRAN }

    private enum class SousPhase { AUCUNE, PRONONCE, ATTENTE, ATTENTE_CANDIDAT }

    private data class BlocageEnAttente(
        val regle: RegleBlocage,
        val mode: ModeTri,
        val phrase: String,
        val debutTourMs: Long,
        val finTourMs: Long,
        val silenceRequisMs: Long,
    ) {
        val echeanceMs: Long get() = finTourMs + silenceRequisMs
    }

    private inner class Recherche(val blocage: BlocageEnAttente, val tBlocageMs: Long) {
        var requete = 0
        var essai = 0
        var tRequeteMs = 0L
        var lecteur = LecteurCandidatsFlux(reglages.prediction)
        var fluxTermine = false
        var plan = nouveauPlan()
        var etape: Etape? = null
        var enonce: Long? = null
        var premierEnonce: Long? = null
        var sousPhase = SousPhase.AUCUNE

        /** Un début est arrivé pendant que quelqu'un parlait : on attend la fin du morceau. */
        var premierIndiceRetenu = false

        /** « Oui » avant le mot entier de ce candidat (index) : le silence après le mot le validera. */
        var ouiAvantMot: Pair<Int, TypeValidation>? = null

        fun nouveauPlan() = PlanificateurIndices(reglages.prediction.candidatsMax, reglages.indices.candidatsSansReactionMax)
    }

    private class SyntheseFaite(val id: Long, val debutMs: Long, val texte: String) {
        var finMs: Long? = null
    }

    private val chronologie = ChronologieVoix(reglages.chronologie, reglages.voix)
    private val detecteur = DetecteurBlocage(reglages.blocage)
    private val reconnaisseur = ReconnaisseurReponse(reglages.reponse)

    private val minuteries = EnumMap<Minuterie, Long>(Minuterie::class.java)
    private var reveilProgramme: Long? = null
    private val effets = mutableListOf<Effet>()

    private var paroleEnCours = false
    private var dernierPrechauffage = Long.MIN_VALUE / 2
    private var prochainEnonce = 1L
    private var prochaineRequete = 1
    private val syntheses = ArrayDeque<SyntheseFaite>()
    private var syntheseEnCours: Long? = null
    private var ecran: Ecran = Ecran.Vide

    private var blocageEnAttente: BlocageEnAttente? = null
    private var recherche: Recherche? = null

    val phase: Phase
        get() = when {
            recherche == null -> Phase.ECOUTE
            recherche?.etape == null -> Phase.PREDICTION
            else -> Phase.INDICE
        }

    fun traiter(entree: Entree): List<Effet> {
        effets.clear()
        val t = entree.tMs
        when (entree) {
            is Entree.ParoleCommencee -> paroleCommencee(t)
            is Entree.MorceauTermine -> morceauTermine(t, entree.morceau)
            is Entree.FragmentLlm -> fragmentLlm(t, entree)
            is Entree.FinLlm -> finLlm(t, entree)
            is Entree.ErreurLlm -> erreurLlm(t, entree)
            is Entree.SyntheseCommencee -> syntheseCommencee(t, entree.enonce)
            is Entree.SyntheseTerminee -> syntheseTerminee(t, entree.enonce, null)
            is Entree.SyntheseEchouee -> syntheseTerminee(t, entree.enonce, entree.raison)
            is Entree.BoutonAppuye -> bouton(t, entree.bouton)
            is Entree.Reveil -> reveil(t)
        }
        val prochain = minuteries.values.minOrNull()
        if (prochain != null && prochain != reveilProgramme) effets += Effet.ProgrammerReveil(prochain)
        reveilProgramme = prochain
        return effets.toList()
    }

    // ---------------------------------------------------------------- entrées

    private fun paroleCommencee(t: Long) {
        paroleEnCours = true
        val r = recherche
        if (r == null && t - dernierPrechauffage >= reglages.prediction.prechauffageIntervalleMs) {
            dernierPrechauffage = t
            effets += Effet.PrechaufferLlm
        }
        // Elle parle pendant la fenêtre d'écoute : on attend la fin du morceau pour décider.
        if (r != null && r.sousPhase == SousPhase.ATTENTE) minuteries.remove(Minuterie.ETAPE)
    }

    private fun morceauTermine(t: Long, m: MorceauEntendu) {
        paroleEnCours = false
        val r = recherche
        if (m.texte.isBlank()) {
            sansEffet(t, r)
            return
        }
        if (estEcho(m)) {
            journaliser(Evenement.EntenduIgnore(t, "echo", m.texte))
            sansEffet(t, r)
            return
        }
        chronologie.ajouter(m)
        when {
            r == null -> ecoute(t, m)
            r.etape == null -> pendantPrediction(t, m, r)
            else -> pendantIndice(t, m, r)
        }
    }

    /** Un morceau sans texte (bruit) ou ignoré : ce qui attendait la fin de la parole reprend. */
    private fun sansEffet(t: Long, r: Recherche?) {
        when {
            r == null -> verifierBlocage(t)
            r.etape == null -> if (r.premierIndiceRetenu) {
                r.premierIndiceRetenu = false
                poursuivre(t, r)
            }
            else -> reprendreAttente(t, r)
        }
    }

    private fun fragmentLlm(t: Long, f: Entree.FragmentLlm) {
        val r = recherche?.takeIf { it.requete == f.requete && !it.fluxTermine } ?: return
        for (signal in r.lecteur.ajouter(f.texte)) {
            when (signal) {
                is LecteurCandidatsFlux.Signal.DebutRecu -> {
                    r.plan.debutRecu(signal.index, signal.debut)
                    if (signal.index == 0) {
                        journaliser(Evenement.LlmDebutRecu(t, r.requete, 0, signal.debut, t - r.tBlocageMs))
                    }
                }
                is LecteurCandidatsFlux.Signal.CandidatRecu -> r.plan.candidatRecu(signal.index, signal.candidat)
                is LecteurCandidatsFlux.Signal.CandidatInvalide -> r.plan.candidatInvalide(signal.index)
                is LecteurCandidatsFlux.Signal.FluxInvalide -> {
                    journaliser(finLlmEvenement(t, r, valide = false, raison = signal.raison, usage = null))
                    echecFlux(t, r, "json_invalide")
                    return
                }
            }
        }
        poursuivre(t, r)
    }

    private fun finLlm(t: Long, f: Entree.FinLlm) {
        val r = recherche?.takeIf { it.requete == f.requete && !it.fluxTermine } ?: return
        val resultat = r.lecteur.terminer()
        val raison = (resultat as? LecteurCandidatsFlux.Resultat.Invalide)?.raison
        journaliser(finLlmEvenement(t, r, valide = raison == null, raison = raison, usage = f.usage, candidats = resultat.candidatsValides))
        if (raison != null && r.etape == null) {
            echecFlux(t, r, "json_invalide")
            return
        }
        r.fluxTermine = true
        r.plan.terminerFlux()
        poursuivre(t, r)
    }

    private fun erreurLlm(t: Long, e: Entree.ErreurLlm) {
        val r = recherche?.takeIf { it.requete == e.requete && !it.fluxTermine } ?: return
        journaliser(Evenement.LlmErreur(t, r.requete, e.raison))
        echecFlux(t, r, "erreur_llm")
    }

    private fun syntheseCommencee(t: Long, id: Long) {
        val r = recherche
        val latence = if (r != null && id == r.premierEnonce) t - r.tBlocageMs else null
        journaliser(Evenement.SyntheseDebut(t, id, latence))
    }

    private fun syntheseTerminee(t: Long, id: Long, erreur: String?) {
        journaliser(if (erreur == null) Evenement.SyntheseFin(t, id) else Evenement.SyntheseErreur(t, id, erreur))
        syntheses.firstOrNull { it.id == id }?.finMs = t
        // Une synthèse interrompue peut finir après le début de la suivante : on ne rouvre pas le micro.
        if (syntheseEnCours != id) return
        syntheseEnCours = null
        effets += Effet.IgnorerMicro(t + reglages.indices.margeMicroApresSyntheseMs)
        val r = recherche ?: return
        if (r.enonce == id && r.sousPhase == SousPhase.PRONONCE) ouvrirFenetre(t, r)
    }

    private fun bouton(t: Long, b: TypeBouton) {
        journaliser(Evenement.Bouton(t, b))
        val r = recherche
        when (b) {
            TypeBouton.STOP -> {
                if (r != null) {
                    journaliser(Evenement.Resultat(t, IssueRecherche.STOP))
                    terminerRecherche(t, r)
                }
                afficher(Ecran.Vide)
                minuteries.remove(Minuterie.EFFACER_ECRAN)
            }
            TypeBouton.OUI -> if (r?.etape != null) {
                interrompreSynthese(t, r)
                oui(t, r, TypeValidation.OUI_BOUTON)
            }
            TypeBouton.NON -> if (r?.etape != null) {
                interrompreSynthese(t, r)
                avancer(t, r, r.plan.apresNon())
            }
        }
    }

    private fun reveil(t: Long) {
        while (true) {
            val prochaine = minuteries.entries.minByOrNull { it.value } ?: return
            val minuterie: Minuterie = prochaine.key
            if (prochaine.value > t) return
            minuteries.remove(minuterie)
            when (minuterie) {
                Minuterie.BLOCAGE -> verifierBlocage(t)
                Minuterie.DELAI_LLM -> recherche?.takeIf { it.etape == null }?.let { abandonner(t, it, "delai") }
                Minuterie.ETAPE -> recherche?.let { finEtape(t, it) }
                Minuterie.EFFACER_ECRAN -> afficher(Ecran.Vide)
            }
        }
    }

    // ---------------------------------------------------------------- écoute et blocage

    private fun ecoute(t: Long, m: MorceauEntendu) {
        val tour = chronologie.dernierTour() ?: return
        val mode = modeDuTour(tour)
        if (mode != null) {
            val possible = detecteur.analyser(tour.tokens, tour.mots.lastOrNull()?.confiance)
            val enAttente = blocageEnAttente
            val b = when {
                possible != null ->
                    BlocageEnAttente(possible.regle, mode, tour.texte, tour.debutMs, tour.finMs, silencePour(possible.silenceRequisMs, mode))
                // « je vais chez… (long silence)… euh » : elle est toujours bloquée. On garde la phrase
                // et on repart de ce « euh », avec le silence court des hésitations.
                enAttente != null && seulementHesitations(m) ->
                    enAttente.copy(finTourMs = m.finMs, silenceRequisMs = silencePour(reglages.blocage.silenceRemplacementMs, enAttente.mode))
                else -> null
            }
            if (b == null) {
                annulerBlocage()
                return
            }
            blocageEnAttente = b
            minuteries[Minuterie.BLOCAGE] = b.echeanceMs
            if (t >= b.echeanceMs) verifierBlocage(t)
            return
        }
        // Une autre voix : proche, elle annule (on ne parle pas par-dessus une conversation) ;
        // lointaine (télé), elle n'interrompt pas son silence.
        if (blocageEnAttente == null) return
        if (voixProche(m)) annulerBlocage() else verifierBlocage(t)
    }

    private fun silencePour(silenceMs: Long, mode: ModeTri): Long =
        if (mode == ModeTri.PRUDENT) (silenceMs * reglages.prudent.facteurSilence).toLong() else silenceMs

    private fun seulementHesitations(m: MorceauEntendu): Boolean =
        m.tokens.isNotEmpty() && m.tokens.all { MotsOutils.estHesitation(Normalisation.cle(it)) }

    /** Mode de tri si ce tour peut déclencher un indice, null sinon. */
    private fun modeDuTour(tour: Tour): ModeTri? = when (tour.voix) {
        Voix.ELLE -> ModeTri.EMPREINTE
        Voix.AUTRE -> null
        Voix.INDECIS, Voix.INCONNUE -> if (prudentAutorise(tour)) ModeTri.PRUDENT else null
    }

    /** Sans empreinte : voix proche du téléphone, dans une conversation où les voix alternent. */
    private fun prudentAutorise(tour: Tour): Boolean {
        val p = reglages.prudent
        if (!p.autorise) return false
        val volume = tour.volumeDb ?: return false
        if (volume < p.volumeMinDb) return false
        if (!p.exigeAlternance) return true
        val tours = chronologie.tours()
        val precedent = tours.getOrNull(tours.indexOfFirst { it.debutMs == tour.debutMs } - 1) ?: return false
        return tour.changementAuDebut == true && tour.debutMs - precedent.finMs <= reglages.adresse.alternanceMs
    }

    private fun voixProche(m: MorceauEntendu): Boolean {
        val reference = chronologie.volumeReferenceElle(m.micro) ?: reglages.adresse.volumeElleParDefautDb
        val relatif = ScoreAdresse.volumeRelatif(m.volumeDb, reference, reglages.adresse)
        if (relatif != null) return relatif >= reglages.adresse.volumeRelatifVoixProche
        // Volume de sa voix inconnu : seuil absolu. Volume du morceau inconnu : on la suppose proche (prudence).
        return m.volumeDb == null || m.volumeDb >= reglages.prudent.volumeMinDb
    }

    private fun annulerBlocage() {
        blocageEnAttente = null
        minuteries.remove(Minuterie.BLOCAGE)
    }

    private fun verifierBlocage(t: Long) {
        val b = blocageEnAttente ?: return
        if (paroleEnCours) return // quelqu'un parle : on décidera à la fin du morceau
        if (t < b.echeanceMs) {
            minuteries[Minuterie.BLOCAGE] = b.echeanceMs
            return
        }
        annulerBlocage()
        if (t - b.echeanceMs > reglages.blocage.retardMaxMs) {
            journaliser(Evenement.EntenduIgnore(t, "blocage_trop_tardif", b.phrase))
            return
        }
        declencher(t, b)
    }

    private fun declencher(t: Long, b: BlocageEnAttente) {
        val motsContexte = motsDeContexte(t, b)
        journaliser(Evenement.Blocage(t, b.regle, b.mode, b.phrase, t - b.finTourMs, motsContexte))
        if (motsContexte < reglages.prediction.contexteMotsMin) {
            journaliser(Evenement.Resultat(t, IssueRecherche.ABANDON, raison = "contexte_insuffisant"))
            return
        }
        minuteries.remove(Minuterie.EFFACER_ECRAN)
        afficher(Ecran.Vide)
        val r = Recherche(b, t)
        recherche = r
        lancerRequete(t, r)
        minuteries[Minuterie.DELAI_LLM] = t + reglages.prediction.delaiAbandonMs
    }

    private fun lancerRequete(t: Long, r: Recherche) {
        val demande = DemandePrediction(r.blocage.phrase, echanges(t, r.blocage), sourceContexte.contexte(t), detecteur.remplacement(r.blocage.phrase))
        val prompt = constructeur.construire(demande)
        r.requete = prochaineRequete++
        r.essai++
        r.tRequeteMs = t
        r.lecteur = LecteurCandidatsFlux(reglages.prediction)
        r.fluxTermine = false
        r.plan = r.nouveauPlan()
        journaliser(Evenement.LlmRequete(t, r.requete, r.essai, prompt.tokensEstimes, prompt.echangesRetenus))
        effets += Effet.AppelerLlm(r.requete, prompt.messages, r.essai)
    }

    /**
     * Mots pleins différents dans sa phrase et dans les échanges que le prompt peut retenir :
     * le contexte venu d'elle et de ses interlocuteurs (ni la mémoire, ni les proches).
     */
    private fun motsDeContexte(t: Long, b: BlocageEnAttente): Int {
        val textes = listOf(b.phrase) + constructeur.echangesAdmis(echanges(t, b)).map { it.texte }
        return textes.asSequence()
            .flatMap { Normalisation.tokens(it) }
            .map { Normalisation.cle(it) }
            .filter { it.length >= 2 && it !in MotsOutils.grammaticaux && it !in reglages.blocage.motsRemplacement }
            .toSet().size
    }

    /** Les tours qui précèdent la phrase bloquée, avec leur score « adressée à elle ». */
    private fun echanges(t: Long, b: BlocageEnAttente): List<EchangeContexte> {
        val tours = chronologie.tours()
        return tours.filter { it.debutMs < b.debutTourMs }.map { tour ->
            val poids = ScoreAdresse.calculer(tour, tours, chronologie.volumeReferenceElle(tour.micro), reglages.adresse)
            EchangeContexte(tour.voix, tour.texte, poids, t - tour.finMs)
        }
    }

    // ---------------------------------------------------------------- prédiction

    private fun pendantPrediction(t: Long, m: MorceauEntendu, r: Recherche) {
        val tour = chronologie.dernierTour()
        val sienne = tour != null && modeDuTour(tour) != null
        if (sienne || voixProche(m)) {
            // Elle a repris (elle a peut-être trouvé seule), ou un proche parle : on se tait.
            abandonner(t, r, if (sienne) "reprise" else "autre_voix")
            ecoute(t, m)
            return
        }
        if (r.premierIndiceRetenu) {
            r.premierIndiceRetenu = false
            poursuivre(t, r)
        }
    }

    /** Après un signal du flux : premier indice, ou reprise d'une attente de candidat. */
    private fun poursuivre(t: Long, r: Recherche) {
        when {
            r.etape == null -> {
                if (paroleEnCours) {
                    r.premierIndiceRetenu = true
                    return
                }
                when (val d = r.plan.demarrer()) {
                    is Decision.Prononcer -> donner(t, r, d.etape)
                    Decision.Attendre -> Unit
                    Decision.Fin -> abandonner(t, r, "aucun_candidat")
                }
            }
            r.sousPhase == SousPhase.ATTENTE_CANDIDAT -> avancer(t, r, r.plan.reprendre())
        }
    }

    /** JSON invalide ou erreur réseau : un réessai si rien n'a encore été dit et s'il reste le temps. */
    private fun echecFlux(t: Long, r: Recherche, raison: String) {
        effets += Effet.AnnulerLlm(r.requete)
        r.fluxTermine = true
        if (r.etape != null) {
            // Les indices ont commencé : on continue avec les candidats valides déjà reçus.
            r.plan.terminerFlux()
            if (r.sousPhase == SousPhase.ATTENTE_CANDIDAT) avancer(t, r, r.plan.reprendre())
            return
        }
        val reste = r.tBlocageMs + reglages.prediction.delaiAbandonMs - t
        if (r.essai <= reglages.prediction.reessais && reste >= reglages.prediction.margeReessaiMs) {
            lancerRequete(t, r)
        } else {
            abandonner(t, r, raison)
        }
    }

    private fun abandonner(t: Long, r: Recherche, raison: String) {
        journaliser(Evenement.LlmAbandon(t, r.requete, raison))
        journaliser(Evenement.Resultat(t, IssueRecherche.ABANDON, raison = raison))
        terminerRecherche(t, r)
    }

    // ---------------------------------------------------------------- indices

    private fun donner(t: Long, r: Recherche, etape: Etape) {
        val texte = when (etape.type) {
            TypeEtape.DEBUT -> debutPrononce(etape.debut) + reglages.indices.suffixeDebut
            TypeEtape.SENS -> etape.candidat!!.indiceSens
            TypeEtape.MOT -> etape.candidat!!.mot + reglages.indices.suffixeMot
        }
        val id = prochainEnonce++
        // Le micro est coupé : un morceau en cours est abandonné par la chaîne audio, sans fin signalée.
        paroleEnCours = false
        r.etape = etape
        r.enonce = id
        r.sousPhase = SousPhase.PRONONCE
        if (r.premierEnonce == null) r.premierEnonce = id
        minuteries.remove(Minuterie.DELAI_LLM)
        minuteries[Minuterie.ETAPE] = t + reglages.indices.dureeMaxSyntheseMs
        syntheses.filter { it.finMs == null }.forEach { it.finMs = t }
        syntheses.addLast(SyntheseFaite(id, t, texte))
        while (syntheses.size > 5) syntheses.removeFirst()
        syntheseEnCours = id
        journaliser(Evenement.Indice(t, id, etape.index, etape.type, texte, etape.candidat?.mot))
        effets += Effet.IgnorerMicro(Long.MAX_VALUE)
        if (etape.type == TypeEtape.MOT) afficher(Ecran.Mot(etape.candidat!!.mot))
        effets += Effet.Prononcer(Enonce(id, texte))
    }

    private fun ouvrirFenetre(t: Long, r: Recherche) {
        r.sousPhase = SousPhase.ATTENTE
        val attente = when (r.etape!!.type) {
            TypeEtape.DEBUT -> reglages.indices.attenteApresDebutMs
            TypeEtape.SENS -> reglages.indices.attenteApresSensMs
            TypeEtape.MOT -> reglages.indices.attenteApresMotMs
        }
        minuteries[Minuterie.ETAPE] = t + attente
    }

    private fun finEtape(t: Long, r: Recherche) {
        when (r.sousPhase) {
            SousPhase.PRONONCE -> {
                // Garde-fou : la synthèse n'a jamais signalé sa fin.
                journaliser(Evenement.SyntheseErreur(t, r.enonce ?: -1, "fin_non_signalee"))
                syntheses.firstOrNull { it.id == r.enonce }?.let { if (it.finMs == null) it.finMs = t }
                syntheseEnCours = null
                effets += Effet.IgnorerMicro(t + reglages.indices.margeMicroApresSyntheseMs)
                ouvrirFenetre(t, r)
            }
            SousPhase.ATTENTE -> {
                if (paroleEnCours) return
                journaliser(Evenement.Reponse(t, NatureReponse.SILENCE, ""))
                val e = r.etape
                val oui = r.ouiAvantMot
                val candidat = candidatCourant(r)
                // Elle a dit oui au début ou au sens, puis rien contre le mot entier : validé.
                if (e?.type == TypeEtape.MOT && oui != null && oui.first == e.index && candidat != null) {
                    valider(t, r, candidat.mot, oui.second)
                    return
                }
                avancer(t, r, r.plan.apresSilence())
            }
            SousPhase.ATTENTE_CANDIDAT -> {
                // Le flux s'est arrêté sans finir : on continue avec ce qui est arrivé.
                if (!r.fluxTermine) {
                    effets += Effet.AnnulerLlm(r.requete)
                    journaliser(Evenement.LlmAbandon(t, r.requete, "flux_bloque"))
                    r.fluxTermine = true
                }
                r.plan.terminerFlux()
                avancer(t, r, r.plan.reprendre())
            }
            SousPhase.AUCUNE -> Unit
        }
    }

    private fun avancer(t: Long, r: Recherche, d: Decision) {
        when (d) {
            is Decision.Prononcer -> donner(t, r, d.etape)
            Decision.Attendre -> {
                r.sousPhase = SousPhase.ATTENTE_CANDIDAT
                minuteries[Minuterie.ETAPE] = t + reglages.prediction.delaiAbandonMs
            }
            Decision.Fin -> echec(t, r, "candidats_epuises")
        }
    }

    private fun pendantIndice(t: Long, m: MorceauEntendu, r: Recherche) {
        if (r.sousPhase == SousPhase.PRONONCE) {
            journaliser(Evenement.EntenduIgnore(t, "pendant_synthese", m.texte))
            return
        }
        // Une fois son empreinte créée, ce qui n'est pas sa voix est ignoré (proches, télé).
        if (m.voix == Voix.AUTRE) {
            journaliser(Evenement.EntenduIgnore(t, "autre_voix", m.texte))
            reprendreAttente(t, r)
            return
        }
        val reponse = reconnaisseur.reconnaitre(
            m.texte,
            ContexteReponse(candidatCourant(r), r.plan.candidatsRecus(), r.plan.debutsDonnes(), r.blocage.phrase),
        )
        journaliser(Evenement.Reponse(t, reponse.nature, m.texte, reponse.mot))
        when (reponse.nature) {
            NatureReponse.OUI -> oui(t, r, TypeValidation.OUI_DIT)
            NatureReponse.MOT_PROPOSE -> valider(t, r, reponse.mot!!, TypeValidation.COMPLETEE)
            NatureReponse.MOT_REPETE -> valider(t, r, reponse.mot!!, TypeValidation.REPETEE)
            NatureReponse.AUTRE_MOT_MEME_DEBUT -> valider(t, r, reponse.mot!!, TypeValidation.AUTRE_MOT)
            NatureReponse.NON, NatureReponse.REJET, NatureReponse.PHRASE_REPETEE -> avancer(t, r, r.plan.apresNon())
            NatureReponse.AUTRE, NatureReponse.SILENCE -> {
                echec(t, r, "autre_sujet")
                ecoute(t, m) // elle a peut-être commencé une autre phrase, avec un autre blocage
            }
        }
    }

    private fun candidatCourant(r: Recherche): Candidat? {
        val e = r.etape ?: return null
        return e.candidat ?: r.plan.candidatsRecus().getOrNull(e.index)
    }

    /**
     * « Oui » après le mot entier : validé. Après un début ou un sens : le mot entier tout de
     * suite, dit et affiché ; le silence qui suit le validera, « non » passera au suivant.
     */
    private fun oui(t: Long, r: Recherche, validation: TypeValidation) {
        val e = r.etape ?: return
        val candidat = candidatCourant(r)
        if (e.type == TypeEtape.MOT && candidat != null) {
            valider(t, r, candidat.mot, validation)
            return
        }
        r.ouiAvantMot = e.index to validation
        avancer(t, r, r.plan.apresOui())
    }

    /** Après un morceau sans effet (bruit, écho, autre voix) : la fenêtre d'écoute reprend. */
    private fun reprendreAttente(t: Long, r: Recherche) {
        if (r.sousPhase == SousPhase.ATTENTE && Minuterie.ETAPE !in minuteries) {
            minuteries[Minuterie.ETAPE] = t + reglages.indices.repriseApresVoixIgnoreeMs
        }
    }

    private fun valider(t: Long, r: Recherche, mot: String, validation: TypeValidation) {
        journaliser(Evenement.Resultat(t, IssueRecherche.VALIDE, validation, mot))
        terminerRecherche(t, r)
        afficher(Ecran.Mot(mot))
        minuteries[Minuterie.EFFACER_ECRAN] = t + reglages.indices.affichageApresValidationMs
    }

    private fun echec(t: Long, r: Recherche, raison: String) {
        journaliser(Evenement.Resultat(t, IssueRecherche.ECHEC, raison = raison))
        terminerRecherche(t, r)
        afficher(Ecran.Vide)
    }

    /**
     * Arrête la synthèse en cours et rouvre le micro sans attendre son signal de fin :
     * si le moteur ne le donne jamais, le micro ne doit pas rester coupé.
     */
    private fun interrompreSynthese(t: Long, r: Recherche) {
        if (r.sousPhase != SousPhase.PRONONCE) return
        effets += Effet.ArreterSynthese
        syntheses.firstOrNull { it.id == r.enonce }?.let { if (it.finMs == null) it.finMs = t }
        syntheseEnCours = null
        effets += Effet.IgnorerMicro(t + reglages.indices.margeMicroApresSyntheseMs)
        r.sousPhase = SousPhase.AUCUNE
    }

    private fun terminerRecherche(t: Long, r: Recherche) {
        interrompreSynthese(t, r)
        if (!r.fluxTermine) effets += Effet.AnnulerLlm(r.requete)
        recherche = null
        minuteries.remove(Minuterie.DELAI_LLM)
        minuteries.remove(Minuterie.ETAPE)
    }

    // ---------------------------------------------------------------- utilitaires

    private fun debutPrononce(debut: String): String {
        val d = PlanificateurIndices.normaliserDebut(debut)
        return if (reglages.indices.reecrireDebuts) ReecritureDebut.pourSynthese(d, reglages.indices.reecrituresDebuts) else d
    }

    /** L'application ne doit jamais s'entendre elle-même. */
    private fun estEcho(m: MorceauEntendu): Boolean {
        val tokens = Normalisation.tokens(m.texte).map { Normalisation.cle(it) }
        return syntheses.any { s ->
            val fin = s.finMs ?: Long.MAX_VALUE
            val pendant = m.debutMs < fin + reglages.indices.margeMicroApresSyntheseMs && m.finMs > s.debutMs
            val repete = m.debutMs < fin + reglages.indices.margeEchoMs &&
                tokens == Normalisation.tokens(s.texte).map { Normalisation.cle(it) }
            pendant || repete
        }
    }

    private fun finLlmEvenement(
        t: Long,
        r: Recherche,
        valide: Boolean,
        raison: String?,
        usage: UsageLlm?,
        candidats: List<Candidat> = emptyList(),
    ) = Evenement.LlmFin(
        t = t,
        requete = r.requete,
        valide = valide,
        raison = raison,
        candidats = candidats.map { it.mot },
        tokensEntree = usage?.tokensEntree,
        tokensSortie = usage?.tokensSortie,
        cout = usage?.cout,
        dureeMs = t - r.tRequeteMs,
        brut = r.lecteur.texteBrut,
    )

    private fun afficher(nouvel: Ecran) {
        if (nouvel == ecran) return
        ecran = nouvel
        effets += Effet.Afficher(nouvel)
    }

    private fun journaliser(e: Evenement) {
        effets += Effet.Journaliser(e)
    }
}
