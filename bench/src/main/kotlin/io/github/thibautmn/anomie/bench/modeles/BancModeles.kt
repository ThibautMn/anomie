package io.github.thibautmn.anomie.bench.modeles

import io.github.thibautmn.anomie.core.prediction.Candidat
import io.github.thibautmn.anomie.core.prediction.LecteurCandidatsFlux
import io.github.thibautmn.anomie.core.prediction.ReglagesPrediction
import io.github.thibautmn.anomie.core.prompt.ConstructeurPrompt
import io.github.thibautmn.anomie.core.prompt.ReglagesPrompt
import io.github.thibautmn.anomie.core.prompt.RoleMessage
import io.github.thibautmn.anomie.core.texte.ComparaisonMots
import io.github.thibautmn.anomie.llm.ClientMammouth
import io.github.thibautmn.anomie.llm.ConfigLlm
import io.github.thibautmn.anomie.llm.ErreurLlm
import io.github.thibautmn.anomie.llm.FragmentLlm
import io.github.thibautmn.anomie.llm.LlmClient
import io.github.thibautmn.anomie.llm.MessageLlm
import io.github.thibautmn.anomie.llm.RequeteLlm
import io.github.thibautmn.anomie.llm.Usage
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient

/**
 * Un modèle et son réglage du raisonnement : « glm-5.3-flash:minimal ».
 * Sans « : », le raisonnement est coupé (« none ») ; « modele: » n'envoie aucun réglage.
 */
data class ModeleBanc(val nom: String, val effort: String?) {
    override fun toString() = if (effort == null) "$nom:" else "$nom:$effort"

    companion object {
        fun lire(spec: String): ModeleBanc {
            val i = spec.indexOf(':')
            if (i < 0) return ModeleBanc(spec, "none")
            return ModeleBanc(spec.substring(0, i), spec.substring(i + 1).ifBlank { null })
        }

        /** Les 4 modèles sondés en Phase 1, chacun avec le réglage qui lui fait écrire son JSON. */
        val PAR_DEFAUT = listOf("gpt-6-luna:none", "claude-haiku-5-5:none", "mistral-small-2603:none", "glm-5.3-flash:minimal")
    }
}

/**
 * - [CHAUD] : connexion ouverte par le préchauffage (`HEAD /models`) peu avant, comme dans
 *   l'application quand quelqu'un commence à parler ;
 * - [FROID] : connexion neuve (TCP et TLS compris), si le préchauffage n'a pas eu lieu ou a expiré.
 */
enum class Condition { CHAUD, FROID }

data class OptionsBanc(
    val modeles: List<ModeleBanc>,
    val conditions: List<Condition> = Condition.entries,
    val repetitions: Int = 1,
    val avecMemoire: Boolean = true,
    /** Silence entre le préchauffage et le blocage : elle parle, puis se tait. */
    val pauseApresPrechauffageMs: Long = 1_000,
    val pauseEntreAppelsMs: Long = 300,
    /** Le banc laisse finir les appels lents pour les mesurer ; l'application abandonne à 6 s. */
    val delaiMaxMs: Long = 20_000,
    /** Gabarit du prompt (`prompts/<nom>.txt`), pour comparer deux versions. */
    val gabarit: String = ConstructeurPrompt.GABARIT_PAR_DEFAUT,
)

/** Le résultat d'un appel, avec tout ce qui sert au rapport. */
data class Appel(
    val cas: CasBanc,
    val modele: ModeleBanc,
    val condition: Condition,
    val repetition: Int,
    /** « ok », « HTTP 400 », « Reseau », « delai » … */
    val statut: String,
    val prechauffageMs: Long?,
    val tokensEstimes: Int,
    val entetesMs: Long? = null,
    val premierTexteMs: Long? = null,
    /** Premier `debut` du premier candidat, prononçable : c'est lui que l'application dit tout de suite. */
    val premierDebutMs: Long? = null,
    val premierDebut: String? = null,
    val totalMs: Long? = null,
    val jsonValide: Boolean = false,
    val raison: String? = null,
    val candidats: List<Candidat> = emptyList(),
    val rang: Int? = null,
    val usage: Usage? = null,
    val brut: String = "",
) {
    val ok get() = statut == "ok"
    val top1 get() = rang == 0
    val top3 get() = rang != null && rang < 3

    /** Débuts qui commencent bien, à l'oreille, le mot proposé (« ché » → chaise). */
    val debutsCoherents: Int get() = candidats.count { ComparaisonMots.commencePar(it.mot, it.debut) }
}

/**
 * Petit banc des modèles Mammouth (§ 9 de la spécification) : chaque cas est envoyé à chaque
 * modèle, connexion préchauffée puis neuve, dans un ordre qui tourne d'un cas à l'autre
 * pour ne pas avantager un modèle quand le fournisseur ralentit.
 *
 * Il passe par le même chemin que l'application : gabarit réel, [ConstructeurPrompt],
 * [ClientMammouth], [LecteurCandidatsFlux].
 */
