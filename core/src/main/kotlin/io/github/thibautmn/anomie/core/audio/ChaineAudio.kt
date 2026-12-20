package io.github.thibautmn.anomie.core.audio

import io.github.thibautmn.anomie.core.evenements.Evenement
import io.github.thibautmn.anomie.core.voix.DecisionVoix
import io.github.thibautmn.anomie.core.voix.TriVoix
import kotlinx.serialization.Serializable

@Serializable
data class ReglagesChaine(
    /** Audio gardé avant le début détecté, pour que la reconnaissance ne perde pas la première syllabe. */
    val preRollMs: Long = 500,
    /**
     * Gain numérique fixe par micro, en dB, appliqué avant tout le reste ([GainNumerique]).
     * +12 dB pour le micro du téléphone en VOICE_RECOGNITION (Phase 2) ; à refaire avec sa voix.
     */
    val gainDbParMicro: Map<String, Double> = mapOf(IdMicro.TELEPHONE.valeur to 12.0),
    /** Gain des micros absents de [gainDbParMicro] (écouteur filaire : non mesuré). */
    val gainDbParDefaut: Double = 0.0,
) {
    fun gainDb(micro: IdMicro): Double = gainDbParMicro[micro.valeur] ?: gainDbParDefaut
}

/**
 * Aiguillage des trames du micro, sans moteur réel : les moteurs (Silero, empreinte, Vosk)
 * sont branchés par interface, version Android dans `:app`, version PC dans `:bench`.
 *
 * Chaque trame reçoit d'abord le gain de son micro, puis va au détecteur de parole ; pendant
 * la parole, à la reconnaissance ; à chaque fin de morceau, à l'empreinte et à la mesure du
 * volume. La chaîne produit les événements horodatés du journal (`parole_debut`,
 * `stt_partiel`, `morceau`).
 *
 * L'empreinte qui décide de la voix porte sur les dernières secondes du tour
 * ([io.github.thibautmn.anomie.core.voix.ReglagesVoix.fenetreEmpreinteMs]) : le morceau,
 * précédé des morceaux récents du même locuteur.
 *
 * Pendant que l'application parle, les trames sont ignorées ([ignorerJusqua]) :
 * le morceau en cours est abandonné, sans couper ni relancer l'écoute.
 *
 * Une instance n'est utilisée que par un seul fil (celui du micro) ; seul [ignorerJusqua]
 * peut être appelé d'un autre fil.
 */
