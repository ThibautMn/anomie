package io.github.thibautmn.anomie.core.evenements

import io.github.thibautmn.anomie.core.conversation.Entree
import io.github.thibautmn.anomie.core.conversation.MachineConversation
import io.github.thibautmn.anomie.core.conversation.UsageLlm
import kotlin.math.abs
import kotlin.math.max

/**
 * Rejeu fidèle d'un journal du téléphone. Les entrées (chaîne audio, boutons) repassent dans
 * la machine ; le LLM répond ce qu'il avait répondu (mêmes candidats, mêmes délais) et chaque
 * énoncé dure ce qu'il avait duré. Avec les réglages de la session, la machine doit reprendre
 * les mêmes décisions : la preuve qu'un journal suffit à reproduire une séance. Avec d'autres
 * réglages, il montre ce qu'ils auraient changé (seuils réglés sur le journal réel).
 *
 * Après un changement de réglages, le LLM rejoué reste celui de la séance : la n-ième requête
 * du rejeu reçoit la n-ième réponse du journal.
 */
object RejeuJournal {

    class Resultat(val attendues: List<Evenement>, val obtenues: List<Evenement>, val ecarts: List<Ecart>, val decalageMaxMs: Long) {
        val identique get() = ecarts.isEmpty()
    }

    /** Une décision présente d'un seul côté, ou différente ; [rang] : sa place dans la suite des décisions. */
    data class Ecart(val rang: Int, val attendue: Evenement?, val obtenue: Evenement?)

    fun rejouer(journal: List<Evenement>, machine: MachineConversation, toleranceMs: Long = 150): Resultat {
        val rejeu = Rejeu(machine, llm(journal), synthese(journal))
        val fin = journal.maxOfOrNull { it.t } ?: 0
        val obtenues = decisions(rejeu.executer(Rejeu.entreesDuJournal(journal), finMs = fin).journal)
        return comparer(decisions(journal), obtenues, toleranceMs)
    }

    /** Ce que la machine décide (et donc ce qui doit se retrouver au rejeu). */
    fun decisions(journal: List<Evenement>): List<Evenement> = journal.filter {
        it is Evenement.Blocage || it is Evenement.LlmRequete || it is Evenement.Indice ||
            it is Evenement.Reponse || it is Evenement.Resultat || it is Evenement.LlmAbandon
    }

    /** Ce qui doit être égal : la décision sans son heure (et sans les estimations de jetons). */
    fun cle(e: Evenement): String = when (e) {
        is Evenement.Blocage -> "blocage ${e.regle} ${e.mode} ${e.phrase}"
        is Evenement.LlmRequete -> "llm_requete ${e.requete} essai ${e.essai} échanges ${e.echanges}"
        is Evenement.Indice -> "indice ${e.enonce} candidat ${e.candidat} ${e.etape} ${e.mot.orEmpty()}"
        is Evenement.Reponse -> "reponse ${e.nature} ${e.mot.orEmpty()}"
        is Evenement.Resultat -> "resultat ${e.issue} ${e.validation ?: ""} ${e.mot.orEmpty()} ${e.raison.orEmpty()}"
        is Evenement.LlmAbandon -> "llm_abandon ${e.requete} ${e.raison}"
        else -> e.toString()
    }

    /** Pour l'affichage : sans les phrases entendues (le journal retranscrit les voix de la pièce). */
    fun resume(e: Evenement): String = when (e) {
        is Evenement.Blocage -> "t=${e.t} blocage ${e.regle} (${e.mode}, silence ${e.silenceMs} ms)"
        is Evenement.Reponse -> "t=${e.t} reponse ${e.nature}"
        else -> "t=${e.t} " + cle(e)
    }

