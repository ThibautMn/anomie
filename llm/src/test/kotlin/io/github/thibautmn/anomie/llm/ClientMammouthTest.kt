package io.github.thibautmn.anomie.llm

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import java.util.Properties
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ClientMammouthTest {
    private lateinit var serveur: MockWebServer

    @BeforeTest
    fun demarrer() {
        serveur = MockWebServer()
        serveur.start()
    }

    @AfterTest
    fun arreter() = serveur.close()

    private fun client(delaiLectureMs: Long = 2_000) = ClientMammouth(
        ConfigLlm(serveur.url("/v1/").toString(), "modele-test", "cle-test", delaiLectureMs = delaiLectureMs),
    )

    private val requete = RequeteLlm("modele-test", listOf(MessageLlm.systeme("S"), MessageLlm.utilisateur("U")))

    private fun chunk(contenu: String? = null, fin: String? = null) =
        """data: {"choices":[{"index":0,"delta":{${contenu?.let { "\"content\":${JsonPrimitive(it)}" } ?: ""}},"finish_reason":${fin?.let { "\"$it\"" } ?: "null"}}]}""" + "\n\n"

    private val usage = """data: {"choices":[],"usage":{"prompt_tokens":812,"completion_tokens":64,"completion_tokens_details":{"reasoning_tokens":0},"cost":0.000123}}""" + "\n\n"

    private fun sse(corps: String, tailleMorceaux: Int = 7) = MockResponse.Builder()
        .setHeader("Content-Type", "text/event-stream")
        .chunkedBody(corps, tailleMorceaux)
        .build()

    @Test
    fun `fragments de texte, puis fin avec l'usage et le coût`() = runBlocking<Unit> {
        serveur.enqueue(sse(chunk("{\"candi") + chunk("dats\":[]") + chunk("}") + chunk(fin = "stop") + usage + "data: [DONE]\n\n"))
        val fragments = client().completer(requete).toList()
        val textes = fragments.filterIsInstance<FragmentLlm.Texte>()
        assertEquals("{\"candidats\":[]}", textes.joinToString("") { it.delta })
        val fin = fragments.last()
        assertIs<FragmentLlm.Fin>(fin)
        assertEquals("stop", fin.raison)
        assertEquals(Usage(812, 64, 0, 0.000123), fin.usage)
        assertTrue(textes.zipWithNext().all { (a, b) -> a.recuMs <= b.recuMs })
        assertTrue(fin.entetesMs <= textes.first().recuMs)
    }

    @Test
    fun `corps de la requête et en-têtes`() = runBlocking<Unit> {
        serveur.enqueue(sse(chunk(fin = "stop") + "data: [DONE]\n\n"))
        val r = requete.copy(formatJson = true, effortRaisonnement = "none", extra = mapOf("top_p" to JsonPrimitive(0.9)))
        client().completer(r).toList()

        val recue = serveur.takeRequest()
        assertEquals("POST", recue.method)
        assertEquals("/v1/chat/completions", recue.url.encodedPath)
        assertEquals("Bearer cle-test", recue.headers["Authorization"])
        assertEquals("text/event-stream", recue.headers["Accept"])
        assertEquals("llm-client/1.0", recue.headers["User-Agent"])
        val corps = Json.parseToJsonElement(recue.body!!.utf8()).jsonObject
        assertEquals("modele-test", corps["model"]!!.jsonPrimitive.content)
        assertEquals(true, corps["stream"]!!.jsonPrimitive.content.toBoolean())
        assertEquals("true", corps["stream_options"]!!.jsonObject["include_usage"]!!.jsonPrimitive.content)
        assertEquals(300, corps["max_tokens"]!!.jsonPrimitive.content.toInt())
        assertEquals("json_object", corps["response_format"]!!.jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("none", corps["reasoning_effort"]!!.jsonPrimitive.content)
        assertEquals("0.9", corps["top_p"]!!.jsonPrimitive.content)
        assertEquals("""[{"role":"system","content":"S"},{"role":"user","content":"U"}]""", corps["messages"].toString())
    }

    @Test
    fun `SSE tolérant, commentaires, CRLF, data sans espace, contenus vides`() = runBlocking<Unit> {
        val corps = ": keep-alive\r\n\r\n" +
            "event: message\r\n" +
            """data:{"choices":[{"delta":{"role":"assistant","content":""}}]}""" + "\r\n\r\n" +
            chunk("a").replace("\n", "\r\n") +
            chunk("b") + chunk(fin = "stop") + "data: [DONE]\n\n"
        val textes = client().let { c -> serveur.enqueue(sse(corps, 3)); c.completer(requete).toList() }
            .filterIsInstance<FragmentLlm.Texte>().map { it.delta }
        assertEquals(listOf("a", "b"), textes)
    }

    @Test
    fun `fin sans DONE, acceptée si le modèle a donné sa raison, sinon erreur`() = runBlocking<Unit> {
        serveur.enqueue(sse(chunk("x") + chunk(fin = "stop")))
        val fin = client().completer(requete).toList().last()
        assertIs<FragmentLlm.Fin>(fin)
        assertNull(fin.usage)

        serveur.enqueue(sse(chunk("x")))
        assertFailsWith<ErreurLlm.FluxInvalide> { client().completer(requete).toList() }
    }

    @Test
    fun `erreur HTTP avec un extrait de la réponse`() = runBlocking<Unit> {
        serveur.enqueue(MockResponse.Builder().code(429).body("""{"error":"rate limit"}""").build())
        val e = assertFailsWith<ErreurLlm.Http> { client().completer(requete).toList() }
        assertEquals(429, e.code)
        assertTrue("rate limit" in e.extrait)
    }

    @Test
    fun `erreur du fournisseur au milieu du flux`() = runBlocking<Unit> {
        serveur.enqueue(sse(chunk("x") + """data: {"error":{"message":"overloaded"}}""" + "\n\n"))
        val e = assertFailsWith<ErreurLlm.FluxInvalide> { client().completer(requete).toList() }
        assertTrue("overloaded" in e.message!!)
    }

    @Test
    fun `délai de lecture dépassé`() = runBlocking<Unit> {
        serveur.enqueue(
            MockResponse.Builder().setHeader("Content-Type", "text/event-stream")
                .body(chunk("x") + chunk(fin = "stop") + "data: [DONE]\n\n")
                .bodyDelay(2, TimeUnit.SECONDS).build(),
        )
        assertFailsWith<ErreurLlm.DelaiDepasse> { client(delaiLectureMs = 200).completer(requete).toList() }
    }

    @Test
    fun `arrêter la collecte annule la requête sans attendre la fin du flux`() = runBlocking<Unit> {
        // 1 octet toutes les 50 ms : le flux complet prendrait plusieurs secondes.
        val corps = chunk("premier") + (1..20).joinToString("") { chunk("suite") } + "data: [DONE]\n\n"
        serveur.enqueue(
            MockResponse.Builder().setHeader("Content-Type", "text/event-stream")
                .body(corps).throttleBody(16, 50, TimeUnit.MILLISECONDS).build(),
        )
        val debut = System.nanoTime()
        val premier = client().completer(requete).first()
        val dureeMs = (System.nanoTime() - debut) / 1_000_000
        assertEquals("premier", (premier as FragmentLlm.Texte).delta)
        assertTrue(dureeMs < 2_000, "durée $dureeMs ms")
    }

    @Test
    fun `préchauffage de la connexion`() = runBlocking<Unit> {
        serveur.enqueue(MockResponse.Builder().code(405).build())
        assertNotNull(client().prechauffer())
        val recue = serveur.takeRequest()
        assertEquals("HEAD", recue.method)
        assertEquals("/v1/models", recue.url.encodedPath)
    }

    @Test
    fun `configuration, jamais la clé dans les messages`() {
        val p = Properties().apply {
            setProperty("mammouth.baseUrl", "https://api.example.test/v1")
            setProperty("mammouth.modele", "m")
            setProperty("mammouth.cle", "sk-secrete")
        }
        val config = ConfigLlm.depuisProprietes(p)
        assertEquals("m", config.modele)
        assertEquals("none", config.effortRaisonnement, "raisonnement coupé par défaut")
        assertEquals("none", config.requete(emptyList()).effortRaisonnement)
        assertFalse("sk-secrete" in config.toString())
        p.setProperty("mammouth.raisonnement", "minimal")
        assertEquals("minimal", ConfigLlm.depuisProprietes(p).effortRaisonnement)
        p.setProperty("mammouth.raisonnement", "")
        assertNull(ConfigLlm.depuisProprietes(p).effortRaisonnement)
        p.remove("mammouth.cle")
        val e = assertFailsWith<IllegalArgumentException> { ConfigLlm.depuisProprietes(p) }
        assertEquals("Propriété absente : mammouth.cle", e.message)
    }
}

class LecteurSseTest {
    @Test
    fun `événements sur plusieurs lignes`() {
        val l = LecteurSse()
        assertNull(l.ligne("data: un"))
        assertNull(l.ligne("data: deux"))
        assertEquals("un\ndeux", l.ligne(""))
        assertNull(l.ligne(""))
        assertNull(l.ligne("data: fin"))
        assertEquals("fin", l.terminer())
        assertNull(l.terminer())
    }
}
