package io.github.thibautmn.anomie.core.prompt

import io.github.thibautmn.anomie.core.prediction.ReglagesPrediction
import io.github.thibautmn.anomie.core.voix.Voix
import kotlinx.serialization.Serializable
import java.time.LocalDateTime
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.ceil

@Serializable
data class ReglagesPrompt(
    /** Objectif de la spécification : moins de 1 500 tokens en entrée. */
    val budgetTokens: Int = 1_500,
    val echangesMax: Int = 8,
    val ageMaxEchangeMs: Long = 5 * 60_000,
    /** Score « adressée à elle » minimal pour qu'une phrase entre dans le contexte (voir `ReglagesAdresse`). */
    val seuilContexte: Double = 0.65,
    val motsMemoireMax: Int = 15,
    val faitsMax: Int = 5,
    /**
     * Estimation des tokens. Sonde du 2026-12-19, même prompt de 1 670 caractères :
     * 446 à 471 tokens pour gpt, mistral et glm (3,5 à 3,7 caractères par token),
     * 750 pour claude-haiku (2,2). À régler selon le modèle choisi.
     */
    val caracteresParToken: Double = 3.2,
)

data class Proche(val prenom: String, val lien: String)

/** Ce que la machine ne connaît pas : heure réelle, proches, mémoire (sélectionnée par score en Phase 4). */
data class ContexteExterne(
    val heureLocale: LocalDateTime? = null,
    val proches: List<Proche> = emptyList(),
    val motsMemoire: List<String> = emptyList(),
    val faits: List<String> = emptyList(),
)

fun interface SourceContexte {
    fun contexte(tMs: Long): ContexteExterne
}

/** Une phrase récente, avec sa voix et son score « adressée à elle ». */
data class EchangeContexte(val voix: Voix, val texte: String, val poids: Double, val ilYaMs: Long)

data class DemandePrediction(
    /** Le début de phrase sur lequel elle bloque. */
    val phrase: String,
    /** Les phrases précédentes, de la plus ancienne à la plus récente. */
    val echanges: List<EchangeContexte>,
    val externe: ContexteExterne,
)

enum class RoleMessage { SYSTEME, UTILISATEUR }

data class MessagePrompt(val role: RoleMessage, val contenu: String)

data class PromptConstruit(
    val messages: List<MessagePrompt>,
    val tokensEstimes: Int,
    val echangesRetenus: Int,
    /** Vrai si le budget est dépassé même après avoir tout retiré sauf la phrase. */
    val horsBudget: Boolean,
)

/**
 * Estimation grossière des tokens d'un texte français (le rapport caractères/token dépend
 * du tokeniseur du modèle). Les vrais chiffres reviennent dans le flux (`usage`) et sont
 * écrits dans le journal.
 */
class EstimateurTokens(private val caracteresParToken: Double = 3.2) {
    fun estimer(texte: String): Int = ceil(texte.length / caracteresParToken).toInt()

    fun estimer(messages: List<MessagePrompt>): Int = messages.sumOf { estimer(it.contenu) + PAR_MESSAGE } + 3

    private companion object {
        const val PAR_MESSAGE = 4
    }
}

/**
 * Construit les messages envoyés au LLM à partir du gabarit (fichier versionné,
 * exclu de git) : un message système fixe, puis un message de contexte.
 * Si le budget de tokens est dépassé, on retire d'abord les échanges les plus anciens,
 * puis les mots de la mémoire, puis les faits ; jamais la phrase.
 */
