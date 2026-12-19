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
    /** Ressemblance (cosinus) à partir de laquelle un morceau est le sien. */
    val seuilElle: Float = 0.60f,
    /** Ressemblance en dessous de laquelle un morceau est une autre voix. */
    val seuilAutre: Float = 0.40f,
    /** En dessous de cette durée, l'empreinte est peu fiable : seuils plus stricts. */
    val dureeMinDecisionMs: Long = 1_000,
    val seuilElleCourt: Float = 0.75f,
    val seuilAutreCourt: Float = 0.25f,
    /** Ressemblance avec le morceau précédent en dessous de laquelle on considère que le locuteur a changé. */
    val seuilChangementLocuteur: Float = 0.50f,
    /** Au-delà de cet écart, on ne compare plus un morceau au précédent. */
    val ecartMaxComparaisonMs: Long = 5_000,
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
    /** Ressemblance avec son empreinte, si elle existe pour ce micro. */
    val ressemblance: Float?,
    /** Ressemblance avec le morceau précédent : sert à repérer l'alternance des voix, même sans son empreinte. */
    val ressemblancePrecedent: Float?,
)

/**
 * Décide, morceau par morceau, si c'est sa voix. La décision sur le tour de parole
 * (plusieurs morceaux) est prise par [ChronologieVoix].
 */
class TriVoix(private val reglages: ReglagesVoix, references: ReferencesVoix = ReferencesVoix.AUCUNE) {

    /** Remplacée quand son empreinte est créée ou s'affine. */
    var references: ReferencesVoix = references

    private var precedent: FloatArray? = null
    private var finPrecedentMs = Long.MIN_VALUE

    fun decider(vecteur: FloatArray?, debutMs: Long, finMs: Long, micro: IdMicro): DecisionVoix {
        if (vecteur == null) return DecisionVoix(Voix.INCONNUE, null, null)

        val anterieur = precedent
        val ressemblancePrecedent = if (anterieur != null && anterieur.size == vecteur.size &&
            debutMs - finPrecedentMs <= reglages.ecartMaxComparaisonMs
        ) {
            cosinus(vecteur, anterieur)
        } else {
            null
        }
        precedent = vecteur
        finPrecedentMs = finMs

        val reference = references.pour(micro)?.takeIf { it.size == vecteur.size }
            ?: return DecisionVoix(Voix.INCONNUE, null, ressemblancePrecedent)

        val ressemblance = cosinus(vecteur, reference)
        val court = finMs - debutMs < reglages.dureeMinDecisionMs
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