class BancModeles(
    private val config: ConfigLlm,
    private val jeu: JeuDeCas,
    private val options: OptionsBanc,
    private val reglagesPrediction: ReglagesPrediction = ReglagesPrediction(),
    reglagesPrompt: ReglagesPrompt = ReglagesPrompt(),
) {
    private val constructeur = ConstructeurPrompt(ConstructeurPrompt.gabaritPrediction(options.gabarit), reglagesPrompt, reglagesPrediction)

    private fun maintenant() = System.nanoTime() / 1_000_000

    val nombreAppels: Int get() = jeu.cas.size * options.modeles.size * options.conditions.size * options.repetitions

    suspend fun executer(surAppel: (Appel) -> Unit): List<Appel> {
        val chaud = ClientMammouth(config)
        val appels = mutableListOf<Appel>()
        for (repetition in 1..options.repetitions) {
            jeu.cas.forEachIndexed { i, cas ->
                val decalage = (i + repetition) % options.modeles.size
                val modeles = options.modeles.drop(decalage) + options.modeles.take(decalage)
                val conditions = if ((i + repetition) % 2 == 0) options.conditions else options.conditions.reversed()
                for (modele in modeles) for (condition in conditions) {
                    val appel = when (condition) {
                        Condition.CHAUD -> {
                            val prechauffage = chaud.prechauffer()
                            delay(options.pauseApresPrechauffageMs)
                            mesurer(chaud, cas, modele, condition, repetition, prechauffage)
                        }
                        Condition.FROID -> {
                            val http = ClientMammouth.clientParDefaut(config)
                            try {
                                mesurer(ClientMammouth(config, http), cas, modele, condition, repetition, null)
                            } finally {
                                fermer(http)
                            }
                        }
                    }
                    appels += appel
                    surAppel(appel)
                    delay(options.pauseEntreAppelsMs)
                }
            }
        }
        return appels
    }

    private fun fermer(http: OkHttpClient) {
        http.dispatcher.executorService.shutdown()
        http.connectionPool.evictAll()
    }

    private suspend fun mesurer(
        client: LlmClient,
        cas: CasBanc,
        modele: ModeleBanc,
        condition: Condition,
        repetition: Int,
        prechauffageMs: Long?,
    ): Appel {
        val prompt = constructeur.construire(jeu.demande(cas, options.avecMemoire))
        val messages = prompt.messages.map { MessageLlm(if (it.role == RoleMessage.SYSTEME) "system" else "user", it.contenu) }
        val requete = RequeteLlm(modele.nom, messages, effortRaisonnement = modele.effort)
        val lecteur = LecteurCandidatsFlux(reglagesPrediction)
        val base = Appel(cas, modele, condition, repetition, statut = "ok", prechauffageMs = prechauffageMs, tokensEstimes = prompt.tokensEstimes)

        var premierTexte: Long? = null
        var premierDebut: Pair<Long, String>? = null
        var fin: FragmentLlm.Fin? = null
        var statut = "ok"
        var erreur: String? = null
        val t0 = maintenant()
        try {
            withTimeout(options.delaiMaxMs) {
                client.completer(requete).collect { f ->
                    when (f) {
                        is FragmentLlm.Texte -> {
                            if (premierTexte == null) premierTexte = f.recuMs - t0
                            for (s in lecteur.ajouter(f.delta)) {
                                if (s is LecteurCandidatsFlux.Signal.DebutRecu && s.index == 0 && premierDebut == null) {
                                    premierDebut = (f.recuMs - t0) to s.debut
                                }
                            }
                        }
                        is FragmentLlm.Fin -> fin = f
                    }
                }
            }
        } catch (e: TimeoutCancellationException) {
            statut = "delai"
        } catch (e: ErreurLlm) {
            statut = if (e is ErreurLlm.Http) "HTTP ${e.code}" else e.javaClass.simpleName
            erreur = e.message?.take(200)
        }

        val resultat = lecteur.terminer()
        val candidats = resultat.candidatsValides
        val f = fin
        return base.copy(
            statut = statut,
            entetesMs = f?.let { it.entetesMs - t0 },
            premierTexteMs = premierTexte,
            premierDebutMs = premierDebut?.first,
            premierDebut = premierDebut?.second,
            totalMs = f?.let { it.recuMs - t0 },
            jsonValide = statut == "ok" && resultat is LecteurCandidatsFlux.Resultat.Valide,
            raison = when {
                erreur != null -> erreur
                resultat is LecteurCandidatsFlux.Resultat.Invalide -> resultat.raison
                f?.raison == "length" -> "max_tokens atteint"
                else -> null
            },
            candidats = candidats,
            rang = JeuDeCas.Correction.rang(candidats.map { it.mot }, cas.attendus),
            usage = f?.usage,
            brut = lecteur.texteBrut,
        )
    }
}
