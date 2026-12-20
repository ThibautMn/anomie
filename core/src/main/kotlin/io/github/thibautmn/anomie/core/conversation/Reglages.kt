package io.github.thibautmn.anomie.core.conversation

import io.github.thibautmn.anomie.core.audio.ReglagesChaine
import io.github.thibautmn.anomie.core.blocage.ReglagesBlocage
import io.github.thibautmn.anomie.core.evenements.CodecJsonl
import io.github.thibautmn.anomie.core.prediction.ReglagesPrediction
import io.github.thibautmn.anomie.core.prompt.ReglagesPrompt
import io.github.thibautmn.anomie.core.reponse.ReglagesReponse
import io.github.thibautmn.anomie.core.voix.ReglagesAdresse
import io.github.thibautmn.anomie.core.voix.ReglagesChronologie
import io.github.thibautmn.anomie.core.synthese.ReecritureDebut
import io.github.thibautmn.anomie.core.voix.ReglagesVoix
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

@Serializable
data class ReglagesIndices(
    /** Attente après chaque étape, à partir de la fin de la synthèse. */
    val attenteApresDebutMs: Long = 3_000,
    val attenteApresSensMs: Long = 4_000,
    /** Fenêtre de validation après le mot entier (5 à 8 s dans la spécification). */
    val attenteApresMotMs: Long = 6_000,
    /** Le micro reste ignoré un peu après la fin de la synthèse (écho, réverbération). */
    val margeMicroApresSyntheseMs: Long = 300,
    /** Ce qui est entendu juste après la synthèse et répète ses mots est un écho. */
    val margeEchoMs: Long = 800,
    /** Garde-fou si la synthèse ne signale jamais sa fin. */
    val dureeMaxSyntheseMs: Long = 10_000,
    /** Après un morceau ignoré (autre voix), délai avant l'étape suivante. */
    val repriseApresVoixIgnoreeMs: Long = 1_500,
    val candidatsSansReactionMax: Int = 2,
    /** Le mot validé reste affiché en grand ce temps-là. */
    val affichageApresValidationMs: Long = 10_000,
    /** Texte prononcé : « ma… » (minuscules et points de suspension : certains moteurs épellent « MA »). */
    val suffixeDebut: String = "…",
    /** Réécrire les débuts que la synthèse épellerait (« èd » → « ède » : voir `ReecritureDebut`). */
    val reecrireDebuts: Boolean = true,
    /** Réécritures exactes, avant les règles (débuts mal lus relevés sur le moteur du téléphone). */
    val reecrituresDebuts: Map<String, String> = ReecritureDebut.EXCEPTIONS,
    val suffixeMot: String = " ?",
)

/** Mode prudent : pas d'empreinte de référence, ou voix indécise. */
@Serializable
data class ReglagesPrudent(
    val autorise: Boolean = true,
    /** Exiger une conversation où les voix alternent (changement de locuteur peu avant). */
    val exigeAlternance: Boolean = true,
    /** Volume minimal : une voix proche du téléphone. */
    val volumeMinDb: Float = -35f,
    /** Silences requis multipliés par ce facteur. */
    val facteurSilence: Double = 1.5,
)

/** Tous les seuils, configurables, écrits en tête de chaque journal. */
@Serializable
data class Reglages(
    val chaine: ReglagesChaine = ReglagesChaine(),
    val voix: ReglagesVoix = ReglagesVoix(),
    val chronologie: ReglagesChronologie = ReglagesChronologie(),
    val adresse: ReglagesAdresse = ReglagesAdresse(),
    val prudent: ReglagesPrudent = ReglagesPrudent(),
    val blocage: ReglagesBlocage = ReglagesBlocage(),
    val prediction: ReglagesPrediction = ReglagesPrediction(),
    val indices: ReglagesIndices = ReglagesIndices(),
    val reponse: ReglagesReponse = ReglagesReponse(),
    val prompt: ReglagesPrompt = ReglagesPrompt(),
) {
    fun enJson(): JsonElement = CodecJsonl.json.encodeToJsonElement(serializer(), this)

    companion object {
        /** Lit des réglages partiels : les champs absents gardent leur valeur par défaut. */
        fun depuisJson(texte: String): Reglages = CodecJsonl.json.decodeFromString(serializer(), texte)
    }
}
