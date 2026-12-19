package io.github.thibautmn.anomie.core.prediction

import io.github.thibautmn.anomie.core.texte.Normalisation
import kotlinx.serialization.json.JsonPrimitive

/**
 * Lit la réponse du LLM au fil du flux et la valide strictement :
 * `{"candidats":[{"mot","debut","indice_sens","variantes":[…]}, …]}`, 3 à 5 candidats,
 * champs exacts, chaînes non vides.
 *
 * Il signale, dans l'ordre :
 * - chaque `debut` dès qu'il est complet (le premier est prononcé tout de suite) ;
 * - chaque candidat complet, valide ou non ;
 * - une erreur de syntaxe, qui arrête la lecture.
 * [terminer] rend le verdict final sur l'ensemble.
 */
class LecteurCandidatsFlux(private val reglages: ReglagesPrediction = ReglagesPrediction()) {

    sealed interface Signal {
        data class DebutRecu(val index: Int, val debut: String) : Signal
        data class CandidatRecu(val index: Int, val candidat: Candidat) : Signal
        data class CandidatInvalide(val index: Int, val raison: String) : Signal
        data class FluxInvalide(val raison: String) : Signal
    }

    sealed interface Resultat {
        val candidatsValides: List<Candidat>

        data class Valide(override val candidatsValides: List<Candidat>) : Resultat
        data class Invalide(val raison: String, override val candidatsValides: List<Candidat>) : Resultat
    }

    private class EnCours {
        val champs = mutableMapOf<String, String>()
        var variantes: MutableList<String>? = null
        val erreurs = mutableListOf<String>()
    }

    private val brut = StringBuilder()
    private val signaux = mutableListOf<Signal>()
    private val valides = mutableListOf<Candidat>()
    private val raisonsInvalides = mutableListOf<String>()
    private val erreursRacine = mutableListOf<String>()
    private var enCours: EnCours? = null
    private var nombreCandidats = 0
    private var listeVue = false
    private var erreurSyntaxe: String? = null

    private val lecteur = LecteurJsonIncremental(::surEvenement)

    /** Tout le texte reçu, pour le journal. */
    val texteBrut: String get() = brut.toString()

    fun ajouter(delta: String): List<Signal> {
        brut.append(delta)
        if (erreurSyntaxe != null) return emptyList()
        try {
            lecteur.ajouter(delta)
        } catch (e: ErreurJson) {
            erreurSyntaxe = e.message
            signaux += Signal.FluxInvalide(e.message ?: "JSON invalide")
        }
        return signaux.toList().also { signaux.clear() }
    }

    fun terminer(): Resultat {
        if (erreurSyntaxe == null) {
            try {
                lecteur.terminer()
            } catch (e: ErreurJson) {
                erreurSyntaxe = e.message
            }
        }
        val raison = when {
            erreurSyntaxe != null -> erreurSyntaxe
            erreursRacine.isNotEmpty() -> erreursRacine.first()
            !listeVue -> "Champ « candidats » absent"
            raisonsInvalides.isNotEmpty() -> raisonsInvalides.first()
            nombreCandidats !in reglages.candidatsMin..reglages.candidatsMax ->
                "$nombreCandidats candidats (attendu ${reglages.candidatsMin} à ${reglages.candidatsMax})"
            else -> null
        }
        return if (raison == null) Resultat.Valide(valides.toList()) else Resultat.Invalide(raison, valides.toList())
    }

    private fun surEvenement(e: EvenementJson) {
        val chemin = e.chemin
        when {
            chemin.isEmpty() -> if (e is EvenementJson.TableauDebut) erreursRacine += "La racine doit être un objet"
            chemin.size == 1 -> racine(e, chemin[0])
            chemin[0] != CANDIDATS -> Unit // déjà signalé comme clé inconnue
            chemin[1] !is Segment.Index -> Unit // « candidats » n'est pas un tableau : déjà signalé
            chemin.size == 2 -> candidat(e, (chemin[1] as Segment.Index).position)
            else -> champ(e, chemin, (chemin[1] as Segment.Index).position)
        }
    }

    private fun racine(e: EvenementJson, segment: Segment) {
        if (segment != CANDIDATS) {
            if (e !is EvenementJson.ObjetFin && e !is EvenementJson.TableauFin) erreursRacine += "Champ inconnu à la racine : $segment"
            return
        }
        when (e) {
            is EvenementJson.TableauDebut -> listeVue = true
            is EvenementJson.TableauFin -> Unit
            else -> if (e !is EvenementJson.ObjetFin) erreursRacine += "« candidats » doit être un tableau"
        }
    }

