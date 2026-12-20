package io.github.thibautmn.anomie.app.moteurs

import io.github.thibautmn.anomie.app.audio.Dossiers
import io.github.thibautmn.anomie.core.audio.FormatWav
import io.github.thibautmn.anomie.core.audio.IdMicro
import io.github.thibautmn.anomie.core.audio.MorceauAudio
import io.github.thibautmn.anomie.core.audio.TransitionParole
import io.github.thibautmn.anomie.core.protocole.EmpreinteMoyenne
import io.github.thibautmn.anomie.core.voix.ReferencesVoix
import io.github.thibautmn.anomie.core.voix.TriVoix
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.util.Locale

/**
 * Empreinte vocale du développeur, créée sur le téléphone à partir des enregistrements
 * « empreinte-pres-* » d'une séance. Format provisoire du labo (la Phase 4 la rangera dans Room).
 * Donnée biométrique : elle reste dans le dossier de l'application.
 */
@Serializable
data class EmpreinteEnregistree(val modele: String, val micro: String, val morceaux: Int, val vecteur: List<Float>)

class CreationEmpreinte(private val dossiers: Dossiers, private val log: (String) -> Unit) {
    private val json = Json { prettyPrint = false }

    fun morceaux(fichier: File, micro: IdMicro): List<MorceauAudio> {
        val e = FormatWav.decoder(fichier.readBytes(), fichier.name)
        val resultat = mutableListOf<MorceauAudio>()
        DetecteurSilero(File(dossiers.modeles, "silero_vad.onnx")).use { d ->
            TramesWav(e + ShortArray(12_800), micro).forEach { t ->
                d.analyser(t).filterIsInstance<TransitionParole.Fin>().forEach { resultat += it.morceau }
            }
        }
        return resultat
    }

    /** Crée l'empreinte depuis les `empreinte-pres-*.wav` de la séance, puis note chaque enregistrement de la séance. */
    fun creer(seance: File, micro: IdMicro): File {
        val sources = seance.listFiles().orEmpty().filter { it.name.startsWith("empreinte-pres") && it.extension == "wav" }.sorted()
        require(sources.isNotEmpty()) { "Aucun enregistrement empreinte-pres-* dans ${seance.name}" }
        val fichierModele = File(dossiers.modeles, CatalogueMoteurs.empreinteParDefaut + ".onnx")
        EmpreinteSherpa(fichierModele).use { modele ->
            val morceaux = sources.flatMap { morceaux(it, micro) }.filter { it.dureeMs >= 1_000 }
            val vecteur = EmpreinteMoyenne.calculer(morceaux.map { modele.calculer(it) })
            val sortie = File(dossiers.empreintes, "dev-${micro.valeur.replace(':', '-')}-${modele.modele}.json")
            sortie.writeText(json.encodeToString(EmpreinteEnregistree.serializer(), EmpreinteEnregistree(modele.modele, micro.valeur, morceaux.size, vecteur.toList())))
            log("Empreinte créée : ${morceaux.size} morceaux d'au moins 1 s (${sources.joinToString { it.nameWithoutExtension }}) → ${sortie.name}")
            for (f in seance.listFiles().orEmpty().filter { it.extension == "wav" }.sorted()) {
                val scores = morceaux(f, micro).map { TriVoix.cosinus(vecteur, modele.calculer(it)) }
                if (scores.isNotEmpty()) log("  ${f.nameWithoutExtension} : ressemblance " + scores.joinToString(" ") { "%.2f".format(Locale.FRANCE, it) })
            }
            return sortie
        }
    }

    companion object {
        /**
         * Les empreintes de [qui] (« dev », « elle »…), par micro, pour le modèle donné :
         * fichiers `empreintes/<qui>-<micro>-<modèle>.json`. Null : toutes (labo).
         */
        fun charger(dossiers: Dossiers, modele: String, qui: String? = null): ReferencesVoix {
            val json = Json { ignoreUnknownKeys = true }
            val parMicro = dossiers.empreintes.listFiles().orEmpty().filter { it.extension == "json" }
                .filter { qui == null || it.name.startsWith("$qui-") }
                .map { json.decodeFromString(EmpreinteEnregistree.serializer(), it.readText()) }
                .filter { it.modele == modele }
                .associate { IdMicro(it.micro) to it.vecteur.toFloatArray() }
            return if (parMicro.isEmpty()) ReferencesVoix.AUCUNE else ReferencesVoix(modele, parMicro)
        }
    }
}
