package io.github.thibautmn.anomie.app.reglages

import io.github.thibautmn.anomie.app.audio.Dossiers
import io.github.thibautmn.anomie.app.moteurs.ReglagesSilero
import io.github.thibautmn.anomie.core.conversation.Reglages
import io.github.thibautmn.anomie.core.evenements.CodecJsonl
import io.github.thibautmn.anomie.core.prompt.Proche
import io.github.thibautmn.anomie.core.texte.ComparaisonMots
import kotlinx.serialization.Serializable
import java.io.File

/**
 * Réglages propres à l'application (moteurs, synthèse, enregistrement), à côté des seuils de
 * `:core` ([Reglages]). Phase 3 : de simples fichiers JSON partiels, poussés par adb ; les
 * champs absents gardent leur valeur par défaut. L'écran protégé viendra en Phase 5.
 */
@Serializable
data class ReglagesAppli(
    /** Moteur de reconnaissance : « vosk » (principal) ou « kroko » (alternative rapide). */
    val moteur: String = "vosk",
    val modeleEmpreinte: String = "3dspeaker_speech_campplus_sv_en_voxceleb_16k",
    /**
     * Empreinte qui vaut « elle » : fichiers `empreintes/<qui>-<micro>-<modèle>.json`.
     * « dev » pendant les essais du développeur ; sans fichier, mode prudent.
     */
    val empreinte: String = "elle",
    /** VOICE_RECOGNITION (sans gain automatique, mesurée en Phase 2), UNPROCESSED ou MIC. */
    val sourceMicro: String = "VOICE_RECOGNITION",
    /** Écouteur filaire ou USB branché : il devient le micro. */
    val prefererEcouteur: Boolean = true,
    val silero: ReglagesSilero = ReglagesSilero(),
    /** Moteur de synthèse visé (Google), sinon celui du téléphone. */
    val moteurSynthese: String? = "com.google.android.tts",
    /** Nom de la voix ; null : la meilleure voix française hors ligne installée. */
    val voix: String? = null,
    /** Débit de la synthèse (1 = normal) : plutôt lent pour elle. */
    val debitSynthese: Float = 0.9f,
    /** Le volume de la sortie est remonté à ce pourcentage du maximum avant chaque indice, s'il est plus bas. */
    val volumeMinPourcent: Int = 80,
    /** Enregistrement de l'audio des morceaux (jeu de test avec sa voix, avec son accord) : désactivé. */
    val enregistrement: Boolean = false,
    /** Le mot affiché en grand allume l'écran ce temps-là. */
    val ecranAllumeMs: Long = 15_000,
    /** Relevé de la batterie et du temps de calcul (fichier TSV à côté du journal). */
    val releveBatterieMs: Long = 60_000,
)

/** Un proche, tel qu'écrit dans `proches/proches.json` ; la photo est un fichier du même dossier. */
@Serializable
data class ProcheFichier(val prenom: String, val lien: String, val photo: String? = null)

/** Ce que l'application lit au démarrage du service. */
class Configuration(
    val reglages: Reglages,
    val appli: ReglagesAppli,
    val proches: List<ProcheFichier>,
    private val dossierProches: File,
    /** Erreurs de lecture (fichier illisible : valeurs par défaut gardées), écrites dans le journal. */
    val erreurs: List<String>,
) {
    val prochesPrompt: List<Proche> get() = proches.map { Proche(it.prenom, it.lien) }

    /** La photo du proche dont le prénom correspond au mot affiché (comparaison tolérante). */
    fun photoPour(mot: String): File? {
        val p = proches.firstOrNull { ComparaisonMots.proches(mot, it.prenom) || ComparaisonMots.chercher(listOf(mot), it.prenom) != null }
        return p?.photo?.let { File(dossierProches, it) }?.takeIf { it.isFile }
    }

    companion object {
        const val FICHIER_REGLAGES = "reglages.json"
        const val FICHIER_APPLI = "appli.json"
        const val FICHIER_PROCHES = "proches.json"

        fun lire(dossiers: Dossiers): Configuration {
            val erreurs = mutableListOf<String>()
            fun <T> lireFichier(f: File, defaut: T, lecture: (String) -> T): T {
                if (!f.isFile) return defaut
                return try {
                    lecture(f.readText())
                } catch (e: Exception) {
                    erreurs += "${f.name} illisible, valeurs par défaut : ${e.message}"
                    defaut
                }
            }
            val reglages = lireFichier(File(dossiers.racine, FICHIER_REGLAGES), Reglages()) { Reglages.depuisJson(it) }
            val appli = lireFichier(File(dossiers.racine, FICHIER_APPLI), ReglagesAppli()) {
                CodecJsonl.json.decodeFromString(ReglagesAppli.serializer(), it)
            }
            val proches = lireFichier(File(dossiers.proches, FICHIER_PROCHES), emptyList()) {
                CodecJsonl.json.decodeFromString(kotlinx.serialization.builtins.ListSerializer(ProcheFichier.serializer()), it)
            }
            return Configuration(reglages, appli, proches, dossiers.proches, erreurs)
        }
    }
}
