package io.github.thibautmn.anomie.llm

import io.github.thibautmn.anomie.core.prediction.LecteurCandidatsFlux
import io.github.thibautmn.anomie.core.prompt.ConstructeurPrompt
import io.github.thibautmn.anomie.core.prompt.ContexteExterne
import io.github.thibautmn.anomie.core.prompt.DemandePrediction
import io.github.thibautmn.anomie.core.prompt.EchangeContexte
import io.github.thibautmn.anomie.core.prompt.Proche
import io.github.thibautmn.anomie.core.prompt.RoleMessage
import io.github.thibautmn.anomie.core.voix.Voix
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Tag
import java.io.File
import java.time.LocalDateTime
import java.util.Locale
import java.util.Properties
import kotlin.test.Test

/**
 * Sonde de l'API Mammouth avec la vraie clé (§ 2.9 de la proposition de Phase 0).
 * Payante (quelques centimes au plus) : jamais lancée par défaut.
 *
 *     ./gradlew :llm:test -Psonde --tests '*Sonde*'
 *
 * Elle mesure, par modèle : connexion neuve ou préchauffée, mode JSON, réglage du
 * raisonnement ; et pour chaque appel, le délai jusqu'aux en-têtes, au premier texte,
 * au premier `debut` lisible, la durée totale, les tokens, le coût et la validité du JSON.
 * Un seul échantillon par mesure : ce n'est pas le banc de la Phase 2.
 */
@Tag("sonde")
class SondeMammouthTest {

    private val config: ConfigLlm = run {
        val chemin = System.getProperty("anomie.localProperties") ?: error("Lancer avec -Psonde")
        ConfigLlm.depuisProprietes(Properties().apply { File(chemin).inputStream().use { load(it) } })
    }

    private val modeles = listOf(config.modele, "claude-haiku-5-5", "mistral-small-2603", "glm-5.3-flash").distinct()

    private val demande = DemandePrediction(
        phrase = "cet après-midi je vais chez",
        echanges = listOf(
            EchangeContexte(Voix.AUTRE, "Tu fais quoi aujourd'hui, maman ?", 1.0, 12_000),
            EchangeContexte(Voix.ELLE, "Ce matin j'ai pris mes médicaments", 1.0, 8_000),
        ),
        externe = ContexteExterne(
            heureLocale = LocalDateTime.of(2026, 12, 17, 14, 10),
            proches = listOf(Proche("Marie", "fille"), Proche("Pierre", "fils"), Proche("Lucie", "voisine")),
            motsMemoire = listOf("pharmacie", "jardin", "coiffeur"),
            faits = listOf("Marie vient le jeudi après-midi"),
        ),
    )

    private class Mesure(
        val modele: String,
        val variante: String,
        val statut: String,
        val entetesMs: Long? = null,
        val premierTexteMs: Long? = null,
        val premierDebutMs: Long? = null,
        val totalMs: Long? = null,
        val usage: Usage? = null,
        val valide: Boolean? = null,
        val detail: String = "",
    )

    private fun maintenant() = System.nanoTime() / 1_000_000