    private fun candidat(e: EvenementJson, index: Int) {
        when (e) {
            is EvenementJson.ObjetDebut -> enCours = EnCours()
            is EvenementJson.ObjetFin -> {
                nombreCandidats++
                val c = enCours ?: return
                enCours = null
                clore(index, c)
            }
            is EvenementJson.Valeur, is EvenementJson.TableauDebut -> {
                nombreCandidats++
                invalide(index, "Le candidat $index n'est pas un objet")
            }
            is EvenementJson.TableauFin -> Unit
        }
    }

    private fun champ(e: EvenementJson, chemin: List<Segment>, index: Int) {
        val c = enCours ?: return
        val nom = (chemin[2] as? Segment.Cle)?.nom ?: return
        if (chemin.size == 3) {
            when (e) {
                is EvenementJson.Valeur -> valeurChamp(c, nom, e.valeur, index)
                is EvenementJson.TableauDebut ->
                    if (nom == VARIANTES && c.variantes == null) c.variantes = mutableListOf() else c.erreurs += "« $nom » ne doit pas être un tableau"
                is EvenementJson.ObjetDebut -> c.erreurs += "« $nom » ne doit pas être un objet"
                else -> Unit
            }
        } else if (nom == VARIANTES && chemin.size == 4 && e is EvenementJson.Valeur) {
            if (e.valeur.isString && e.valeur.content.isNotBlank()) c.variantes?.add(e.valeur.content.trim())
            else c.erreurs += "Variante invalide"
        } else if (e is EvenementJson.ObjetDebut || e is EvenementJson.TableauDebut || (e is EvenementJson.Valeur && chemin.size > 4)) {
            c.erreurs += "Structure inattendue dans « $nom »"
        }
    }

    private fun valeurChamp(c: EnCours, nom: String, valeur: JsonPrimitive, index: Int) {
        if (nom !in CHAMPS_TEXTE) {
            c.erreurs += if (nom == VARIANTES) "« variantes » doit être un tableau" else "Champ inconnu : $nom"
            return
        }
        if (!valeur.isString) {
            c.erreurs += "« $nom » doit être une chaîne"
            return
        }
        if (nom in c.champs) {
            c.erreurs += "Champ en double : $nom"
            return
        }
        val texte = valeur.content.trim()
        c.champs[nom] = texte
        if (nom == DEBUT && texte.isNotEmpty() && texte.length <= reglages.longueurMaxDebut) {
            signaux += Signal.DebutRecu(index, texte)
        }
    }

    private fun clore(index: Int, c: EnCours) {
        val mot = c.champs[MOT].orEmpty()
        val debut = c.champs[DEBUT].orEmpty()
        val indice = c.champs[INDICE_SENS].orEmpty()
        val variantes = c.variantes
        val raison = c.erreurs.firstOrNull() ?: when {
            mot.isEmpty() -> "« mot » absent ou vide"
            debut.isEmpty() -> "« debut » absent ou vide"
            indice.isEmpty() -> "« indice_sens » absent ou vide"
            variantes == null -> "« variantes » absent"
            mot.length > reglages.longueurMaxMot -> "« mot » trop long"
            debut.length > reglages.longueurMaxDebut -> "« debut » trop long"
            indice.length > reglages.longueurMaxIndice -> "« indice_sens » trop long"
            variantes.size > reglages.variantesMax -> "Trop de variantes"
            valides.any { Normalisation.cle(it.mot) == Normalisation.cle(mot) } -> "Candidat en double : $mot"
            else -> null
        }
        if (raison != null) {
            invalide(index, raison)
        } else {
            val candidat = Candidat(mot, debut, indice, variantes!!.toList())
            valides += candidat
            signaux += Signal.CandidatRecu(index, candidat)
        }
    }

    private fun invalide(index: Int, raison: String) {
        raisonsInvalides += "Candidat $index : $raison"
        signaux += Signal.CandidatInvalide(index, raison)
    }

    private companion object {
        val CANDIDATS = Segment.Cle("candidats")
        const val MOT = "mot"
        const val DEBUT = "debut"
        const val INDICE_SENS = "indice_sens"
        const val VARIANTES = "variantes"
        val CHAMPS_TEXTE = setOf(MOT, DEBUT, INDICE_SENS)
    }
}
