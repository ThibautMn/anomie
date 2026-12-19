package io.github.thibautmn.anomie.core.prediction

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive

/** Un pas dans un document JSON : clé d'objet ou position dans un tableau. */
sealed interface Segment {
    data class Cle(val nom: String) : Segment
    data class Index(val position: Int) : Segment
}

/** Ce que voit le lecteur au fil du texte ; `chemin` mène à l'élément concerné. */
sealed interface EvenementJson {
    val chemin: List<Segment>

    data class ObjetDebut(override val chemin: List<Segment>) : EvenementJson
    data class ObjetFin(override val chemin: List<Segment>) : EvenementJson
    data class TableauDebut(override val chemin: List<Segment>) : EvenementJson
    data class TableauFin(override val chemin: List<Segment>) : EvenementJson
    data class Valeur(override val chemin: List<Segment>, val valeur: JsonPrimitive) : EvenementJson
}

class ErreurJson(message: String) : Exception(message)

/**
 * Lecteur JSON incrémental et strict : on lui donne le texte morceau par morceau
 * (fragments du flux SSE), il signale chaque valeur dès qu'elle est complète.
 * C'est ce qui permet de prononcer le `debut` du premier candidat sans attendre la suite.
 *
 * Seule tolérance : une clôture Markdown (```json … ```) autour du document,
 * que certains modèles ajoutent malgré la consigne. Tout autre texte avant ou après
 * le document est une erreur.
 */
class LecteurJsonIncremental(private val surEvenement: (EvenementJson) -> Unit) {

    private enum class Attente { CLE_OU_FIN, CLE, DEUX_POINTS, VALEUR, VALEUR_OU_FIN, VIRGULE_OU_FIN }

    private class Conteneur(val estObjet: Boolean, val chemin: List<Segment>) {
        var attente = if (estObjet) Attente.CLE_OU_FIN else Attente.VALEUR_OU_FIN
        var index = 0
        var cle: String? = null
    }

    private enum class Phase { AVANT, CLOTURE_AVANT, DANS, APRES }

    private var phase = Phase.AVANT
    private val pile = ArrayDeque<Conteneur>()

    private var dansChaine = false
    private var echappement = false
    private var unicode: StringBuilder? = null
    private val chaine = StringBuilder()
    private val litteral = StringBuilder()

    /** Vrai quand le document racine est refermé. */
    var termine = false
        private set

    fun ajouter(texte: String) {
        for (c in texte) traiter(c)
    }

    /** Fin du flux : vérifie que le document est complet. */
    fun terminer() {
        if (litteral.isNotEmpty()) finirLitteral()
        if (!termine) throw ErreurJson("JSON incomplet")
    }

    private fun traiter(c: Char) {
        when (phase) {
            Phase.AVANT -> when {
                c.isWhitespace() -> Unit
                c == '`' -> phase = Phase.CLOTURE_AVANT
                c == '{' || c == '[' -> { phase = Phase.DANS; ouvrir(c == '{', emptyList()) }
                else -> throw ErreurJson("Texte avant le JSON : '$c'")
            }
            // ```json : on saute les accents graves et le nom du langage jusqu'au retour à la ligne.
            Phase.CLOTURE_AVANT -> when {
                c == '\n' -> phase = Phase.AVANT
                c == '{' || c == '[' -> { phase = Phase.DANS; ouvrir(c == '{', emptyList()) }
                c == '`' || c.isLetter() || c == ' ' || c == '\r' -> Unit
                else -> throw ErreurJson("Clôture Markdown invalide : '$c'")
            }
            Phase.DANS -> traiterDans(c)
            Phase.APRES -> if (!c.isWhitespace() && c != '`') throw ErreurJson("Texte après le JSON : '$c'")
        }
    }

