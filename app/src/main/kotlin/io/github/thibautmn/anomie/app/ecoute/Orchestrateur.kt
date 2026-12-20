package io.github.thibautmn.anomie.app.ecoute

import io.github.thibautmn.anomie.app.securite.ConfigTelephone
import io.github.thibautmn.anomie.core.conversation.Ecran
import io.github.thibautmn.anomie.core.conversation.Effet
import io.github.thibautmn.anomie.core.conversation.Entree
import io.github.thibautmn.anomie.core.conversation.MachineConversation
import io.github.thibautmn.anomie.core.conversation.TypeBouton
import io.github.thibautmn.anomie.core.conversation.UsageLlm
import io.github.thibautmn.anomie.core.evenements.Evenement
import io.github.thibautmn.anomie.core.prompt.RoleMessage
import io.github.thibautmn.anomie.core.synthese.EtatSynthese
import io.github.thibautmn.anomie.core.synthese.TextToSpeech
import io.github.thibautmn.anomie.llm.ErreurLlm
import io.github.thibautmn.anomie.llm.FragmentLlm
import io.github.thibautmn.anomie.llm.LlmClient
import io.github.thibautmn.anomie.llm.MessageLlm
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.Executors

/**
 * Fait tourner la [MachineConversation] de `:core` avec l'horloge réelle, comme le `Rejeu`
 * le fait en temps simulé : il lui donne les entrées et exécute ses effets.
 *
 * Tout passe par une seule boîte aux lettres, lue par un seul fil (« conversation ») : la
 * machine n'est jamais appelée de deux fils à la fois. Chaque entrée est datée **à son
 * traitement** (horloge monotone de la session), et les événements de la chaîne audio sont
 * réécrits avec cette date avant d'aller au journal : l'ordre du journal est celui qu'a vu
 * la machine, et son rejeu redonne exactement les mêmes décisions. Les dates de capture
 * (`debut`, `fin` d'un morceau) sont gardées : `t - fin` mesure le délai de la reconnaissance.
 */
