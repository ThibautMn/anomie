package io.github.thibautmn.anomie.core.voix

import io.github.thibautmn.anomie.core.audio.IdMicro
import io.github.thibautmn.anomie.core.audio.MotReconnu
import io.github.thibautmn.anomie.core.texte.Normalisation
import kotlinx.serialization.Serializable

/** Un morceau de parole reconnu, avec sa voix : l'unité que reçoit la machine de conversation. */
data class MorceauEntendu(
    val debutMs: Long,
    val finMs: Long,
    val micro: IdMicro,
    val texte: String,
    val voix: Voix,
    val ressemblance: Float? = null,
    val ressemblancePrecedent: Float? = null,
    val volumeDb: Float? = null,
    val mots: List<MotReconnu> = emptyList(),
) {
    val tokens: List<String> by lazy { Normalisation.tokens(texte) }
}

@Serializable
data class ReglagesChronologie(
    /** Deux morceaux séparés de plus que cela appartiennent à deux tours de parole. */
    val ecartTourMs: Long = 1_500,
    /** Les morceaux plus anciens sont oubliés. */
    val dureeHistoriqueMs: Long = 10 * 60_000,
    val morceauxMax: Int = 200,
    /** Nombre de ses derniers morceaux retenus pour son volume de référence, par micro. */
    val volumesElleRetenus: Int = 20,
)

/**
 * Un tour de parole : des morceaux consécutifs d'une même voix, sans autre voix entre eux.
 * C'est sur le tour qu'on décide si c'est elle (§ 2.6 de la proposition) : « le truc… »
 * est trop court pour une empreinte fiable, mais il suit souvent un morceau plus long.
 */
class Tour(
    val morceaux: List<MorceauEntendu>,
    val voix: Voix,
    /** Vrai si le locuteur a changé au début de ce tour ; null si on ne sait pas. */
    val changementAuDebut: Boolean?,
) {
    val debutMs: Long get() = morceaux.first().debutMs
    val finMs: Long get() = morceaux.last().finMs
    val micro: IdMicro get() = morceaux.last().micro
    val texte: String get() = morceaux.joinToString(" ") { it.texte.trim() }.trim()
    val tokens: List<String> get() = morceaux.flatMap { it.tokens }
    val mots: List<MotReconnu> get() = morceaux.flatMap { it.mots }

    /** Volume moyen pondéré par la durée des morceaux. */
    val volumeDb: Float?
        get() {
            val mesures = morceaux.filter { it.volumeDb != null }
            if (mesures.isEmpty()) return null
            val duree = mesures.sumOf { (it.finMs - it.debutMs).coerceAtLeast(1) }
            return (mesures.sumOf { it.volumeDb!!.toDouble() * (it.finMs - it.debutMs).coerceAtLeast(1) } / duree).toFloat()
        }
}

/**
 * Historique glissant de ce qui a été entendu, regroupé en tours de parole.
 * Il sert au contexte du LLM, au score « adressée à elle » et au mode prudent.
 */
class ChronologieVoix(
    private val reglages: ReglagesChronologie = ReglagesChronologie(),
    private val reglagesVoix: ReglagesVoix = ReglagesVoix(),
) {
    private val morceaux = ArrayDeque<MorceauEntendu>()
    private val volumesElle = mutableMapOf<IdMicro, ArrayDeque<Float>>()
    private var toursCache: List<Tour>? = null

    fun ajouter(m: MorceauEntendu) {
        morceaux.addLast(m)
        while (morceaux.size > reglages.morceauxMax ||
            (morceaux.isNotEmpty() && m.finMs - morceaux.first().finMs > reglages.dureeHistoriqueMs)
        ) {
            morceaux.removeFirst()
        }
        if (m.voix == Voix.ELLE && m.volumeDb != null) {
            val liste = volumesElle.getOrPut(m.micro) { ArrayDeque() }
            liste.addLast(m.volumeDb)
            while (liste.size > reglages.volumesElleRetenus) liste.removeFirst()
        }
        toursCache = null
    }

    fun morceaux(): List<MorceauEntendu> = morceaux.toList()

    fun dernierTour(): Tour? = tours().lastOrNull()

    /** Médiane du volume de ses derniers morceaux sur ce micro, ou null si on ne l'a pas encore entendue. */
    fun volumeReferenceElle(micro: IdMicro): Float? {
        val liste = volumesElle[micro]?.sorted() ?: return null
        if (liste.isEmpty()) return null
        val milieu = liste.size / 2
        return if (liste.size % 2 == 1) liste[milieu] else (liste[milieu - 1] + liste[milieu]) / 2
    }

    fun tours(): List<Tour> {
        toursCache?.let { return it }
        val resultat = mutableListOf<Tour>()
        var courant = mutableListOf<MorceauEntendu>()
        var voixCourante = Voix.INCONNUE
        var changement: Boolean? = null

        fun clore() {
            if (courant.isNotEmpty()) resultat += Tour(courant, voixCourante, changement)
        }

        for (m in morceaux) {
            val dernier = courant.lastOrNull()
            val changeDeLocuteur = m.ressemblancePrecedent?.let { it < reglagesVoix.seuilChangementLocuteur }
            val continuer = dernier != null &&
                m.debutMs - dernier.finMs <= reglages.ecartTourMs &&
                changeDeLocuteur != true &&
                compatibles(voixCourante, m.voix)
            if (continuer) {
                courant += m
                voixCourante = fusionner(voixCourante, m.voix)
            } else {
                clore()
                val precedent = resultat.lastOrNull()
                changement = changeDeLocuteur ?: precedent?.let { p ->
                    if (p.voix.estDecidee() && m.voix.estDecidee()) p.voix != m.voix else null
                }
                courant = mutableListOf(m)
                voixCourante = m.voix
            }
        }
        clore()
        return resultat.also { toursCache = it }
    }

    private fun Voix.estDecidee() = this == Voix.ELLE || this == Voix.AUTRE

    private fun compatibles(tour: Voix, morceau: Voix): Boolean = when (morceau) {
        Voix.ELLE -> tour == Voix.ELLE || tour == Voix.INDECIS
        Voix.AUTRE -> tour == Voix.AUTRE || tour == Voix.INDECIS
        Voix.INDECIS -> tour != Voix.INCONNUE
        Voix.INCONNUE -> tour == Voix.INCONNUE
    }

    private fun fusionner(tour: Voix, morceau: Voix): Voix =
        if (tour == Voix.INDECIS && morceau.estDecidee()) morceau else tour
}
