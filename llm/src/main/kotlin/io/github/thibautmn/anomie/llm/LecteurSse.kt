package io.github.thibautmn.anomie.llm

/**
 * Lecture des Server-Sent Events ligne par ligne (une vingtaine de lignes plutôt
 * qu'`okhttp-sse`, pour dater chaque événement au plus près de sa réception).
 *
 * Un événement se termine par une ligne vide ; ses lignes `data:` sont jointes par
 * des retours à la ligne. Les commentaires (`:`) et les autres champs sont ignorés.
 */
class LecteurSse {
    private val donnees = StringBuilder()
    private var enCours = false

    /** Rend les données d'un événement terminé par cette ligne, ou null. */
    fun ligne(brute: String): String? {
        val ligne = brute.removeSuffix("\r")
        if (ligne.isEmpty()) return vider()
        if (ligne.startsWith(":")) return null
        val deuxPoints = ligne.indexOf(':')
        val champ = if (deuxPoints < 0) ligne else ligne.substring(0, deuxPoints)
        if (champ != "data") return null
        var valeur = if (deuxPoints < 0) "" else ligne.substring(deuxPoints + 1)
        if (valeur.startsWith(" ")) valeur = valeur.substring(1)
        if (enCours) donnees.append('\n')
        donnees.append(valeur)
        enCours = true
        return null
    }

    /** Fin du flux : un dernier événement non suivi d'une ligne vide. */
    fun terminer(): String? = vider()

    private fun vider(): String? {
        if (!enCours) return null
        val resultat = donnees.toString()
        donnees.clear()
        enCours = false
        return resultat
    }
}
