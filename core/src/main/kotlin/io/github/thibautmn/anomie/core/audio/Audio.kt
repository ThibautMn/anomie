package io.github.thibautmn.anomie.core.audio

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** PCM 16 bits, mono : le format lu par `AudioRecord` et attendu par Vosk et sherpa-onnx. */
const val FREQUENCE_HZ = 16_000

/** Micro utilisé : « telephone », « jack », « usb:… ». Une empreinte et un volume de référence par micro. */
@Serializable
@JvmInline
value class IdMicro(val valeur: String) {
    override fun toString() = valeur

    companion object {
        val TELEPHONE = IdMicro("telephone")
        val JACK = IdMicro("jack")
    }
}

/** Une trame lue au micro (ou dans un fichier WAV), datée par son premier échantillon. */
class Trame(val debutMs: Long, val echantillons: ShortArray, val micro: IdMicro) {
    val dureeMs: Long get() = echantillons.size * 1000L / FREQUENCE_HZ
    val finMs: Long get() = debutMs + dureeMs
}

/** Un morceau de parole découpé par le détecteur, échantillons entre -1 et 1. */
class MorceauAudio(val debutMs: Long, val finMs: Long, val echantillons: FloatArray, val micro: IdMicro) {
    val dureeMs: Long get() = finMs - debutMs
}

/** Micro du téléphone, ou fichier WAV dans le banc et les tests. */
interface SourceAudio : AutoCloseable {
    /** Bloquant ; null à la fin du fichier ou après fermeture. */
    fun lire(): Trame?
}

/** Détecteur de parole (Silero via sherpa-onnx). */
interface DetecteurParole {
    /** Débuts et fins de parole survenus dans cette trame, dans l'ordre. */
    fun analyser(trame: Trame): List<TransitionParole>

    /** Oublie le morceau en cours (micro ignoré pendant la synthèse, changement de micro). */
    fun reinitialiser()
}

sealed interface TransitionParole {
    data class Debut(val tMs: Long) : TransitionParole
    class Fin(val morceau: MorceauAudio) : TransitionParole
}

/** Calcul d'une empreinte vocale (vecteur) pour un morceau. La comparaison est dans `TriVoix`. */
interface EmpreinteVocale {
    /** Nom du modèle, écrit avec chaque vecteur : deux modèles différents ne se comparent pas. */
    val modele: String

    fun calculer(morceau: MorceauAudio): FloatArray
}

/** Reconnaissance vocale branchée sur notre flux (Vosk, ou autre candidat de la Phase 2). */
interface SpeechToText {
    /** Nom du moteur et du modèle, écrit dans le journal : « vosk-small-fr-0.22 ». */
    val nom: String

    fun debutMorceau(tMs: Long)

    /** Ce qui est disponible maintenant, sans attendre. */
    fun accepter(trame: Trame): List<ResultatStt.Partiel>

    fun finMorceau(tMs: Long): ResultatStt.Final

    /** Abandonne le morceau en cours sans produire de résultat. */
    fun abandonner()
}

sealed interface ResultatStt {
    data class Partiel(val texte: String, val tMs: Long) : ResultatStt
    data class Final(val mots: List<MotReconnu>, val tMs: Long) : ResultatStt
}

/** Un mot reconnu, avec ses dates (millisecondes de session) et sa confiance si le moteur la donne. */
@Serializable
data class MotReconnu(
    @SerialName("m") val texte: String,
    @SerialName("d") val debutMs: Long,
    @SerialName("f") val finMs: Long,
    @SerialName("c") val confiance: Float? = null,
)
