package io.github.thibautmn.anomie.core.evenements

import io.github.thibautmn.anomie.core.audio.IdMicro
import io.github.thibautmn.anomie.core.audio.MotReconnu
import io.github.thibautmn.anomie.core.blocage.ModeTri
import io.github.thibautmn.anomie.core.blocage.RegleBlocage
import io.github.thibautmn.anomie.core.conversation.IssueRecherche
import io.github.thibautmn.anomie.core.conversation.TypeBouton
import io.github.thibautmn.anomie.core.conversation.TypeValidation
import io.github.thibautmn.anomie.core.indices.TypeEtape
import io.github.thibautmn.anomie.core.reponse.NatureReponse
import io.github.thibautmn.anomie.core.voix.Voix
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

/**
 * Une ligne du journal JSONL. `t` est en millisecondes depuis le début de la session
 * (horloge monotone) ; la ligne `session` donne l'heure réelle du début.
 *
 * Même format sur le téléphone, sur PC et dans les tests : c'est ce qui rend les séances
 * rejouables. Les événements de la chaîne audio (`parole_debut`, `morceau`) sont les
 * entrées du rejeu ; les autres sont produits par la machine de conversation.
 */
@Serializable
sealed interface Evenement {
    val t: Long

    @Serializable
    @SerialName("session")
    data class Session(
        override val t: Long,
        val heure: String,
        val version: String,
        val reglages: JsonElement? = null,
        val infos: Map<String, String> = emptyMap(),
    ) : Evenement

    // --- Chaîne audio ---

    @Serializable
    @SerialName("parole_debut")
    data class ParoleDebut(
        override val t: Long,
        val micro: IdMicro,
        /** Heure donnée par la chaîne audio (horloge des trames), avant que l'application ne la redate. */
        @SerialName("t_chaine") val tChaine: Long? = null,
    ) : Evenement

    @Serializable
    @SerialName("stt_partiel")
    data class SttPartiel(override val t: Long, val texte: String) : Evenement

    /** Fin d'un morceau de parole : reconnaissance finale, voix et volume. */
    @Serializable
    @SerialName("morceau")
    data class Morceau(
        override val t: Long,
        val micro: IdMicro,
        val debut: Long,
        val fin: Long,
        val texte: String,
        val voix: Voix,
        val ressemblance: Float? = null,
        @SerialName("ressemblance_precedent") val ressemblancePrecedent: Float? = null,
        /** Quand la voix est décidée sur la fenêtre du tour : ressemblance du morceau seul. */
        @SerialName("ressemblance_morceau") val ressemblanceMorceau: Float? = null,
        /** Durée d'audio de la fenêtre qui a décidé de la voix, quand elle dépasse le morceau. */
        @SerialName("fenetre_ms") val fenetreMs: Long? = null,
        @SerialName("volume_db") val volumeDb: Float? = null,
        val moteur: String = "",
        val mots: List<MotReconnu> = emptyList(),
        /**
         * Heure de la décision de fin dans la chaîne audio (horloge des trames), avant que
         * l'application ne la redate : `t_chaine - fin` est l'attente du détecteur de parole,
         * `t - t_chaine` le retard de calcul et de transmission.
         */
        @SerialName("t_chaine") val tChaine: Long? = null,
    ) : Evenement

    /** Une autre application a pris le micro : on reçoit du silence (Android 10 et plus). */
    @Serializable
    @SerialName("micro_silencie")
    data class MicroSilencie(override val t: Long, val silencie: Boolean) : Evenement

    @Serializable
    @SerialName("micro_change")
    data class MicroChange(override val t: Long, val micro: IdMicro) : Evenement

    // --- Interface et synthèse vocale ---

    @Serializable
    @SerialName("bouton")
    data class Bouton(override val t: Long, val bouton: TypeBouton) : Evenement

