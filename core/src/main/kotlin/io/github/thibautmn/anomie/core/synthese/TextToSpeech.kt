package io.github.thibautmn.anomie.core.synthese

/** Où prononcer : l'écouteur s'il est branché, sinon le haut-parleur, ou les deux (pour que les proches entendent). */
enum class Sortie { AUTOMATIQUE, ECOUTEUR, HAUT_PARLEUR, LES_DEUX }

/**
 * Une phrase à prononcer. [fichier] désigne un enregistrement (début de prénom enregistré,
 * ou synthèse mise en cache) : s'il existe, il est joué à la place de la synthèse.
 */
data class Enonce(val id: Long, val texte: String, val fichier: String? = null, val sortie: Sortie = Sortie.AUTOMATIQUE)

sealed interface EtatSynthese {
    val id: Long

    data class Debut(override val id: Long) : EtatSynthese
    data class Fin(override val id: Long) : EtatSynthese
    data class Erreur(override val id: Long, val raison: String) : EtatSynthese
}

/** Synthèse vocale (Android TTS dans `:app`). Le suivi est renvoyé à la machine de conversation. */
interface TextToSpeech {
    /** Vrai seulement si le moteur prend en charge SSML `<phoneme>` (non documenté, à vérifier par moteur). */
    val prendEnChargePhoneme: Boolean

    fun prononcer(enonce: Enonce, suivi: (EtatSynthese) -> Unit)

    fun arreter()
}