    private fun traiterDans(c: Char) {
        if (dansChaine) {
            traiterChaine(c)
            return
        }
        if (litteral.isNotEmpty()) {
            if (c.isLetterOrDigit() || c == '.' || c == '-' || c == '+') {
                litteral.append(c)
                return
            }
            finirLitteral()
        }
        if (c.isWhitespace()) return
        val haut = pile.lastOrNull() ?: throw ErreurJson("Caractère après la fin du JSON : '$c'")
        when (haut.attente) {
            Attente.CLE_OU_FIN, Attente.CLE -> when {
                c == '"' -> dansChaine = true
                c == '}' && haut.attente == Attente.CLE_OU_FIN -> fermer(estObjet = true)
                else -> throw ErreurJson("Clé attendue, trouvé '$c'")
            }
            Attente.DEUX_POINTS ->
                if (c == ':') haut.attente = Attente.VALEUR else throw ErreurJson("':' attendu, trouvé '$c'")
            Attente.VALEUR, Attente.VALEUR_OU_FIN -> when {
                c == ']' && haut.attente == Attente.VALEUR_OU_FIN -> fermer(estObjet = false)
                c == '"' -> dansChaine = true
                c == '{' || c == '[' -> ouvrir(c == '{', cheminValeur(haut))
                c == '-' || c.isDigit() || c.isLetter() -> litteral.append(c)
                else -> throw ErreurJson("Valeur attendue, trouvé '$c'")
            }
            Attente.VIRGULE_OU_FIN -> when {
                c == ',' -> haut.attente = if (haut.estObjet) Attente.CLE else Attente.VALEUR
                c == '}' && haut.estObjet -> fermer(estObjet = true)
                c == ']' && !haut.estObjet -> fermer(estObjet = false)
                else -> throw ErreurJson("',' ou fin attendue, trouvé '$c'")
            }
        }
    }

    private fun traiterChaine(c: Char) {
        val u = unicode
        when {
            u != null -> {
                if (!c.isLetterOrDigit()) throw ErreurJson("Échappement \\u invalide")
                u.append(c)
                if (u.length == 4) {
                    chaine.append(u.toString().toIntOrNull(16)?.toChar() ?: throw ErreurJson("Échappement \\u invalide"))
                    unicode = null
                }
            }
            echappement -> {
                echappement = false
                when (c) {
                    '"', '\\', '/' -> chaine.append(c)
                    'b' -> chaine.append('\b')
                    'f' -> chaine.append('\u000C')
                    'n' -> chaine.append('\n')
                    'r' -> chaine.append('\r')
                    't' -> chaine.append('\t')
                    'u' -> unicode = StringBuilder()
                    else -> throw ErreurJson("Échappement inconnu : \\$c")
                }
            }
            c == '\\' -> echappement = true
            c == '"' -> {
                dansChaine = false
                val texte = chaine.toString()
                chaine.clear()
                finirChaine(texte)
            }
            c < ' ' -> throw ErreurJson("Caractère de contrôle dans une chaîne")
            else -> chaine.append(c)
        }
    }

    private fun finirChaine(texte: String) {
        val haut = pile.last()
        if (haut.attente == Attente.CLE_OU_FIN || haut.attente == Attente.CLE) {
            haut.cle = texte
            haut.attente = Attente.DEUX_POINTS
        } else {
            valeur(haut, JsonPrimitive(texte))
        }
    }

    private fun finirLitteral() {
        val texte = litteral.toString()
        litteral.clear()
        val primitive = when {
            texte == "true" -> JsonPrimitive(true)
            texte == "false" -> JsonPrimitive(false)
            texte == "null" -> JsonNull
            nombre.matches(texte) -> JsonPrimitive(texte.toLongOrNull() ?: texte.toDouble())
            else -> throw ErreurJson("Valeur invalide : '$texte'")
        }
        valeur(pile.last(), primitive)
    }

    private fun valeur(haut: Conteneur, v: JsonPrimitive) {
        surEvenement(EvenementJson.Valeur(cheminValeur(haut), v))
        avancer(haut)
    }

    private fun cheminValeur(haut: Conteneur): List<Segment> =
        haut.chemin + if (haut.estObjet) Segment.Cle(haut.cle!!) else Segment.Index(haut.index)

    private fun avancer(haut: Conteneur) {
        if (!haut.estObjet) haut.index++
        haut.attente = Attente.VIRGULE_OU_FIN
    }

    private fun ouvrir(estObjet: Boolean, chemin: List<Segment>) {
        pile.addLast(Conteneur(estObjet, chemin))
        surEvenement(if (estObjet) EvenementJson.ObjetDebut(chemin) else EvenementJson.TableauDebut(chemin))
    }

    private fun fermer(estObjet: Boolean) {
        val ferme = pile.removeLast()
        surEvenement(if (estObjet) EvenementJson.ObjetFin(ferme.chemin) else EvenementJson.TableauFin(ferme.chemin))
        val parent = pile.lastOrNull()
        if (parent == null) {
            termine = true
            phase = Phase.APRES
        } else {
            avancer(parent)
        }
    }

    private companion object {
        val nombre = Regex("-?(0|[1-9]\\d*)(\\.\\d+)?([eE][+-]?\\d+)?")
    }
}
