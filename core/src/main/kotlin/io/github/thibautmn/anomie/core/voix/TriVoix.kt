package io.github.thibautmn.anomie.core.voix

import io.github.thibautmn.anomie.core.audio.IdMicro
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.math.sqrt

/**
 * Qui parle, pour un morceau de parole.
 * - [ELLE] / [AUTRE] : décidé avec son empreinte de référence ;
 * - [INDECIS] : empreinte présente mais score entre les deux seuils, ou morceau trop court ;
 * - [INCONNUE] : pas d'empreinte de référence pour ce micro (mode prudent).
 */
@Serializable
enum class Voix {
    @SerialName("elle") ELLE,
    @SerialName("autre") AUTRE,
    @SerialName("indecis") INDECIS,
    @SerialName("inconnue") INCONNUE,
}

@Serializable
data class ReglagesVoix(
    /**
     * Ressemblance (cosinus) à partir de laquelle un morceau est le sien. Valeurs provisoires
     * de la Phase 2 (voix du développeur : 3 % de rejets à tort à 0,45, aucune autre voix
     * acceptée), à revoir avec une autre personne près du téléphone et avec sa voix à elle.
     */
    val seuilElle: Float = 0.45f,
    /** Ressemblance en dessous de laquelle un morceau est une autre voix. */
    val seuilAutre: Float = 0.40f,
    /** En dessous de cette durée d'audio, l'empreinte est peu fiable : seuils plus stricts. */
    val dureeMinDecisionMs: Long = 1_000,
    val seuilElleCourt: Float = 0.55f,
    val seuilAutreCourt: Float = 0.25f,
    /** Ressemblance avec le morceau précédent en dessous de laquelle on considère que le locuteur a changé. */
    val seuilChangementLocuteur: Float = 0.50f,
    /** Au-delà de cet écart, on ne compare plus un morceau au précédent. */
    val ecartMaxComparaisonMs: Long = 5_000,
    /**
     * L'empreinte qui décide est calculée sur les dernières secondes de parole du tour :
     * le morceau, précédé des morceaux du même locuteur (moins de [ecartMaxComparaisonMs]
     * d'écart), jusqu'à cette durée. « Le truc… » est trop court seul ; un long morceau
     * est coupé à cette durée (le calcul coûte 1 s pour 15 s d'audio sur le téléphone).
     */
    val fenetreEmpreinteMs: Long = 3_000,
)

/** Ses empreintes de référence : une par micro, et éventuellement une commune aux micros. */
class ReferencesVoix(
    val modele: String,
    val parMicro: Map<IdMicro, FloatArray> = emptyMap(),
    val commune: FloatArray? = null,
) {
    fun pour(micro: IdMicro): FloatArray? = parMicro[micro] ?: commune

    companion object {
        val AUCUNE = ReferencesVoix(modele = "")
    }
}

data class DecisionVoix(
    val voix: Voix,
    /** Ressemblance avec son empreinte, si elle existe pour ce micro (calculée sur la fenêtre du tour). */
    val ressemblance: Float?,
    /** Ressemblance avec le morceau précédent : sert à repérer l'alternance des voix, même sans son empreinte. */
    val ressemblancePrecedent: Float?,
    /** Quand la décision porte sur une fenêtre plus longue que le morceau : ressemblance du morceau seul. */
    val ressemblanceMorceau: Float? = null,
    /** Durée d'audio sur laquelle porte la décision, quand elle diffère de celle du morceau. */
    val fenetreMs: Long? = null,
)

/**
 * Décide, morceau par morceau, si c'est sa voix. La décision sur le tour de parole
 * (plusieurs morceaux) est prise par [ChronologieVoix].
 */
class TriVoix(val reglages: ReglagesVoix, references: ReferencesVoix = ReferencesVoix.AUCUNE) {

    /** Remplacée quand son empreinte est créée ou s'affine. */
    var references: ReferencesVoix = references

    private var precedent: FloatArray? = null
    private var finPrecedentMs = Long.MIN_VALUE

    /** Décision sur un morceau seul (empreinte du morceau entier). */
    fun decider(vecteur: FloatArray?, debutMs: Long, finMs: Long, micro: IdMicro): DecisionVoix {
        if (vecteur == null) return DecisionVoix(Voix.INCONNUE, null, null)
        val ressemblancePrecedent = comparerAuPrecedent(vecteur, debutMs, finMs)
        return deciderSur(vecteur, finMs - debutMs, micro, ressemblancePrecedent)
    }

    /**
     * Ressemblance avec le morceau précédent (null s'il est trop ancien ou absent), puis
     * mémorise ce morceau comme le précédent du suivant.
     */
    fun comparerAuPrecedent(vecteur: FloatArray, debutMs: Long, finMs: Long): Float? {
        val anterieur = precedent
        val ressemblance = if (anterieur != null && anterieur.size == vecteur.size &&
            debutMs - finPrecedentMs <= reglages.ecartMaxComparaisonMs
        ) {
            cosinus(vecteur, anterieur)
        } else {
            null
        }
        precedent = vecteur
        finPrecedentMs = finMs
        return ressemblance
    }

    /** Vrai si la ressemblance au morceau précédent dit que c'est le même locuteur. */
    fun memeLocuteur(ressemblancePrecedent: Float?): Boolean =
        ressemblancePrecedent != null && ressemblancePrecedent >= reglages.seuilChangementLocuteur

    /** Ressemblance avec son empreinte de référence pour ce micro, ou null s'il n'y en a pas. */
    fun ressemblance(vecteur: FloatArray, micro: IdMicro): Float? =
        references.pour(micro)?.takeIf { it.size == vecteur.size }?.let { cosinus(vecteur, it) }

    /**
     * Décision sur un vecteur calculé sur [dureeMs] d'audio : le morceau seul, ou la fenêtre
     * des dernières secondes du tour. Sous [ReglagesVoix.dureeMinDecisionMs], seuils plus stricts.
     */
    fun deciderSur(vecteur: FloatArray, dureeMs: Long, micro: IdMicro, ressemblancePrecedent: Float?): DecisionVoix {
        val ressemblance = ressemblance(vecteur, micro)
            ?: return DecisionVoix(Voix.INCONNUE, null, ressemblancePrecedent)
        val court = dureeMs < reglages.dureeMinDecisionMs
        val seuilElle = if (court) reglages.seuilElleCourt else reglages.seuilElle
        val seuilAutre = if (court) reglages.seuilAutreCourt else reglages.seuilAutre
        val voix = when {
            ressemblance >= seuilElle -> Voix.ELLE
            ressemblance <= seuilAutre -> Voix.AUTRE
            else -> Voix.INDECIS
        }
        return DecisionVoix(voix, ressemblance, ressemblancePrecedent)
    }

    /** Après une coupure (micro ignoré, changement de micro), le morceau suivant n'est pas comparé au précédent. */
    fun oublierPrecedent() {
        precedent = null
        finPrecedentMs = Long.MIN_VALUE
    }

    companion object {
        fun cosinus(a: FloatArray, b: FloatArray): Float {
            require(a.size == b.size) { "Vecteurs de tailles différentes (${a.size} et ${b.size})" }
            var produit = 0.0
            var normeA = 0.0
            var normeB = 0.0
            for (i in a.indices) {
                produit += a[i].toDouble() * b[i]
                normeA += a[i].toDouble() * a[i]
                normeB += b[i].toDouble() * b[i]
            }
            if (normeA == 0.0 || normeB == 0.0) return 0f
            return (produit / (sqrt(normeA) * sqrt(normeB))).toFloat()
        }
    }
}
