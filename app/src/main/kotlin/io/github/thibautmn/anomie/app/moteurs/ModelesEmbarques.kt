package io.github.thibautmn.anomie.app.moteurs

import android.content.Context
import java.io.File
import java.io.IOException

/**
 * Modèles embarqués dans l'APK (option de compilation `-PembarquerModeles`) : copiés une fois
 * dans `files/modeles/`, où les moteurs les lisent comme ceux poussés par adb (Vosk demande
 * un vrai dossier). Un fichier déjà présent n'est pas recopié.
 */
object ModelesEmbarques {
    private const val RACINE = "modeles"

    /** Rend le nombre de fichiers copiés (0 si rien n'est embarqué ou si tout est déjà là). */
    fun installer(context: Context, destination: File): Int = copier(context, RACINE, destination)

    private fun copier(context: Context, chemin: String, destination: File): Int {
        val enfants = try {
            context.assets.list(chemin).orEmpty()
        } catch (_: IOException) {
            emptyArray()
        }
        if (enfants.isEmpty()) {
            if (chemin == RACINE) return 0
            if (destination.exists()) return 0
            destination.parentFile?.mkdirs()
            val partiel = File(destination.path + ".partiel")
            context.assets.open(chemin).use { entree -> partiel.outputStream().use { entree.copyTo(it) } }
            check(partiel.renameTo(destination)) { "Impossible de placer ${destination.name}" }
            return 1
        }
        destination.mkdirs()
        return enfants.sumOf { copier(context, "$chemin/$it", File(destination, it)) }
    }
}
