package io.github.thibautmn.anomie.core.protocole

import io.github.thibautmn.anomie.core.texte.MotsOutils
import io.github.thibautmn.anomie.core.texte.Normalisation
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Un enregistrement du protocole d'essai audio (`bench/audio/protocole_v1.jsonl`), lu à voix
 * haute par le développeur, sur PC ou sur le téléphone. Le fichier enregistré s'appelle `<id>.wav`.
 * - scenario : une phrase, avec ou sans blocage attendu ;
 * - empreinte : parole d'un locuteur connu (dev ou autre) dans une situation donnée ;
 * - alternance : le développeur parle quand l'enregistreur affiche PARLEZ, la télé remplit
 *   les silences ; les intervalles sont écrits dans `<id>.labels.json`.
 */
@Serializable
data class ElementProtocole(
    val id: String,
    val type: String,
    val conditions: String,
    val consigne: String,
    val texte: String = "",
    /** Ce que la reconnaissance devrait rendre (minuscules, sans ponctuation). */
    val reference: String = "",
    val blocage: Boolean = false,
    /** « dev » ou « autre ». */
    val locuteur: String = "dev",
    @SerialName("duree_s") val dureeS: Int = 0,
    @SerialName("periode_s") val periodeS: Int = 0,
) {
    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        /** Le contenu d'un fichier JSONL du protocole. */
        fun lire(jsonl: String): List<ElementProtocole> =
            jsonl.lines().filter { it.isNotBlank() }.map { json.decodeFromString(serializer(), it) }
    }
}

/** Intervalles (ms depuis le début de l'enregistrement) où le développeur devait parler. */
@Serializable
data class Etiquettes(val parlez: List<List<Long>>) {
    fun parle(debutMs: Long, finMs: Long): Boolean {
        val chevauchement = parlez.sumOf { (a, b) -> (minOf(b, finMs) - maxOf(a, debutMs)).coerceAtLeast(0) }
        return chevauchement * 2 >= (finMs - debutMs)
    }

    fun encoder(): String = json.encodeToString(serializer(), this)

    companion object {
        private val json = Json { ignoreUnknownKeys = true }
        fun decoder(texte: String): Etiquettes = json.decodeFromString(serializer(), texte)
    }
}

/** Comparaison d'une transcription à la référence, mot à mot (sans accents ni majuscules). */
object Transcription {
    fun mots(texte: String): List<String> = Normalisation.tokens(texte).map { Normalisation.cle(it) }.filter { it.isNotEmpty() }

    /** Erreurs par mot : substitutions + insertions + omissions. */
    fun erreurs(reference: String, hypothese: String): Int = distance(mots(reference), mots(hypothese))

    /** Distance d'édition entre deux suites de mots. */
    fun distance(a: List<String>, b: List<String>): Int {
        var precedente = IntArray(b.size + 1) { it }
        for (i in 1..a.size) {
            val courante = IntArray(b.size + 1)
            courante[0] = i
            for (j in 1..b.size) {
                courante[j] = minOf(precedente[j] + 1, courante[j - 1] + 1, precedente[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
            }
            precedente = courante
        }
        return precedente[b.size]
    }

    fun hesitations(texte: String): Int = mots(texte).count { MotsOutils.estHesitation(it) }

    /** Dernier mot qui n'est pas une hésitation : c'est sur lui que repose la règle « mot-outil + silence ». */
    fun dernierMot(texte: String): String? = mots(texte).lastOrNull { !MotsOutils.estHesitation(it) }
}

/** Empreinte de référence : moyenne des vecteurs normalisés des morceaux assez longs. */
object EmpreinteMoyenne {
    fun normaliser(v: FloatArray): FloatArray {
        val n = kotlin.math.sqrt(v.sumOf { it.toDouble() * it }).toFloat()
        return if (n == 0f) v else FloatArray(v.size) { v[it] / n }
    }

    fun calculer(vecteurs: List<FloatArray>): FloatArray {
        val v = vecteurs.filter { it.isNotEmpty() }.map { normaliser(it) }
        require(v.isNotEmpty()) { "Aucun vecteur pour créer l'empreinte" }
        val somme = FloatArray(v.first().size)
        for (x in v) for (i in x.indices) somme[i] += x[i]
        return normaliser(somme)
    }
}
