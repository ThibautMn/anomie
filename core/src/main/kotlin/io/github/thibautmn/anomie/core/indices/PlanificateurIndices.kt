package io.github.thibautmn.anomie.core.indices

import io.github.thibautmn.anomie.core.prediction.Candidat
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Les trois étapes orthophoniques, pour un candidat. */
@Serializable
enum class TypeEtape {
    @SerialName("debut") DEBUT,
    @SerialName("sens") SENS,
    @SerialName("mot") MOT,
}

/** Un indice à donner. [candidat] est null pour un début reçu avant le reste du candidat. */
data class Etape(val index: Int, val type: TypeEtape, val debut: String, val candidat: Candidat?)

sealed interface Decision {
    data class Prononcer(val etape: Etape) : Decision

    /** Le candidat nécessaire n'est pas encore arrivé : rappeler [PlanificateurIndices.reprendre] à chaque nouveauté. */
    data object Attendre : Decision

    data object Fin : Decision
}

/**
 * Ordre des indices (§ 5 de la spécification) :
 * - pour chaque candidat : début du mot, puis indice de sens, puis mot entier ; « oui »
 *   après le début ou le sens fait passer directement au mot entier ;
 * - un seul début à la fois ; le début du premier candidat est donné dès sa réception ;
 * - les candidats qui ont un début déjà donné sautent l'étape du début, et passent avant
 *   les autres : les candidats sont ainsi regroupés par début commun ;
 * - « non » après un début écarte tout le groupe de ce début ; « non » après le sens ou
 *   le mot écarte seulement ce candidat ;
 * - le silence fait passer à l'étape suivante ; après [candidatsSansReactionMax] candidats
 *   sans aucune réaction, on s'arrête (elle n'est peut-être plus là).
 */
class PlanificateurIndices(
    private val candidatsMax: Int = 5,
    private val candidatsSansReactionMax: Int = 2,
) {
    private sealed interface Suite {
        data class EtapeDe(val index: Int, val type: TypeEtape) : Suite
        data object Choisir : Suite
    }

    private val debuts = sortedMapOf<Int, String>()
    private val candidats = sortedMapOf<Int, Candidat>()
    private val invalides = mutableSetOf<Int>()
    private val traites = mutableSetOf<Int>()
    private val debutsDonnes = mutableListOf<String>()
    private val debutsRejetes = mutableSetOf<String>()
    private var fluxTermine = false
    private var sansReaction = 0
    private var suite: Suite = Suite.Choisir

    var etapeCourante: Etape? = null
        private set

    fun debutRecu(index: Int, debut: String) {
        if (index < candidatsMax) debuts.putIfAbsent(index, debut)
    }

    fun candidatRecu(index: Int, candidat: Candidat) {
        if (index >= candidatsMax) return
        candidats[index] = candidat
        debuts.putIfAbsent(index, candidat.debut)
    }

    fun candidatInvalide(index: Int) {
        invalides += index
    }

    fun terminerFlux() {
        fluxTermine = true
    }

    fun candidatsRecus(): List<Candidat> = candidats.values.toList()

    fun debutsDonnes(): List<String> = debutsDonnes.toList()

    fun demarrer(): Decision {
        suite = Suite.Choisir
        return evaluer()
    }

    /** Elle n'a pas réagi dans la fenêtre d'écoute. */
    fun apresSilence(): Decision {
        val e = etapeCourante ?: return evaluer()
        suite = when (e.type) {
            TypeEtape.DEBUT -> Suite.EtapeDe(e.index, TypeEtape.SENS)
            TypeEtape.SENS -> Suite.EtapeDe(e.index, TypeEtape.MOT)
            TypeEtape.MOT -> {
                traites += e.index
                if (++sansReaction >= candidatsSansReactionMax) return Decision.Fin.also { etapeCourante = null }
                Suite.Choisir
            }
        }
        return evaluer()
    }

    /**
     * Elle a dit oui après un début ou un indice de sens : on lui donne tout de suite le mot
     * entier (décision du 2026-12-20 : après « voi… », oui → « voiture », sans l'indice de sens).
     * « Oui » ne valide pas encore : l'indice de sens est souvent une question (« C'est pour
     * conduire ? »), et le début peut être celui d'un autre mot. Après le mot entier, c'est la
     * machine qui valide.
     */
    fun apresOui(): Decision {
        sansReaction = 0
        val e = etapeCourante ?: return evaluer()
        suite = when (e.type) {
            TypeEtape.DEBUT, TypeEtape.SENS -> Suite.EtapeDe(e.index, TypeEtape.MOT)
            TypeEtape.MOT -> {
                traites += e.index
                Suite.Choisir
            }
        }
        return evaluer()
    }

    /** Elle a dit non, ou appuyé sur Non. */
    fun apresNon(): Decision {
        val e = etapeCourante ?: return evaluer()
        sansReaction = 0
        if (e.type == TypeEtape.DEBUT) {
            val rejete = normaliserDebut(e.debut)
            debutsRejetes += rejete
            debuts.filterValues { normaliserDebut(it) == rejete }.keys.forEach { traites += it }
        }
        traites += e.index
        suite = Suite.Choisir
        return evaluer()
    }

    /** Nouveau candidat ou fin du flux pendant une attente. */
    fun reprendre(): Decision = evaluer()

    private fun evaluer(): Decision {
        val s = suite
        if (s is Suite.EtapeDe) {
            val candidat = candidats[s.index]
            when {
                candidat != null -> return prononcer(Etape(s.index, s.type, candidat.debut, candidat))
                s.index in invalides || fluxTermine -> {
                    traites += s.index
                    suite = Suite.Choisir
                }
                else -> return Decision.Attendre
            }
        }
        return choisir()
    }

    private fun choisir(): Decision {
        // Flux terminé : un candidat resté incomplet ne sera jamais proposé.
        val disponibles = debuts.keys.filter { it !in traites && it !in invalides }
            .filter { normaliserDebut(debuts.getValue(it)) !in debutsRejetes }
            .filter { !fluxTermine || it in candidats }
        // Un candidat dont le début a déjà été donné passe en premier, sans redonner son début.
        val memeDebut = disponibles.firstOrNull { normaliserDebut(debuts.getValue(it)) in debutsDonnes }
        if (memeDebut != null) {
            suite = Suite.EtapeDe(memeDebut, TypeEtape.SENS)
            return evaluer()
        }
        val suivant = disponibles.firstOrNull()
        if (suivant != null) return prononcer(Etape(suivant, TypeEtape.DEBUT, debuts.getValue(suivant), candidats[suivant]))
        val toutRecu = fluxTermine || (0 until candidatsMax).all { it in traites || it in invalides }
        if (toutRecu) {
            etapeCourante = null
            return Decision.Fin
        }
        suite = Suite.Choisir
        return Decision.Attendre
    }

    private fun prononcer(etape: Etape): Decision {
        etapeCourante = etape
        suite = Suite.Choisir
        if (etape.type == TypeEtape.DEBUT) debutsDonnes += normaliserDebut(etape.debut)
        return Decision.Prononcer(etape)
    }

    companion object {
        /** « Ma… », « ma », « MA » : le même début. Les accents comptent (« ché » n'est pas « che »). */
        fun normaliserDebut(debut: String): String = debut.trim().trimEnd('…', '.', '-', '?', '!', ' ').lowercase()
    }
}
