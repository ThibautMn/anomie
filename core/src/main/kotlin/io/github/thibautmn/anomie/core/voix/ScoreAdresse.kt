package io.github.thibautmn.anomie.core.voix

import kotlinx.serialization.Serializable
import kotlin.math.max
import kotlin.math.min

@Serializable
data class ReglagesAdresse(
    /** N : une autre voix est « en conversation » si elle alterne avec elle à moins de N ms. */
    val alternanceMs: Long = 10_000,
    /** M : une voix qui parle plus longtemps que cela sans qu'elle intervienne est un bruit de fond. */
    val monologueMaxMs: Long = 30_000,
    /** Écart de volume, sous sa voix, au-delà duquel une voix compte comme lointaine. */
    val plageVolumeDb: Float = 15f,
    /**
     * Avec le seuil du contexte à 0,65 ([io.github.thibautmn.anomie.core.prompt.ReglagesPrompt.seuilContexte]),
     * l'alternance est nécessaire mais pas suffisante : une télé lointaine qui parle juste
     * avant elle (0,6) reste dehors, un proche qui alterne à son volume (1,0) entre.
     */
    val poidsAlternance: Double = 0.6,
    val poidsVolume: Double = 0.4,
    /** Plafond du score d'une voix de fond (monologue) : 0 = exclue du contexte. */
    val plafondMonologue: Double = 0.0,
    /** Son volume de référence tant qu'on ne l'a pas mesuré (null = inconnu). */
    val volumeElleParDefautDb: Float? = null,
    /** Volume relatif (0 à 1) à partir duquel une autre voix est « proche » : présente dans la conversation. */
    val volumeRelatifVoixProche: Double = 0.5,
)

/**
 * Score « adressée à elle » d'un tour de parole, entre 0 et 1 :
 * - alternance avec elle (critère principal) ;
 * - volume relatif au sien (critère moyen) ;
 * - la musique (critère faible) viendra après la Phase 4.
 *
 * Ses propres tours valent 1. Sans son empreinte (voix inconnue ou indécise),
 * l'alternance se lit sur les changements de locuteur repérés par l'empreinte.
 */
object ScoreAdresse {

    fun calculer(tour: Tour, tours: List<Tour>, volumeElleDb: Float?, reglages: ReglagesAdresse): Double {
        if (tour.voix == Voix.ELLE) return 1.0
        val index = tours.indexOf(tour)
        require(index >= 0) { "Le tour doit appartenir à la liste" }

        val alternance = if (alterne(index, tours, reglages)) 1.0 else 0.0
        val volume = volumeRelatif(tour.volumeDb, volumeElleDb ?: reglages.volumeElleParDefautDb, reglages) ?: 0.5
        val score = reglages.poidsAlternance * alternance + reglages.poidsVolume * volume
        return if (enMonologue(index, tours, reglages)) min(score, reglages.plafondMonologue) else score
    }

    /**
     * Volume d'une voix comparé au sien, entre 0 (lointaine : au moins [ReglagesAdresse.plageVolumeDb]
     * sous sa voix) et 1 (aussi forte qu'elle ou plus). Null si l'un des volumes est inconnu.
     */
    fun volumeRelatif(volumeDb: Float?, volumeElleDb: Float?, reglages: ReglagesAdresse): Double? {
        if (volumeDb == null || volumeElleDb == null) return null
        val plage = reglages.plageVolumeDb.toDouble()
        return ((volumeDb - (volumeElleDb - plage)) / plage).coerceIn(0.0, 1.0)
    }

    private fun ecart(a: Tour, b: Tour): Long = max(0, max(a.debutMs, b.debutMs) - min(a.finMs, b.finMs))

    private fun alterne(index: Int, tours: List<Tour>, reglages: ReglagesAdresse): Boolean {
        val tour = tours[index]
        if (tour.voix == Voix.AUTRE) {
            // Une autre voix est en conversation si elle a parlé peu avant ou peu après.
            return tours.any { it.voix == Voix.ELLE && ecart(it, tour) <= reglages.alternanceMs }
        }
        // Voix inconnue ou indécise : changement de locuteur avec le tour voisin.
        val avant = tours.getOrNull(index - 1)
        val apres = tours.getOrNull(index + 1)
        val alterneAvant = avant != null && tour.changementAuDebut == true && ecart(avant, tour) <= reglages.alternanceMs
        val alterneApres = apres != null && apres.changementAuDebut == true && ecart(tour, apres) <= reglages.alternanceMs
        return alterneAvant || alterneApres
    }

    /** Vrai si ce tour fait partie d'une longue suite sans elle (ou sans changement de locuteur). */
    private fun enMonologue(index: Int, tours: List<Tour>, reglages: ReglagesAdresse): Boolean {
        val tour = tours[index]
        fun memeSuite(precedent: Tour, suivant: Tour): Boolean = if (tour.voix == Voix.AUTRE) {
            precedent.voix != Voix.ELLE && suivant.voix != Voix.ELLE
        } else {
            suivant.changementAuDebut != true && suivant.voix != Voix.ELLE
        }

        var premier = index
        while (premier > 0 && memeSuite(tours[premier - 1], tours[premier])) premier--
        var dernier = index
        while (dernier < tours.lastIndex && memeSuite(tours[dernier], tours[dernier + 1])) dernier++
        return tours[dernier].finMs - tours[premier].debutMs > reglages.monologueMaxMs
    }
}