    @Serializable
    @SerialName("synthese_debut")
    data class SyntheseDebut(
        override val t: Long,
        val id: Long,
        /** Pour le premier indice d'une recherche : délai depuis la décision de blocage. */
        @SerialName("latence_blocage_ms") val latenceBlocageMs: Long? = null,
    ) : Evenement

    @Serializable
    @SerialName("synthese_fin")
    data class SyntheseFin(override val t: Long, val id: Long) : Evenement

    @Serializable
    @SerialName("synthese_erreur")
    data class SyntheseErreur(override val t: Long, val id: Long, val raison: String) : Evenement

    // --- Décisions de la machine de conversation ---

    @Serializable
    @SerialName("blocage")
    data class Blocage(
        override val t: Long,
        val regle: RegleBlocage,
        val mode: ModeTri,
        val phrase: String,
        @SerialName("silence_ms") val silenceMs: Long,
        /** Mots pleins différents dans sa phrase et les échanges récents (voir `ReglagesPrediction.contexteMotsMin`). */
        @SerialName("mots_contexte") val motsContexte: Int? = null,
    ) : Evenement

    @Serializable
    @SerialName("llm_requete")
    data class LlmRequete(
        override val t: Long,
        val requete: Int,
        val essai: Int,
        @SerialName("tokens_estimes") val tokensEstimes: Int,
        val echanges: Int,
        /** Ajouté par l'application, qui choisit le modèle (principal, ou repli au réessai). */
        val modele: String? = null,
    ) : Evenement

    @Serializable
    @SerialName("llm_debut_recu")
    data class LlmDebutRecu(
        override val t: Long,
        val requete: Int,
        val candidat: Int,
        val debut: String,
        @SerialName("latence_ms") val latenceMs: Long,
    ) : Evenement

    @Serializable
    @SerialName("llm_fin")
    data class LlmFin(
        override val t: Long,
        val requete: Int,
        val valide: Boolean,
        val raison: String? = null,
        val candidats: List<String> = emptyList(),
        @SerialName("tokens_entree") val tokensEntree: Int? = null,
        @SerialName("tokens_sortie") val tokensSortie: Int? = null,
        val cout: Double? = null,
        @SerialName("duree_ms") val dureeMs: Long,
        val brut: String,
    ) : Evenement

    @Serializable
    @SerialName("llm_erreur")
    data class LlmErreur(override val t: Long, val requete: Int, val raison: String) : Evenement

    @Serializable
    @SerialName("llm_abandon")
    data class LlmAbandon(override val t: Long, val requete: Int, val raison: String) : Evenement

    @Serializable
    @SerialName("indice")
    data class Indice(
        override val t: Long,
        val enonce: Long,
        val candidat: Int,
        val etape: TypeEtape,
        val texte: String,
        val mot: String? = null,
    ) : Evenement

    @Serializable
    @SerialName("reponse")
    data class Reponse(
        override val t: Long,
        val nature: NatureReponse,
        val texte: String,
        val mot: String? = null,
    ) : Evenement

    @Serializable
    @SerialName("resultat")
    data class Resultat(
        override val t: Long,
        val issue: IssueRecherche,
        val validation: TypeValidation? = null,
        val mot: String? = null,
        val raison: String? = null,
    ) : Evenement

    // --- Vie de l'application (diagnostic ; ce ne sont pas des entrées du rejeu) ---

    /** Démarrage, arrêt, micro muet, reprise, préchauffages, modèles chargés… */
    @Serializable
    @SerialName("appli")
    data class Appli(override val t: Long, val quoi: String, val detail: String = "") : Evenement

    /** Une erreur de l'application (moteur, synthèse, LLM hors flux…), pour le diagnostic. */
    @Serializable
    @SerialName("erreur")
    data class Erreur(override val t: Long, val ou: String, val message: String) : Evenement

    /** Quelque chose a été entendu mais volontairement ignoré (écho de la synthèse, autre voix…). */
    @Serializable
    @SerialName("entendu_ignore")
    data class EntenduIgnore(override val t: Long, val raison: String, val texte: String) : Evenement
}
