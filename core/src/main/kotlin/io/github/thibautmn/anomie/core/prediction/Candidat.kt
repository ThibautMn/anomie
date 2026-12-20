package io.github.thibautmn.anomie.core.prediction

import io.github.thibautmn.anomie.core.texte.Normalisation
import kotlinx.serialization.Serializable

/**
 * Un candidat renvoyé par le LLM (schéma volontairement court, pour la latence).
 * `debut` est une syllabe écrite pour être bien prononcée (« ché » pour chaise).
 */
data class Candidat(
    val mot: String,
    val debut: String,
    val indiceSens: String,
    val variantes: List<String>,
) {
    /** Le mot et ses variantes, sans doublons : ce qu'on cherche dans sa réponse. */
    val variantesEtMot: List<String> get() = (listOf(mot) + variantes).distinctBy { Normalisation.cle(it) }
}

@Serializable
data class ReglagesPrediction(
    val candidatsMin: Int = 3,
    val candidatsMax: Int = 5,
    val longueurMaxMot: Int = 40,
    val longueurMaxDebut: Int = 8,
    val longueurMaxIndice: Int = 160,
    val variantesMax: Int = 10,
    /** Objectif : premier indice prononcé moins de 3 s après le blocage (au-delà : « tardif » dans le journal). */
    val delaiCibleMs: Long = 3_000,
    /** Sans début reçu à ce délai, on se tait (décision G de la Phase 0). */
    val delaiAbandonMs: Long = 6_000,
    /** Réessais si le JSON est invalide avant tout indice prononcé. */
    val reessais: Int = 1,
    /** Pas de réessai s'il reste moins que cela avant l'abandon. */
    val margeReessaiMs: Long = 1_500,
    /** Préchauffage de la connexion au plus une fois par intervalle, quand quelqu'un commence à parler. */
    val prechauffageIntervalleMs: Long = 60_000,
    /**
     * Contexte minimal pour appeler le LLM : mots pleins différents (hors mots-outils,
     * hésitations et « truc ») dans sa phrase et dans les échanges récents retenus pour le
     * prompt, les siens comme ceux des proches. En dessous, on se tait : mieux vaut ne rien
     * proposer que proposer au hasard (« j'ai allumé le truc », seul : un seul mot plein).
     * 0 : pas de minimum.
     */
    val contexteMotsMin: Int = 3,
)