class Orchestrateur(
    private val machine: MachineConversation,
    private val horloge: () -> Long,
    private val llm: LlmClient?,
    private val config: ConfigTelephone?,
    private val synthese: TextToSpeech,
    private val prechaufferSynthese: () -> Unit,
    /** Préchauffe la synthèse si elle n'a pas servi depuis un moment (début de parole). */
    private val reveillerSynthese: () -> Unit,
    private val journal: (Evenement) -> Unit,
    private val ignorerMicro: (Long) -> Unit,
    private val surEcran: (Ecran) -> Unit,
    private val surPhase: (MachineConversation.Phase) -> Unit,
) {
    private sealed interface Message {
        /** Événement de la chaîne audio : journalisé, et donné à la machine s'il en est une entrée. */
        class Audio(val evenement: Evenement) : Message

        /** Entrée datée au traitement. */
        class Entrant(val fabrique: (Long) -> Entree) : Message

        class Reveil(val cibleMs: Long) : Message

        /** Événement de diagnostic, daté au traitement (préchauffages…). */
        class Note(val fabrique: (Long) -> Evenement) : Message
    }

    private val executeur: ExecutorCoroutineDispatcher = Executors.newSingleThreadExecutor { Thread(it, "conversation") }.asCoroutineDispatcher()
    private val portee = CoroutineScope(SupervisorJob() + executeur)
    private val boite = Channel<Message>(Channel.UNLIMITED)
    private var dernierT = Long.MIN_VALUE
    private var reveil: Job? = null
    private val appels = mutableMapOf<Int, Job>()

    fun demarrer() {
        portee.launch {
            for (m in boite) {
                try {
                    traiter(m)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    journal(Evenement.Erreur(maintenant(), "orchestrateur", e.toString()))
                }
            }
        }
    }

    fun arreter() {
        boite.close()
        portee.cancel()
        executeur.close()
    }

    // ---------------------------------------------------------------- entrées (tous les fils)

    fun evenementAudio(e: Evenement) {
        boite.trySend(Message.Audio(e))
    }

    fun bouton(b: TypeBouton) {
        boite.trySend(Message.Entrant { t -> Entree.BoutonAppuye(t, b) })
    }

    fun noter(fabrique: (Long) -> Evenement) {
        boite.trySend(Message.Note(fabrique))
    }

    // ---------------------------------------------------------------- fil « conversation »

    private fun maintenant(minimum: Long = Long.MIN_VALUE): Long {
        val t = maxOf(horloge(), dernierT, minimum)
        dernierT = t
        return t
    }

    private fun traiter(m: Message) {
        when (m) {
            is Message.Audio -> {
                val e = redater(m.evenement, maintenant())
                // Quelqu'un parle : la voix de Google TTS doit être chargée avant un éventuel indice
                // (2 s pour la recharger). Indépendant du préchauffage du LLM (une fois par minute).
                if (e is Evenement.ParoleDebut) reveillerSynthese()
                journal(e)
                Entree.depuis(e)?.let { executer(machine.traiter(it)) }
            }
            is Message.Entrant -> executer(machine.traiter(m.fabrique(maintenant())))
            // Jamais avant la date demandée : la machine ne redemanderait pas ce réveil.
            is Message.Reveil -> executer(machine.traiter(Entree.Reveil(maintenant(m.cibleMs))))
            is Message.Note -> journal(m.fabrique(maintenant()))
        }
    }

    private fun redater(e: Evenement, t: Long): Evenement = when (e) {
        is Evenement.ParoleDebut -> e.copy(t = t, tChaine = e.t)
        is Evenement.SttPartiel -> e.copy(t = t)
        is Evenement.Morceau -> e.copy(t = t, tChaine = e.t)
        is Evenement.MicroChange -> e.copy(t = t)
        is Evenement.MicroSilencie -> e.copy(t = t)
        is Evenement.Appli -> e.copy(t = t)
        is Evenement.Erreur -> e.copy(t = t)
        else -> e
    }

    private fun executer(effets: List<Effet>) {
        for (e in effets) {
            when (e) {
                is Effet.ProgrammerReveil -> {
                    reveil?.cancel()
                    reveil = portee.launch {
                        delay((e.tMs - horloge()).coerceAtLeast(0))
                        boite.send(Message.Reveil(e.tMs))
                    }
                }
                is Effet.AppelerLlm -> appeler(e)
                is Effet.AnnulerLlm -> appels.remove(e.requete)?.cancel()
                Effet.PrechaufferLlm -> prechauffer()
                is Effet.Prononcer -> synthese.prononcer(e.enonce) { etat -> suiviSynthese(etat) }
                Effet.ArreterSynthese -> synthese.arreter()
                is Effet.IgnorerMicro -> ignorerMicro(e.jusquaMs)
                is Effet.Afficher -> surEcran(e.ecran)
                is Effet.Journaliser -> journal(enrichir(e.evenement))
            }
        }
        surPhase(machine.phase)
    }

    /** Le modèle n'est connu que de l'application : on l'ajoute à `llm_requete`. */
    private fun enrichir(e: Evenement): Evenement =
        if (e is Evenement.LlmRequete && config != null) e.copy(modele = config.modelePour(e.essai)) else e

    private fun suiviSynthese(etat: EtatSynthese) {
        boite.trySend(
            Message.Entrant { t ->
                when (etat) {
                    is EtatSynthese.Debut -> Entree.SyntheseCommencee(t, etat.id)
                    is EtatSynthese.Fin -> Entree.SyntheseTerminee(t, etat.id)
                    is EtatSynthese.Erreur -> Entree.SyntheseEchouee(t, etat.id, etat.raison)
                }
            },
        )
    }

    private fun prechauffer() {
        prechaufferSynthese()
        val client = llm ?: return
        portee.launch(Dispatchers.IO) {
            val ms = client.prechauffer()
            noter { t -> Evenement.Appli(t, "prechauffage_llm", ms?.let { "$it ms" } ?: "échec") }
        }
    }

    private fun appeler(e: Effet.AppelerLlm) {
        val requete = e.requete
        val client = llm
        val c = config
        if (client == null || c == null) {
            boite.trySend(Message.Entrant { t -> Entree.ErreurLlm(t, requete, "llm_non_configure") })
            return
        }
        val messages = e.messages.map { m -> MessageLlm(if (m.role == RoleMessage.SYSTEME) "system" else "user", m.contenu) }
        val corps = c.llm.requete(messages).copy(modele = c.modelePour(e.essai))
        appels[requete] = portee.launch {
            try {
                client.completer(corps).collect { f ->
                    when (f) {
                        is FragmentLlm.Texte -> boite.send(Message.Entrant { t -> Entree.FragmentLlm(t, requete, f.delta) })
                        is FragmentLlm.Fin -> {
                            val usage = f.usage?.let { u -> UsageLlm(u.tokensEntree, u.tokensSortie, u.cout) }
                            boite.send(Message.Entrant { t -> Entree.FinLlm(t, requete, usage) })
                        }
                    }
                }
            } catch (x: CancellationException) {
                throw x
            } catch (x: ErreurLlm) {
                boite.send(Message.Entrant { t -> Entree.ErreurLlm(t, requete, x.message ?: x.javaClass.simpleName) })
            } catch (x: Exception) {
                boite.send(Message.Entrant { t -> Entree.ErreurLlm(t, requete, x.toString()) })
            } finally {
                appels.remove(requete)
            }
        }
    }
}
