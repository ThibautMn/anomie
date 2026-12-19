package io.github.thibautmn.anomie.llm

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/**
 * Client Mammouth AI (`POST {baseUrl}/chat/completions`, compatible OpenAI, streaming SSE).
 *
 * Écrit pour fonctionner sans ce que Mammouth ne documente pas : l'usage dans le flux
 * (`stream_options.include_usage`) est demandé mais facultatif, le mode JSON n'est
 * envoyé que sur demande, et la validation du contenu se fait dans `:core`.
 */
class ClientMammouth(
    private val config: ConfigLlm,
    private val http: OkHttpClient = clientParDefaut(config),
    private val horlogeMs: () -> Long = { System.nanoTime() / 1_000_000 },
) : LlmClient {

    override fun completer(requete: RequeteLlm): Flow<FragmentLlm> = callbackFlow {
        val call = http.newCall(requeteHttp(requete))
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                close(traduire(e))
            }

            override fun onResponse(call: Call, response: Response) {
                try {
                    response.use { lire(it) { fragment -> trySendBlocking(fragment) } }
                    close()
                } catch (e: ErreurLlm) {
                    close(e)
                } catch (e: IOException) {
                    close(traduire(e))
                }
            }
        })
        awaitClose { call.cancel() }
    }

    override suspend fun prechauffer(): Long? = withContext(Dispatchers.IO) {
        val debut = horlogeMs()
        val requete = Request.Builder()
            .url(url("models"))
            .head()
            .header("Authorization", "Bearer ${config.cle}")
            .header("User-Agent", config.userAgent)
            .build()
        val call = http.newCall(requete)
        suspendCancellableCoroutine { suite ->
            suite.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) = suite.resume(null)
                override fun onResponse(call: Call, response: Response) {
                    response.close()
                    suite.resume(horlogeMs() - debut)
                }
            })
        }
    }

    private fun url(chemin: String) = config.baseUrl.trimEnd('/') + "/" + chemin

    private fun requeteHttp(r: RequeteLlm): Request {
        val corps = buildJsonObject {
            put("model", r.modele)
            put("messages", JsonArray(r.messages.map { m -> buildJsonObject { put("role", m.role); put("content", m.contenu) } }))
            put("stream", true)
            put("stream_options", buildJsonObject { put("include_usage", true) })
            put("temperature", r.temperature)
            put("max_tokens", r.maxTokens)
            if (r.formatJson) put("response_format", buildJsonObject { put("type", "json_object") })
            r.effortRaisonnement?.let { put("reasoning_effort", it) }
        }
        val complet = JsonObject(corps + r.extra)
        return Request.Builder()
            .url(url("chat/completions"))
            .post(complet.toString().toRequestBody(JSON))
            .header("Authorization", "Bearer ${config.cle}")
            .header("Accept", "text/event-stream")
            .header("User-Agent", config.userAgent)
            .build()
    }

    /** Lit le flux SSE et appelle [emettre] pour chaque fragment. */
    private fun lire(response: Response, emettre: (FragmentLlm) -> Unit) {
        val entetesMs = horlogeMs()
        if (!response.isSuccessful) throw ErreurLlm.Http(response.code, response.body.string().take(MAX_EXTRAIT))
        val source = response.body.source()
        val sse = LecteurSse()
        var raison: String? = null
        var usage: Usage? = null

        fun evenement(donnees: String): Boolean {
            if (donnees.trim() == "[DONE]") return true
            val objet = try {
                json.parseToJsonElement(donnees).jsonObject
            } catch (e: SerializationException) {
                throw ErreurLlm.FluxInvalide("JSON illisible dans le flux")
            } catch (e: IllegalArgumentException) {
                throw ErreurLlm.FluxInvalide("événement qui n'est pas un objet")
            }
            objet["error"]?.takeIf { it !is JsonNull }?.let { throw ErreurLlm.FluxInvalide("erreur du fournisseur : ${it.toString().take(MAX_EXTRAIT)}") }
            val choix = (objet["choices"] as? JsonArray)?.firstOrNull() as? JsonObject
            if (choix != null) {
                val contenu = ((choix["delta"] as? JsonObject)?.get("content") as? JsonPrimitive)?.contentOrNull
                if (!contenu.isNullOrEmpty()) emettre(FragmentLlm.Texte(contenu, horlogeMs()))
                (choix["finish_reason"] as? JsonPrimitive)?.contentOrNull?.let { raison = it }
            }
            (objet["usage"] as? JsonObject)?.let { usage = lireUsage(it) }
            return false
        }

        var fini = false
        while (!fini) {
            val ligne = source.readUtf8Line()
            val donnees = if (ligne == null) sse.terminer() else sse.ligne(ligne)
            if (donnees != null) fini = evenement(donnees)
            if (ligne == null) break
        }
        // Certains intermédiaires omettent [DONE] : la fin est acceptée si le modèle a dit pourquoi il s'arrêtait.
        if (!fini && raison == null) throw ErreurLlm.FluxInvalide("flux interrompu avant la fin")
        emettre(FragmentLlm.Fin(raison, usage, horlogeMs(), entetesMs))
    }

    private fun lireUsage(u: JsonObject): Usage {
        fun entier(o: JsonObject?, nom: String) = (o?.get(nom) as? JsonPrimitive)?.intOrNull
        val details = u["completion_tokens_details"] as? JsonObject
        return Usage(
            tokensEntree = entier(u, "prompt_tokens"),
            tokensSortie = entier(u, "completion_tokens"),
            tokensRaisonnement = entier(details, "reasoning_tokens"),
            cout = (u["cost"] as? JsonPrimitive)?.doubleOrNull,
        )
    }

    private fun traduire(e: IOException): ErreurLlm = when (e) {
        is SocketTimeoutException -> ErreurLlm.DelaiDepasse(e)
        else -> ErreurLlm.Reseau(e)
    }

    companion object {
        private val JSON = "application/json; charset=utf-8".toMediaType()
        private const val MAX_EXTRAIT = 500
        private val json = Json { ignoreUnknownKeys = true }

        /** Pas de délai global (la machine de conversation abandonne à 6 s) ; délai entre deux octets. */
        fun clientParDefaut(config: ConfigLlm): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(config.delaiConnexionMs, TimeUnit.MILLISECONDS)
            .readTimeout(config.delaiLectureMs, TimeUnit.MILLISECONDS)
            .writeTimeout(config.delaiConnexionMs, TimeUnit.MILLISECONDS)
            .build()
    }
}
