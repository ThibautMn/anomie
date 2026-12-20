package io.github.thibautmn.anomie.core.conversation

import io.github.thibautmn.anomie.core.evenements.Evenement
import io.github.thibautmn.anomie.core.prompt.MessagePrompt
import io.github.thibautmn.anomie.core.synthese.Enonce
import io.github.thibautmn.anomie.core.voix.MorceauEntendu

/** Ce que reçoit la machine de conversation. Tout est horodaté : la machine ne lit aucune horloge. */
sealed interface Entree {
    val tMs: Long

    /** Le détecteur a entendu un début de parole (voix encore inconnue). */
    data class ParoleCommencee(override val tMs: Long) : Entree

    /** Un morceau terminé, reconnu, avec sa voix. */
    data class MorceauTermine(override val tMs: Long, val morceau: MorceauEntendu) : Entree

    data class FragmentLlm(override val tMs: Long, val requete: Int, val texte: String) : Entree
    data class FinLlm(override val tMs: Long, val requete: Int, val usage: UsageLlm? = null) : Entree
    data class ErreurLlm(override val tMs: Long, val requete: Int, val raison: String) : Entree

    data class SyntheseCommencee(override val tMs: Long, val enonce: Long) : Entree
    data class SyntheseTerminee(override val tMs: Long, val enonce: Long) : Entree
    data class SyntheseEchouee(override val tMs: Long, val enonce: Long, val raison: String) : Entree

    data class BoutonAppuye(override val tMs: Long, val bouton: TypeBouton) : Entree

    /** Réveil demandé par [Effet.ProgrammerReveil] ; un réveil en trop est sans effet. */
    data class Reveil(override val tMs: Long) : Entree

    companion object {
        /** Les événements du journal qui sont des entrées de la machine (pour le rejeu). */
        fun depuis(e: Evenement): Entree? = when (e) {
            is Evenement.ParoleDebut -> ParoleCommencee(e.t)
            is Evenement.Morceau -> MorceauTermine(
                e.t,
                MorceauEntendu(
                    debutMs = e.debut,
                    finMs = e.fin,
                    micro = e.micro,
                    texte = e.texte,
                    voix = e.voix,
                    ressemblance = e.ressemblance,
                    ressemblancePrecedent = e.ressemblancePrecedent,
                    volumeDb = e.volumeDb,
                    mots = e.mots,
                ),
            )
            is Evenement.Bouton -> BoutonAppuye(e.t, e.bouton)
            else -> null
        }
    }
}

data class UsageLlm(val tokensEntree: Int? = null, val tokensSortie: Int? = null, val cout: Double? = null)

/** Ce que l'écran montre : rien, ou le mot en très gros (photo si c'est un proche : trouvée par l'application). */
sealed interface Ecran {
    data object Vide : Ecran
    data class Mot(val mot: String) : Ecran
}

/** Ce que la machine demande ; l'orchestrateur (application) ou le rejeu (tests) l'exécute. */
sealed interface Effet {
    /** Remplace le réveil précédent. */
    data class ProgrammerReveil(val tMs: Long) : Effet

    /** [essai] : 1 au premier appel d'une recherche, 2 au réessai (l'application peut changer de modèle). */
    data class AppelerLlm(val requete: Int, val messages: List<MessagePrompt>, val essai: Int = 1) : Effet
    data class AnnulerLlm(val requete: Int) : Effet

    /**
     * Quelqu'un commence à parler : ouvrir la connexion TLS (150 à 400 ms gagnés au blocage)
     * et réveiller la synthèse vocale (3,8 s pour la première phrase d'un moteur endormi).
     */
    data object PrechaufferLlm : Effet

    data class Prononcer(val enonce: Enonce) : Effet
    data object ArreterSynthese : Effet

    /** Ignorer le micro jusqu'à cette date (`Long.MAX_VALUE` : jusqu'à nouvel ordre). */
    data class IgnorerMicro(val jusquaMs: Long) : Effet

    data class Afficher(val ecran: Ecran) : Effet
    data class Journaliser(val evenement: Evenement) : Effet
}
