package io.github.thibautmn.anomie.core.audio

import io.github.thibautmn.anomie.core.evenements.Evenement
import io.github.thibautmn.anomie.core.voix.TriVoix
import kotlinx.serialization.Serializable

@Serializable
data class ReglagesChaine(
    /** Audio gardé avant le début détecté, pour que la reconnaissance ne perde pas la première syllabe. */
    val preRollMs: Long = 500,
)

/**
 * Aiguillage des trames du micro, sans moteur réel : les moteurs (Silero, empreinte, Vosk)
 * sont branchés par interface, version Android dans `:app`, version PC dans `:bench`.
 *
 * Chaque trame va au détecteur de parole ; pendant la parole, à la reconnaissance ;
 * à chaque fin de morceau, à l'empreinte et à la mesure du volume. La chaîne produit
 * les événements horodatés du journal (`parole_debut`, `stt_partiel`, `morceau`).
 *
 * Pendant que l'application parle, les trames sont ignorées ([ignorerJusqua]) :
 * le morceau en cours est abandonné, sans couper ni relancer l'écoute.
 */
class ChaineAudio(
    private val detecteur: DetecteurParole,
    private val stt: SpeechToText,
    private val empreinte: EmpreinteVocale?,
    private val tri: TriVoix,
    private val reglages: ReglagesChaine = ReglagesChaine(),
) {
    private var ignorerJusquaMs = Long.MIN_VALUE
    private var enIgnorance = false
    private var paroleEnCours = false
    private var dernierPartiel = ""
    private val preRoll = ArrayDeque<Trame>()

    /** `Long.MAX_VALUE` au début de la synthèse ; fin de la synthèse + marge ensuite. */
    fun ignorerJusqua(ms: Long) {
        ignorerJusquaMs = ms
    }

    fun traiter(trame: Trame): List<Evenement> {
        if (trame.debutMs < ignorerJusquaMs) {
            if (!enIgnorance) couper()
            return emptyList()
        }
        enIgnorance = false

        val evenements = mutableListOf<Evenement>()
        for (transition in detecteur.analyser(trame)) {
            when (transition) {
                is TransitionParole.Debut -> {
                    if (paroleEnCours) stt.abandonner()
                    paroleEnCours = true
                    dernierPartiel = ""
                    stt.debutMorceau(transition.tMs)
                    preRoll.filter { it.finMs > transition.tMs - reglages.preRollMs }.forEach { stt.accepter(it) }
                    evenements += Evenement.ParoleDebut(transition.tMs, trame.micro)
                }
                is TransitionParole.Fin -> {
                    if (paroleEnCours) {
                        stt.accepter(trame)
                        paroleEnCours = false
                        evenements += finMorceau(transition.morceau, trame.finMs)
                    }
                }
            }
        }
        if (paroleEnCours) {
            for (partiel in stt.accepter(trame)) {
                if (partiel.texte.isNotBlank() && partiel.texte != dernierPartiel) {
                    dernierPartiel = partiel.texte
                    evenements += Evenement.SttPartiel(trame.finMs, partiel.texte)
                }
            }
        }
        memoriser(trame)
        return evenements
    }

    private fun finMorceau(morceau: MorceauAudio, tMs: Long): Evenement.Morceau {
        val final = stt.finMorceau(morceau.finMs)
        val decision = tri.decider(empreinte?.calculer(morceau), morceau.debutMs, morceau.finMs, morceau.micro)
        return Evenement.Morceau(
            t = tMs,
            micro = morceau.micro,
            debut = morceau.debutMs,
            fin = morceau.finMs,
            texte = final.mots.joinToString(" ") { it.texte }.trim(),
            voix = decision.voix,
            ressemblance = decision.ressemblance,
            ressemblancePrecedent = decision.ressemblancePrecedent,
            volumeDb = Volume.dbfs(morceau.echantillons),
            moteur = stt.nom,
            mots = final.mots,
        )
    }

    private fun memoriser(trame: Trame) {
        preRoll.addLast(trame)
        while (preRoll.isNotEmpty() && trame.finMs - preRoll.first().debutMs > reglages.preRollMs + trame.dureeMs) {
            preRoll.removeFirst()
        }
    }

    private fun couper() {
        enIgnorance = true
        if (paroleEnCours) stt.abandonner()
        paroleEnCours = false
        detecteur.reinitialiser()
        tri.oublierPrecedent()
        preRoll.clear()
    }
}
