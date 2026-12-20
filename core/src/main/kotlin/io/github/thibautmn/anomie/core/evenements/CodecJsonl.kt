package io.github.thibautmn.anomie.core.evenements

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/** Lecture et écriture du journal : un événement JSON par ligne. */
object CodecJsonl {

    val json: Json = Json {
        classDiscriminator = "type"
        explicitNulls = false
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun encoder(evenement: Evenement): String = json.encodeToString(Evenement.serializer(), evenement)

    fun decoder(ligne: String): Evenement = json.decodeFromString(Evenement.serializer(), ligne)

    class Lecture(val evenements: List<Evenement>, val lignesIgnorees: List<Int>)

    /**
     * Lit un journal entier. Les lignes vides sont sautées. Avec [tolerant], une ligne
     * illisible (type inconnu d'une version plus récente, ligne tronquée) est ignorée et
     * son numéro est rendu ; sinon elle lève une erreur qui donne son numéro.
     */
    fun decoderTout(texte: String, tolerant: Boolean = false): Lecture {
        val evenements = mutableListOf<Evenement>()
        val ignorees = mutableListOf<Int>()
        texte.lineSequence().forEachIndexed { i, ligne ->
            if (ligne.isBlank()) return@forEachIndexed
            try {
                evenements += decoder(ligne)
            } catch (e: SerializationException) {
                if (!tolerant) throw IllegalArgumentException("Journal illisible, ligne ${i + 1} : ${e.message}", e)
                ignorees += i + 1
            } catch (e: IllegalArgumentException) {
                if (!tolerant) throw IllegalArgumentException("Journal illisible, ligne ${i + 1} : ${e.message}", e)
                ignorees += i + 1
            }
        }
        return Lecture(evenements, ignorees)
    }
}
