package io.github.thibautmn.anomie.core.evenements

import io.github.thibautmn.anomie.core.conversation.Effet
import io.github.thibautmn.anomie.core.conversation.Entree
import io.github.thibautmn.anomie.core.conversation.MachineConversation
import io.github.thibautmn.anomie.core.conversation.UsageLlm
import io.github.thibautmn.anomie.core.prompt.MessagePrompt
import java.util.PriorityQueue
import kotlin.math.max

/** LLM simulé pour le rejeu : ce que produira un appel, daté à partir de l'heure de l'appel. */
fun interface LlmSimule {
    fun repondre(requete: Int, messages: List<MessagePrompt>, tMs: Long): List<Entree>
}

/**
 * Une réponse écrite à l'avance : le texte est découpé en fragments réguliers.
 * Avec [erreur], le flux s'arrête sur une erreur après les fragments.
 */
data class ReponseScriptee(
    val texte: String,
    val premierFragmentMs: Long = 600,
    val intervalleMs: Long = 20,
    val tailleFragment: Int = 8,
    val erreur: String? = null,
    val usage: UsageLlm? = null,
) {
    fun entrees(requete: Int, t0: Long): List<Entree> {
        val morceaux = texte.chunked(tailleFragment.coerceAtLeast(1))
        val resultat = morceaux.mapIndexed { i, m ->
            Entree.FragmentLlm(t0 + premierFragmentMs + i * intervalleMs, requete, m) as Entree
        }.toMutableList()
        val tFin = t0 + premierFragmentMs + morceaux.size * intervalleMs
        resultat += if (erreur != null) Entree.ErreurLlm(tFin, requete, erreur) else Entree.FinLlm(tFin, requete, usage)
        return resultat
    }
}

/** Réponses données dans l'ordre des appels ; au-delà, le LLM ne répond jamais (délai dépassé). */
class LlmScripte(private val reponses: List<ReponseScriptee>) : LlmSimule {
    constructor(vararg reponses: ReponseScriptee) : this(reponses.toList())

    var appels = 0
        private set

    override fun repondre(requete: Int, messages: List<MessagePrompt>, tMs: Long): List<Entree> =
        reponses.getOrNull(appels++)?.entrees(requete, tMs).orEmpty()
}

/**
 * Synthèse vocale simulée : durée proportionnelle au texte, ou, pour les énoncés de
 * [parEnonce] (id → latence, durée), celles mesurées sur le téléphone (rejeu d'un journal).
 */
data class SyntheseSimulee(
    val latenceMs: Long = 150,
    val msParCaractere: Long = 70,
    val dureeMinMs: Long = 400,
    val parEnonce: Map<Long, Pair<Long, Long>> = emptyMap(),
) {
    fun duree(texte: String): Long = max(dureeMinMs, texte.length * msParCaractere)
    fun latence(id: Long): Long = parEnonce[id]?.first ?: latenceMs
    fun duree(id: Long, texte: String): Long = parEnonce[id]?.second ?: duree(texte)
}

/**
 * Rejeu en temps simulé : simulateur à événements discrets qui fait tourner la machine
 * de conversation comme l'orchestrateur de l'application, mais sans attendre.
 *
 * Il prend les entrées venues de l'extérieur (chaîne audio, boutons), exécute les effets
 * (réveils, LLM simulé, synthèse simulée) et rend le journal produit par la machine.
 * Il sert aux tests de scénarios et au réglage des seuils sur de vraies séances (journal
 * JSONL rejoué avec d'autres réglages, sans aucun audio).
 */
class Rejeu(
    private val machine: MachineConversation,
    private val llm: LlmSimule = LlmScripte(),
    private val synthese: SyntheseSimulee = SyntheseSimulee(),
) {
    class Resultat(val journal: List<Evenement>, val effets: List<Pair<Long, Effet>>) {
        inline fun <reified T : Evenement> evenements(): List<T> = journal.filterIsInstance<T>()
        inline fun <reified T : Effet> effetsDe(): List<Pair<Long, T>> =
            effets.filter { it.second is T }.map { it.first to it.second as T }
    }

    private class Programmee(val entree: Entree, val ordre: Long, val requete: Int? = null, val enonce: Long? = null)

    fun executer(entrees: List<Entree>, finMs: Long = Long.MAX_VALUE): Resultat {
        val file = PriorityQueue(compareBy<Programmee>({ it.entree.tMs }, { it.ordre }))
        var ordre = 0L
        fun programmer(e: Entree, requete: Int? = null, enonce: Long? = null) {
            file += Programmee(e, ordre++, requete, enonce)
        }
        entrees.forEach { programmer(it) }

        val journal = mutableListOf<Evenement>()
        val effets = mutableListOf<Pair<Long, Effet>>()
        var reveil: Long? = null
        var syntheseEnCours: Long? = null

        while (true) {
            val prochaine = file.peek()
            val r = reveil
            // À égalité, l'entrée extérieure passe avant le réveil.
            val entree = if (r != null && (prochaine == null || r < prochaine.entree.tMs)) Entree.Reveil(r) else prochaine?.entree ?: break
            if (entree.tMs > finMs) break
            if (entree is Entree.Reveil) reveil = null else file.poll()
            val maintenant = entree.tMs

            for (effet in machine.traiter(entree)) {
                effets += maintenant to effet
                when (effet) {
                    is Effet.ProgrammerReveil -> reveil = max(effet.tMs, maintenant)
                    is Effet.AppelerLlm ->
                        llm.repondre(effet.requete, effet.messages, maintenant).forEach { programmer(it, requete = effet.requete) }
                    is Effet.AnnulerLlm -> file.removeIf { it.requete == effet.requete }
                    is Effet.Prononcer -> {
                        val id = effet.enonce.id
                        val debut = maintenant + synthese.latence(id)
                        programmer(Entree.SyntheseCommencee(debut, id), enonce = id)
                        programmer(Entree.SyntheseTerminee(debut + synthese.duree(id, effet.enonce.texte), id), enonce = id)
                        syntheseEnCours = id
                    }
                    Effet.ArreterSynthese -> {
                        val id = syntheseEnCours
                        if (id != null) file.removeIf { it.enonce == id }
                    }
                    is Effet.Journaliser -> journal += effet.evenement
                    is Effet.IgnorerMicro, is Effet.Afficher, Effet.PrechaufferLlm -> Unit
                }
            }
        }
        return Resultat(journal, effets)
    }

    companion object {
        /** Les entrées d'un journal enregistré : chaîne audio et boutons. Le reste est recalculé. */
        fun entreesDuJournal(evenements: List<Evenement>): List<Entree> = evenements.mapNotNull { Entree.depuis(it) }
    }
}