class ChaineAudio(
    private val detecteur: DetecteurParole,
    private val stt: SpeechToText,
    private val empreinte: EmpreinteVocale?,
    private val tri: TriVoix,
    private val reglages: ReglagesChaine = ReglagesChaine(),
    /** Appelé à chaque fin de morceau, avant l'événement (enregistrement optionnel de l'audio). */
    private val observateur: ((MorceauAudio) -> Unit)? = null,
) {
    @Volatile
    private var ignorerJusquaMs = Long.MIN_VALUE
    private var enIgnorance = false
    private var paroleEnCours = false
    private var dernierPartiel = ""
    private val preRoll = ArrayDeque<Trame>()

    /** Les derniers morceaux du locuteur courant, pour l'empreinte sur la fenêtre du tour. */
    private val tour = ArrayDeque<MorceauAudio>()

    /** `Long.MAX_VALUE` au début de la synthèse ; fin de la synthèse + marge ensuite. */
    fun ignorerJusqua(ms: Long) {
        ignorerJusquaMs = ms
    }

    fun traiter(brute: Trame): List<Evenement> {
        if (brute.debutMs < ignorerJusquaMs) {
            if (!enIgnorance) couper()
            return emptyList()
        }
        enIgnorance = false
        val trame = GainNumerique.appliquer(brute, reglages.gainDb(brute.micro))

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
        observateur?.invoke(morceau)
        val final = stt.finMorceau(morceau.finMs)
        val decision = decider(morceau)
        return Evenement.Morceau(
            t = tMs,
            micro = morceau.micro,
            debut = morceau.debutMs,
            fin = morceau.finMs,
            texte = final.mots.joinToString(" ") { it.texte }.trim(),
            voix = decision.voix,
            ressemblance = decision.ressemblance,
            ressemblancePrecedent = decision.ressemblancePrecedent,
            ressemblanceMorceau = decision.ressemblanceMorceau,
            fenetreMs = decision.fenetreMs,
            volumeDb = Volume.dbfs(morceau.echantillons),
            moteur = stt.nom,
            mots = final.mots,
        )
    }

    /**
     * Empreinte du morceau (ses dernières secondes s'il est long), comparée au morceau précédent ;
     * si c'est le même locuteur, nouvelle empreinte sur la fenêtre du tour pour décider.
     */
    private fun decider(morceau: MorceauAudio): DecisionVoix {
        val e = empreinte ?: return tri.decider(null, morceau.debutMs, morceau.finMs, morceau.micro)
        val r = tri.reglages
        val maxEchantillons = (r.fenetreEmpreinteMs * FREQUENCE_HZ / 1000).toInt()
        val propre = e.calculer(dernieres(morceau, maxEchantillons))
        val ressemblancePrecedent = tri.comparerAuPrecedent(propre, morceau.debutMs, morceau.finMs)

        val dernier = tour.lastOrNull()
        val continueLeTour = dernier != null && dernier.micro == morceau.micro &&
            morceau.debutMs - dernier.finMs <= r.ecartMaxComparaisonMs && tri.memeLocuteur(ressemblancePrecedent)
        if (!continueLeTour) tour.clear()
        tour.addLast(morceau)
        // On ne garde que ce qu'il faut pour remplir la fenêtre.
        while (tour.size > 1 && tour.drop(1).sumOf { it.echantillons.size } >= maxEchantillons) tour.removeFirst()

        val dureePropreMs = minOf(morceau.dureeMs, r.fenetreEmpreinteMs)
        if (tour.size == 1 || morceau.echantillons.size >= maxEchantillons) {
            return tri.deciderSur(propre, dureePropreMs, morceau.micro, ressemblancePrecedent)
        }
        val fenetre = concatener(tour, maxEchantillons)
        val vecteur = e.calculer(fenetre)
        return tri.deciderSur(vecteur, fenetre.dureeMs, morceau.micro, ressemblancePrecedent)
            .copy(ressemblanceMorceau = tri.ressemblance(propre, morceau.micro), fenetreMs = fenetre.dureeMs)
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
        tour.clear()
        preRoll.clear()
    }

    private companion object {
        /** Les [max] derniers échantillons du morceau (tout le morceau s'il est plus court). */
        fun dernieres(m: MorceauAudio, max: Int): MorceauAudio {
            if (m.echantillons.size <= max) return m
            val e = m.echantillons.copyOfRange(m.echantillons.size - max, m.echantillons.size)
            return MorceauAudio(m.finMs - max * 1000L / FREQUENCE_HZ, m.finMs, e, m.micro)
        }

        /** Les [max] derniers échantillons des morceaux mis bout à bout (silences entre eux retirés). */
        fun concatener(morceaux: Collection<MorceauAudio>, max: Int): MorceauAudio {
            val total = morceaux.sumOf { it.echantillons.size }
            val taille = minOf(total, max)
            val audio = FloatArray(taille)
            var aSauter = total - taille
            var i = 0
            for (m in morceaux) {
                val debut = minOf(aSauter, m.echantillons.size)
                aSauter -= debut
                val n = m.echantillons.size - debut
                m.echantillons.copyInto(audio, i, debut, m.echantillons.size)
                i += n
            }
            val dernier = morceaux.last()
            return MorceauAudio(dernier.finMs - taille * 1000L / FREQUENCE_HZ, dernier.finMs, audio, dernier.micro)
        }
    }
}
