package io.github.thibautmn.anomie.llm

import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.JsonElement
import java.util.Properties

/** Client d'un LLM compatible OpenAI, en streaming. Partagé par `:app` et `:bench`. */
interface LlmClient {
    /**
     * Flux froid : la requête part à la collecte ; arrêter la collecte annule la requête HTTP.
     * Le flux se termine par [FragmentLlm.Fin], ou échoue avec une [ErreurLlm].
     */
    fun completer(requete: RequeteLlm): Flow<FragmentLlm>

    /**
     * Ouvre la connexion (TLS) sans rien demander au modèle, pour que la vraie requête,
     * au blocage, n'ait pas à le faire. Rend la durée en ms, ou null en cas d'échec.
     */
    suspend fun prechauffer(): Long?
}

data class MessageLlm(val role: String, val contenu: String) {
    companion object {
        fun systeme(contenu: String) = MessageLlm("system", contenu)
        fun utilisateur(contenu: String) = MessageLlm("user", contenu)
    }
}

data class RequeteLlm(
    val modele: String,
    val messages: List<MessageLlm>,
    val temperature: Double = 0.2,
    val maxTokens: Int = 300,
    /** `response_format: {"type":"json_object"}` (accepté par les 4 modèles sondés, sans gain mesuré). */
    val formatJson: Boolean = false,
    /**
     * `reasoning_effort`, indispensable : sans lui, gpt-6-luna, claude-haiku-5-5 et glm-5.3-flash
     * raisonnent et épuisent `max_tokens` avant d'écrire le JSON (sonde du 2026-12-19).
     * « none » pour gpt et claude, « minimal » pour glm (qui refuse « none ») ; null : non envoyé.
     */
    val effortRaisonnement: String? = null,
    /** Paramètres propres au fournisseur (réglage du raisonnement…), ajoutés tels quels au corps. */
    val extra: Map<String, JsonElement> = emptyMap(),
)

sealed interface FragmentLlm {
    /** Horloge monotone du client, en ms. */
    val recuMs: Long

    data class Texte(val delta: String, override val recuMs: Long) : FragmentLlm

    data class Fin(
        /** `finish_reason` du modèle (« stop », « length »…). */
        val raison: String?,
        val usage: Usage?,
        override val recuMs: Long,
        /** Réception des en-têtes de la réponse : sépare l'attente du serveur de la génération. */
        val entetesMs: Long,
    ) : FragmentLlm
}

data class Usage(
    val tokensEntree: Int?,
    val tokensSortie: Int?,
    val tokensRaisonnement: Int?,
    /** Coût en dollars, quand Mammouth le donne dans le flux. */
    val cout: Double?,
)

sealed class ErreurLlm(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class Http(val code: Int, val extrait: String) : ErreurLlm("HTTP $code : $extrait")
    class Reseau(cause: Throwable) : ErreurLlm("Réseau : ${cause.message}", cause)
    class DelaiDepasse(cause: Throwable? = null) : ErreurLlm("Délai de lecture dépassé", cause)
    class FluxInvalide(detail: String) : ErreurLlm("Flux invalide : $detail")
}

/**
 * Configuration, jamais en dur : `local.properties` pour le banc, clé chiffrée par
 * Android Keystore dans l'application. [toString] ne montre jamais la clé.
 */
class ConfigLlm(
    val baseUrl: String,
    val modele: String,
    val cle: String,
    /** Explicite et générique : Cloudflare refuse le `User-Agent` par défaut de certains clients. */
    val userAgent: String = "llm-client/1.0",
    val delaiConnexionMs: Long = 5_000,
    /** Délai maximal entre deux octets du flux. */
    val delaiLectureMs: Long = 10_000,
    /** Voir [RequeteLlm.effortRaisonnement]. */
    val effortRaisonnement: String? = "none",
) {
    init {
        require(baseUrl.startsWith("https://") || baseUrl.startsWith("http://")) { "baseUrl doit commencer par https://" }
        require(modele.isNotBlank()) { "Modèle non renseigné" }
        require(cle.isNotBlank()) { "Clé non renseignée" }
    }

    override fun toString() = "ConfigLlm(baseUrl=$baseUrl, modele=$modele, cle=***, raisonnement=$effortRaisonnement)"

    /** Requête vers le modèle configuré, avec son réglage du raisonnement. */
    fun requete(messages: List<MessageLlm>) = RequeteLlm(modele, messages, effortRaisonnement = effortRaisonnement)

    companion object {
        /**
         * Lit `mammouth.baseUrl`, `mammouth.modele`, `mammouth.cle` (format de `local.properties`)
         * et, facultatif, `mammouth.raisonnement` (absent : « none » ; vide : non envoyé).
         */
        fun depuisProprietes(p: Properties, prefixe: String = "mammouth."): ConfigLlm {
            fun valeur(nom: String) = p.getProperty(prefixe + nom)?.trim()?.takeIf { it.isNotEmpty() }
                ?: throw IllegalArgumentException("Propriété absente : $prefixe$nom")
            val raisonnement = p.getProperty(prefixe + "raisonnement")?.trim()
            return ConfigLlm(
                valeur("baseUrl"), valeur("modele"), valeur("cle"),
                effortRaisonnement = if (raisonnement == null) "none" else raisonnement.ifEmpty { null },
            )
        }
    }
}