    private suspend fun mesurer(
        client: LlmClient,
        messages: List<MessageLlm>,
        modele: String,
        variante: String,
        formatJson: Boolean = false,
        effort: String? = null,
    ): Mesure {
        val t0 = maintenant()
        var premierTexte: Long? = null
        var premierDebut: Long? = null
        var fin: FragmentLlm.Fin? = null
        val lecteur = LecteurCandidatsFlux()
        return try {
            client.completer(RequeteLlm(modele, messages, formatJson = formatJson, effortRaisonnement = effort)).collect { f ->
                when (f) {
                    is FragmentLlm.Texte -> {
                        if (premierTexte == null) premierTexte = f.recuMs - t0
                        for (s in lecteur.ajouter(f.delta)) {
                            if (s is LecteurCandidatsFlux.Signal.DebutRecu && s.index == 0 && premierDebut == null) premierDebut = f.recuMs - t0
                        }
                    }
                    is FragmentLlm.Fin -> fin = f
                }
            }
            val resultat = lecteur.terminer()
            val f = fin!!
            Mesure(
                modele, variante, "ok", f.entetesMs - t0, premierTexte, premierDebut, f.recuMs - t0, f.usage,
                valide = resultat is LecteurCandidatsFlux.Resultat.Valide,
                detail = when (resultat) {
                    is LecteurCandidatsFlux.Resultat.Valide -> resultat.candidatsValides.joinToString(", ") { "${it.mot} (${it.debut})" }
                    is LecteurCandidatsFlux.Resultat.Invalide -> resultat.raison + " — " + lecteur.texteBrut.take(120).replace("\n", " ")
                },
            )
        } catch (e: ErreurLlm) {
            Mesure(modele, variante, (e as? ErreurLlm.Http)?.let { "HTTP ${it.code}" } ?: e.javaClass.simpleName, detail = e.message.orEmpty().take(160).replace("\n", " "))
        }
    }

    @Test
    fun sonde() = runBlocking<Unit> {
        val prompt = ConstructeurPrompt(ConstructeurPrompt.gabaritPrediction()).construire(demande)
        val messages = prompt.messages.map { MessageLlm(if (it.role == RoleMessage.SYSTEME) "system" else "user", it.contenu) }
        println("Prompt : ${prompt.tokensEstimes} tokens estimés, ${prompt.echangesRetenus} échanges. Modèles : $modeles")

        val mesures = mutableListOf<Mesure>()
        val prechauffages = mutableListOf<String>()
        for (modele in modeles) {
            // Connexion neuve : DNS, TCP et TLS compris.
            mesures += mesurer(ClientMammouth(config), messages, modele, "froid")
            // Même client, connexion préchauffée.
            val client = ClientMammouth(config)
            prechauffages += "$modele : ${client.prechauffer()} ms"
            mesures += mesurer(client, messages, modele, "chaud")
            mesures += mesurer(client, messages, modele, "chaud + json_object", formatJson = true)
            for (effort in listOf("none", "minimal")) {
                val m = mesurer(client, messages, modele, "chaud + reasoning_effort=$effort", effort = effort)
                mesures += m
                if (m.statut == "ok") break
            }
        }

        fun ms(v: Long?) = v?.toString() ?: "—"
        val tableau = buildString {
            appendLine("| Modèle | Variante | Statut | En-têtes ms | 1er texte ms | 1er début ms | Total ms | Tokens entrée/sortie/raisonnement | Coût $ | JSON valide | Détail |")
            appendLine("|---|---|---|---|---|---|---|---|---|---|---|")
            for (m in mesures) {
                val u = m.usage
                val tokens = u?.let { "${it.tokensEntree ?: "?"}/${it.tokensSortie ?: "?"}/${it.tokensRaisonnement ?: "?"}" } ?: "—"
                val cout = u?.cout?.let { String.format(Locale.ROOT, "%.6f", it) } ?: "—"
                appendLine(
                    "| ${m.modele} | ${m.variante} | ${m.statut} | ${ms(m.entetesMs)} | ${ms(m.premierTexteMs)} | ${ms(m.premierDebutMs)} | " +
                        "${ms(m.totalMs)} | $tokens | $cout | ${m.valide ?: "—"} | ${m.detail.replace("|", "/")} |",
                )
            }
            appendLine()
            appendLine("Préchauffage (HEAD /models) : ${prechauffages.joinToString(" ; ")}")
            appendLine("Coût total : " + String.format(Locale.ROOT, "%.6f", mesures.sumOf { it.usage?.cout ?: 0.0 }) + " $")
        }
        println(tableau)
        File("build/sonde").mkdirs()
        File("build/sonde/resultats.md").writeText(tableau)
    }
}