class ConstructeurPrompt(
    private val gabarit: Gabarit,
    private val reglages: ReglagesPrompt = ReglagesPrompt(),
    private val reglagesPrediction: ReglagesPrediction = ReglagesPrediction(),
) {
    private val estimateur = EstimateurTokens(reglages.caracteresParToken)

    private val systeme: String = gabarit.remplir(
        SYSTEME,
        mapOf(
            "candidats_min" to reglagesPrediction.candidatsMin.toString(),
            "candidats_max" to reglagesPrediction.candidatsMax.toString(),
        ),
    )

    fun construire(demande: DemandePrediction): PromptConstruit {
        val echanges = demande.echanges
            .filter { it.poids >= reglages.seuilContexte && it.ilYaMs <= reglages.ageMaxEchangeMs && it.texte.isNotBlank() }
            .takeLast(reglages.echangesMax)
        var nEchanges = echanges.size
        var nMots = minOf(demande.externe.motsMemoire.size, reglages.motsMemoireMax)
        var nFaits = minOf(demande.externe.faits.size, reglages.faitsMax)

        while (true) {
            val messages = listOf(
                MessagePrompt(RoleMessage.SYSTEME, systeme),
                MessagePrompt(RoleMessage.UTILISATEUR, contexte(demande, echanges.takeLast(nEchanges), nMots, nFaits)),
            )
            val tokens = estimateur.estimer(messages)
            val reduit = when {
                tokens <= reglages.budgetTokens -> false
                nEchanges > 0 -> { nEchanges--; true }
                nMots > 0 -> { nMots--; true }
                nFaits > 0 -> { nFaits--; true }
                else -> false
            }
            if (!reduit) return PromptConstruit(messages, tokens, nEchanges, horsBudget = tokens > reglages.budgetTokens)
        }
    }

    private fun contexte(d: DemandePrediction, echanges: List<EchangeContexte>, nMots: Int, nFaits: Int): String {
        val heure = d.externe.heureLocale
        return gabarit.remplir(
            CONTEXTE,
            mapOf(
                "phrase" to d.phrase,
                "echanges" to liste(echanges.map { e ->
                    gabarit.remplir(
                        sectionEchange(e.voix),
                        mapOf("texte" to e.texte, "poids" to String.format(Locale.ROOT, "%.1f", e.poids), "il_y_a_s" to (e.ilYaMs / 1000).toString()),
                    )
                }),
                "proches" to liste(d.externe.proches.map { gabarit.remplir(PROCHE, mapOf("prenom" to it.prenom, "lien" to it.lien)) }),
                "memoire" to liste(d.externe.motsMemoire.take(nMots).map { gabarit.remplir(MOT_MEMOIRE, mapOf("mot" to it)) }),
                "faits" to liste(d.externe.faits.take(nFaits).map { gabarit.remplir(FAIT, mapOf("texte" to it)) }),
                "heure" to (heure?.let { String.format(Locale.ROOT, "%02d:%02d", it.hour, it.minute) } ?: ""),
                "jour" to (heure?.dayOfWeek?.getDisplayName(TextStyle.FULL, Locale.FRENCH) ?: ""),
            ),
        )
    }

    private fun liste(lignes: List<String>): String = if (lignes.isEmpty()) gabarit.section(LISTE_VIDE) else lignes.joinToString("\n")

    private fun sectionEchange(voix: Voix) = when (voix) {
        Voix.ELLE -> ECHANGE_ELLE
        Voix.AUTRE -> ECHANGE_AUTRE
        Voix.INDECIS, Voix.INCONNUE -> ECHANGE_INCONNU
    }

    companion object {
        const val SYSTEME = "systeme"
        const val CONTEXTE = "contexte"
        const val ECHANGE_ELLE = "echange_elle"
        const val ECHANGE_AUTRE = "echange_autre"
        const val ECHANGE_INCONNU = "echange_inconnu"
        const val PROCHE = "proche"
        const val MOT_MEMOIRE = "mot_memoire"
        const val FAIT = "fait"
        const val LISTE_VIDE = "liste_vide"

        private val champsEchange = setOf("texte", "poids", "il_y_a_s")

        /** Sections et champs autorisés du gabarit de prédiction. */
        val SCHEMA: Map<String, Set<String>> = mapOf(
            SYSTEME to setOf("candidats_min", "candidats_max"),
            CONTEXTE to setOf("phrase", "echanges", "proches", "memoire", "faits", "heure", "jour"),
            ECHANGE_ELLE to champsEchange,
            ECHANGE_AUTRE to champsEchange,
            ECHANGE_INCONNU to champsEchange,
            PROCHE to setOf("prenom", "lien"),
            MOT_MEMOIRE to setOf("mot"),
            FAIT to setOf("texte"),
            LISTE_VIDE to emptySet(),
        )

        val OBLIGATOIRES: Map<String, Set<String>> = mapOf(CONTEXTE to setOf("phrase"))

        /** Gabarit de prédiction, `prompts/<nom>.txt` (version numérotée : prediction_v1, prediction_v2…). */
        fun gabaritPrediction(nom: String = "prediction_v1"): Gabarit =
            Gabarit.lire(nom, Gabarit.texteRessource(nom), SCHEMA, OBLIGATOIRES)
    }
}
