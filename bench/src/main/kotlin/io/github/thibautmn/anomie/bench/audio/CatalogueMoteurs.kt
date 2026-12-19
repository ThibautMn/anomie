package io.github.thibautmn.anomie.bench.audio

import io.github.thibautmn.anomie.core.audio.ResultatStt
import io.github.thibautmn.anomie.core.audio.SpeechToText
import io.github.thibautmn.anomie.core.audio.Trame
import java.io.File

/**
 * Les moteurs de reconnaissance du comparatif, par nom court. Les modèles sont dans `modeles/`
 * (`./gradlew telechargerModeles`).
 */
object CatalogueMoteurs {

    /** Nom court → (dossier du modèle, fabrique). */
    private val moteurs: Map<String, Pair<String, (File) -> SpeechToText>> = linkedMapOf(
        // Candidat principal de la spécification : Vosk natif (Kaldi), en continu.
        "vosk" to ("vosk-model-small-fr-0.22" to { d -> SttVosk(d) }),
        // Le même modèle exporté en ONNX, par sherpa-onnx : une seule bibliothèque audio sur le téléphone.
        "vosk-onnx" to ("vosk-model-small-fr-0.22-onnx-int8" to { d -> SttSherpaEnLigne(d) }),
        "pguyot-onnx" to ("vosk-model-small-fr-pguyot-0.3-onnx-int8" to { d -> SttSherpaEnLigne(d) }),
        // Transducteur français en continu (Kroko, 2025).
        "kroko" to ("sherpa-onnx-streaming-zipformer-fr-kroko-2025-08-06" to { d -> SttSherpaEnLigne(d) }),
        // Morceau par morceau (§ 2.5 de la Phase 0) : modèles NeMo multilingues avec le français.
        "fastconformer" to ("sherpa-onnx-nemo-fast-conformer-transducer-en-de-es-fr-14288-int8" to { d -> SttSherpaHorsLigne(d) }),
        "canary" to ("sherpa-onnx-nemo-canary-180m-flash-en-es-de-fr-int8" to { d -> SttSherpaHorsLigne(d, dimension = 128) }),
        "parakeet" to ("sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8" to { d -> SttSherpaHorsLigne(d, dimension = 128) }),
    )

    val noms: List<String> get() = moteurs.keys.toList()

    fun disponibles(dossierModeles: File): List<String> = moteurs.filter { File(dossierModeles, it.value.first).isDirectory }.keys.toList()

    fun creer(nom: String, dossierModeles: File): SpeechToText {
        val (dossier, fabrique) = moteurs[nom] ?: throw IllegalArgumentException("Moteur inconnu : $nom (connus : ${noms.joinToString()})")
        val d = File(dossierModeles, dossier)
        require(d.isDirectory) { "Modèle absent : ${d.path} (./gradlew telechargerModeles -Pgroupes=stt)" }
        return fabrique(d)
    }

    /** Modèles d'empreinte vocale du comparatif. */
    val empreintes = listOf(
        "3dspeaker_speech_campplus_sv_en_voxceleb_16k",
        "3dspeaker_speech_eres2net_sv_en_voxceleb_16k",
        "wespeaker_en_voxceleb_resnet34_LM",
    )
}

/**
 * Chronomètre la reconnaissance : temps de calcul réel pendant le flux et à la fin de chaque
 * morceau. Sur le téléphone, la fin de morceau est ce qui retarde le texte final.
 */
