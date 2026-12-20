package io.github.thibautmn.anomie.core.conversation

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
enum class TypeBouton {
    @SerialName("oui") OUI,
    @SerialName("non") NON,
    @SerialName("stop") STOP,
}

/** Comment s'est terminée une recherche de mot (un blocage). */
@Serializable
enum class IssueRecherche {
    @SerialName("valide") VALIDE,
    @SerialName("echec") ECHEC,
    @SerialName("abandon") ABANDON,
    @SerialName("stop") STOP,
}

/** Comment le mot a été validé ; la confiance associée (tableau du § 6) sera appliquée en Phase 4. */
@Serializable
enum class TypeValidation {
    @SerialName("oui_bouton") OUI_BOUTON,
    @SerialName("oui_dit") OUI_DIT,
    @SerialName("completee") COMPLETEE,
    @SerialName("repetee") REPETEE,
    @SerialName("autre_mot") AUTRE_MOT,
}