    fun comparer(attendues: List<Evenement>, obtenues: List<Evenement>, toleranceMs: Long): Resultat {
        val ecarts = mutableListOf<Ecart>()
        var decalage = 0L
        for (i in 0 until max(attendues.size, obtenues.size)) {
            val a = attendues.getOrNull(i)
            val o = obtenues.getOrNull(i)
            if (a != null && o != null && cle(a) == cle(o)) {
                val d = abs(a.t - o.t)
                decalage = max(decalage, d)
                if (d <= toleranceMs) continue
            }
            ecarts += Ecart(i, a, o)
        }
        return Resultat(attendues, obtenues, ecarts, decalage)
    }

    /** Durées de synthèse mesurées : latence depuis l'indice, puis durée de l'énoncé. */
    fun synthese(journal: List<Evenement>): SyntheseSimulee {
        val demandes = journal.filterIsInstance<Evenement.Indice>().associate { it.enonce to it.t }
        val fins = journal.filterIsInstance<Evenement.SyntheseFin>().associate { it.id to it.t }
        val parEnonce = journal.filterIsInstance<Evenement.SyntheseDebut>().mapNotNull { d ->
            val demande = demandes[d.id] ?: return@mapNotNull null
            val fin = fins[d.id] ?: return@mapNotNull null
            d.id to ((d.t - demande).coerceAtLeast(0) to (fin - d.t).coerceAtLeast(0))
        }.toMap()
        return SyntheseSimulee(parEnonce = parEnonce)
    }

    private class Appel(val t0: Long) {
        var debut: Evenement.LlmDebutRecu? = null
        var issue: Evenement? = null
    }

    private val premierDebut = Regex(""""debut"\s*:\s*"(?:[^"\\]|\\.)*"""")

    /**
     * Le LLM de la séance : la n-ième requête reçoit la n-ième réponse, telle que le journal l'a
     * gardée (`brut`), aux mêmes délais. Elle est coupée juste après le premier `debut`, reçu à
     * l'heure de `llm_debut_recu` ; le reste arrive à l'heure de `llm_fin`.
     */
    fun llm(journal: List<Evenement>): LlmSimule {
        val appels = mutableListOf<Appel>()
        val parRequete = mutableMapOf<Int, Appel>()
        for (e in journal) when (e) {
            is Evenement.LlmRequete -> Appel(e.t).also { appels += it; parRequete[e.requete] = it }
            is Evenement.LlmDebutRecu -> parRequete[e.requete]?.let { if (it.debut == null) it.debut = e }
            is Evenement.LlmFin -> parRequete[e.requete]?.let { if (it.issue == null) it.issue = e }
            is Evenement.LlmErreur -> parRequete[e.requete]?.let { if (it.issue == null) it.issue = e }
            else -> Unit
        }
        var rang = 0
        return LlmSimule { requete, _, t ->
            val a = appels.getOrNull(rang++) ?: return@LlmSimule emptyList()
            reponse(a, requete, t)
        }
    }

    private fun reponse(a: Appel, requete: Int, t: Long): List<Entree> = when (val issue = a.issue) {
        is Evenement.LlmErreur -> listOf(Entree.ErreurLlm(t + (issue.t - a.t0), requete, issue.raison))
        is Evenement.LlmFin -> {
            val tFin = t + (issue.t - a.t0)
            val coupure = a.debut?.let { premierDebut.find(issue.brut)?.range?.last?.plus(1) }
            val usage = UsageLlm(issue.tokensEntree, issue.tokensSortie, issue.cout)
            if (coupure == null) {
                listOf(Entree.FragmentLlm(tFin, requete, issue.brut), Entree.FinLlm(tFin, requete, usage))
            } else {
                val tDebut = minOf(tFin, t + (a.debut!!.t - a.t0))
                listOf(
                    Entree.FragmentLlm(tDebut, requete, issue.brut.substring(0, coupure)),
                    Entree.FragmentLlm(tFin, requete, issue.brut.substring(coupure)),
                    Entree.FinLlm(tFin, requete, usage),
                )
            }
        }
        else -> emptyList() // jamais arrivée (abandon, fin de séance) : la machine attendra comme au téléphone
    }
}
