package io.github.thibautmn.anomie.app.moteurs

import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.KaldiModelConfig
import com.k2fsa.sherpa.onnx.OfflineCanaryModelConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractor
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import io.github.thibautmn.anomie.core.audio.DetecteurParole
import io.github.thibautmn.anomie.core.audio.EmpreinteVocale
import io.github.thibautmn.anomie.core.audio.FREQUENCE_HZ
import io.github.thibautmn.anomie.core.audio.MorceauAudio
import io.github.thibautmn.anomie.core.audio.MotReconnu
import io.github.thibautmn.anomie.core.audio.ResultatStt
import io.github.thibautmn.anomie.core.audio.SpeechToText
import io.github.thibautmn.anomie.core.audio.Trame
import io.github.thibautmn.anomie.core.audio.TransitionParole
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import org.vosk.LibVosk
import org.vosk.LogLevel
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File

/*
 * Adaptations Android des moteurs audio, jumelles de celles du banc (bench/…/audio/MoteursPc.kt) :
 * même API sherpa-onnx et Vosk, constructeurs Kotlin de l'AAR. Les modèles sont lus dans
 * files/modeles/ (poussés par adb pendant la Phase 2).
 */

private fun ms(echantillons: Long): Long = echantillons * 1000 / FREQUENCE_HZ

private fun flottants(t: Trame) = FloatArray(t.echantillons.size) { t.echantillons[it] / 32768f }

/** Réglages de Silero : seuil de parole, silence qui clôt un morceau, durées minimale et maximale d'un morceau. */
@Serializable
data class ReglagesSilero(val seuil: Float = 0.5f, val silenceMinS: Float = 0.5f, val paroleMinS: Float = 0.25f, val paroleMaxS: Float = 15f)

class DetecteurSilero(modele: File, reglages: ReglagesSilero = ReglagesSilero()) : DetecteurParole, AutoCloseable {
    private val vad = Vad(
        assetManager = null,
        config = VadModelConfig(
            sileroVadModelConfig = SileroVadModelConfig(
                model = modele.path,
                threshold = reglages.seuil,
                minSilenceDuration = reglages.silenceMinS,
                minSpeechDuration = reglages.paroleMinS,
                windowSize = 512,
                maxSpeechDuration = reglages.paroleMaxS,
            ),
            sampleRate = FREQUENCE_HZ,
            numThreads = 1,
            debug = false,
        ),
    )
    private var origineMs: Long? = null
    private var enParole = false

    override fun analyser(trame: Trame): List<TransitionParole> {
        val origine = origineMs ?: trame.debutMs.also { origineMs = it }
        vad.acceptWaveform(flottants(trame))
        val transitions = mutableListOf<TransitionParole>()
        val detectee = vad.isSpeechDetected()
        if (detectee && !enParole) transitions += TransitionParole.Debut(trame.debutMs)
        while (!vad.empty()) {
            val s = vad.front()
            vad.pop()
            val debut = origine + ms(s.start)
            transitions += TransitionParole.Fin(MorceauAudio(debut, debut + ms(s.samples.size.toLong()), s.samples, trame.micro))
        }
        if (detectee && transitions.lastOrNull() is TransitionParole.Fin) transitions += TransitionParole.Debut(trame.debutMs)
        enParole = detectee
        return transitions
    }

    override fun reinitialiser() {
        vad.reset()
        origineMs = null
        enParole = false
    }

    override fun close() = vad.release()
}

class EmpreinteSherpa(fichier: File, threads: Int = 1) : EmpreinteVocale, AutoCloseable {
    override val modele: String = fichier.nameWithoutExtension
    private val extracteur = SpeakerEmbeddingExtractor(
        assetManager = null,
        config = SpeakerEmbeddingExtractorConfig(model = fichier.path, numThreads = threads, debug = false),
    )

    override fun calculer(morceau: MorceauAudio): FloatArray = calculer(morceau.echantillons)

    fun calculer(echantillons: FloatArray): FloatArray {
        val flux = extracteur.createStream()
        try {
            flux.acceptWaveform(echantillons, FREQUENCE_HZ)
            flux.inputFinished()
            return if (extracteur.isReady(flux)) extracteur.compute(flux) else FloatArray(0)
        } finally {
            flux.release()
        }
    }

    override fun close() = extracteur.release()
}

abstract class SttBase : SpeechToText {
    protected var origineMs: Long? = null

    override fun debutMorceau(tMs: Long) {
        origineMs = null
    }

    protected fun dater(trame: Trame): Long = origineMs ?: trame.debutMs.also { origineMs = it }

    protected fun nettoyer(texte: String) = texte.lowercase().replace(Regex("[^\\p{L}\\p{N}'’ -]"), " ")

    protected fun repartir(texte: String, debutMs: Long, finMs: Long): List<MotReconnu> {
        val mots = texte.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (mots.isEmpty()) return emptyList()
        val pas = (finMs - debutMs).coerceAtLeast(1) / mots.size
        return mots.mapIndexed { i, m -> MotReconnu(m, debutMs + i * pas, debutMs + (i + 1) * pas) }
    }
}

class SttVosk(dossierModele: File) : SttBase(), AutoCloseable {
    override val nom: String = "vosk-" + dossierModele.name.removePrefix("vosk-model-")
    private val modele = run {
        LibVosk.setLogLevel(LogLevel.WARNINGS)
        Model(dossierModele.path)
    }
    private val reconnaisseur = Recognizer(modele, FREQUENCE_HZ.toFloat()).apply { setWords(true) }
    private val mots = mutableListOf<MotReconnu>()

    // Vosk date les mots depuis la création du reconnaisseur : reset() ne remet pas son compteur
    // à zéro. On retire donc l'audio déjà donné avant ce morceau (sinon les heures des mots
    // dérivent, de 37 s après un quart d'heure dans le journal du 2026-12-20).
    private var echantillonsDonnes = 0L
    private var dejaDonneMs = 0L

    override fun debutMorceau(tMs: Long) {
        super.debutMorceau(tMs)
        reconnaisseur.reset()
        mots.clear()
        dejaDonneMs = echantillonsDonnes * 1000 / FREQUENCE_HZ
    }

    override fun accepter(trame: Trame): List<ResultatStt.Partiel> {
        dater(trame)
        echantillonsDonnes += trame.echantillons.size
        return if (reconnaisseur.acceptWaveForm(trame.echantillons, trame.echantillons.size)) {
            mots += lireMots(reconnaisseur.result)
            emptyList()
        } else {
            val partiel = (json.parseToJsonElement(reconnaisseur.partialResult).jsonObject["partial"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            listOf(ResultatStt.Partiel((mots.joinToString(" ") { it.texte } + " " + partiel).trim(), trame.finMs))
        }
    }

    override fun finMorceau(tMs: Long): ResultatStt.Final {
        mots += lireMots(reconnaisseur.finalResult)
        return ResultatStt.Final(mots.toList(), tMs)
    }

    override fun abandonner() {
        reconnaisseur.reset()
        mots.clear()
    }

    private fun lireMots(resultat: String): List<MotReconnu> {
        val origine = (origineMs ?: 0) - dejaDonneMs
        val liste = json.parseToJsonElement(resultat).jsonObject["result"] as? JsonArray ?: return emptyList()
        return liste.map { it as JsonObject }.map { m ->
            fun d(nom: String) = (m[nom] as? JsonPrimitive)?.doubleOrNull ?: 0.0
            MotReconnu((m["word"] as JsonPrimitive).content, origine + (d("start") * 1000).toLong(), origine + (d("end") * 1000).toLong(), d("conf").toFloat())
        }
    }

    override fun close() {
        reconnaisseur.close()
        modele.close()
    }

    private companion object {
        val json = Json { ignoreUnknownKeys = true }
    }
}

internal fun fichierModele(dossier: File, prefixe: String): File {
    val candidats = dossier.listFiles().orEmpty().filter { it.name.startsWith(prefixe) && it.name.endsWith(".onnx") }
    return candidats.firstOrNull { "int8" in it.name } ?: candidats.firstOrNull()
        ?: throw IllegalArgumentException("${dossier.name} : aucun fichier $prefixe*.onnx")
}

class SttSherpaEnLigne(dossier: File, threads: Int = 2) : SttBase(), AutoCloseable {
    override val nom: String = "sherpa-" + dossier.name.removePrefix("sherpa-onnx-")
    private val reconnaisseur: OnlineRecognizer
    private var flux: OnlineStream? = null
    private var dernierMs = 0L

    init {
        val tokens = File(dossier, "tokens.txt")
        val transducteur = dossier.listFiles().orEmpty().any { it.name.startsWith("encoder") }
        val modele = if (transducteur) {
            OnlineModelConfig(
                transducer = OnlineTransducerModelConfig(
                    encoder = fichierModele(dossier, "encoder").path,
                    decoder = fichierModele(dossier, "decoder").path,
                    joiner = fichierModele(dossier, "joiner").path,
                ),
                tokens = tokens.path,
                numThreads = threads,
                debug = false,
            )
        } else {
            OnlineModelConfig(kaldi = KaldiModelConfig(modelDir = dossier.path), tokens = if (tokens.isFile) tokens.path else "", numThreads = threads, debug = false)
        }
        reconnaisseur = OnlineRecognizer(
            assetManager = null,
            config = OnlineRecognizerConfig(
                featConfig = FeatureConfig(sampleRate = FREQUENCE_HZ, featureDim = 80),
                modelConfig = modele,
                enableEndpoint = false,
                decodingMethod = "greedy_search",
            ),
        )
    }

    override fun debutMorceau(tMs: Long) {
        super.debutMorceau(tMs)
        flux?.release()
        flux = reconnaisseur.createStream()
    }

    override fun accepter(trame: Trame): List<ResultatStt.Partiel> {
        val f = flux ?: return emptyList()
        dater(trame)
        dernierMs = trame.finMs
        f.acceptWaveform(flottants(trame), FREQUENCE_HZ)
        while (reconnaisseur.isReady(f)) reconnaisseur.decode(f)
        val texte = nettoyer(reconnaisseur.getResult(f).text).trim()
        return if (texte.isEmpty()) emptyList() else listOf(ResultatStt.Partiel(texte, trame.finMs))
    }

    override fun finMorceau(tMs: Long): ResultatStt.Final {
        val f = flux ?: return ResultatStt.Final(emptyList(), tMs)
        f.acceptWaveform(FloatArray(FREQUENCE_HZ * 3 / 10), FREQUENCE_HZ)
        f.inputFinished()
        while (reconnaisseur.isReady(f)) reconnaisseur.decode(f)
        val texte = nettoyer(reconnaisseur.getResult(f).text)
        f.release()
        flux = null
        return ResultatStt.Final(repartir(texte, origineMs ?: tMs, dernierMs), tMs)
    }

    override fun abandonner() {
        flux?.release()
        flux = null
    }

    override fun close() {
        abandonner()
        reconnaisseur.release()
    }
}

class SttSherpaHorsLigne(dossier: File, dimension: Int = 80, threads: Int = 2) : SttBase(), AutoCloseable {
    override val nom: String = "sherpa-" + dossier.name.removePrefix("sherpa-onnx-")
    private val reconnaisseur: OfflineRecognizer
    private val tampon = ArrayList<FloatArray>()
    private var dernierMs = 0L

    init {
        val tokens = File(dossier, "tokens.txt").path
        val modele = if ("canary" in dossier.name) {
            OfflineModelConfig(
                canary = OfflineCanaryModelConfig(
                    encoder = fichierModele(dossier, "encoder").path,
                    decoder = fichierModele(dossier, "decoder").path,
                    srcLang = "fr", tgtLang = "fr", usePnc = false,
                ),
                tokens = tokens, numThreads = threads, debug = false,
            )
        } else {
            OfflineModelConfig(
                transducer = OfflineTransducerModelConfig(
                    encoder = fichierModele(dossier, "encoder").path,
                    decoder = fichierModele(dossier, "decoder").path,
                    joiner = fichierModele(dossier, "joiner").path,
                ),
                tokens = tokens, numThreads = threads, debug = false,
                modelType = if ("nemo" in dossier.name) "nemo_transducer" else "",
            )
        }
        reconnaisseur = OfflineRecognizer(
            assetManager = null,
            config = OfflineRecognizerConfig(
                featConfig = FeatureConfig(sampleRate = FREQUENCE_HZ, featureDim = dimension),
                modelConfig = modele,
                decodingMethod = "greedy_search",
            ),
        )
    }

    override fun debutMorceau(tMs: Long) {
        super.debutMorceau(tMs)
        tampon.clear()
    }

    override fun accepter(trame: Trame): List<ResultatStt.Partiel> {
        dater(trame)
        dernierMs = trame.finMs
        tampon += flottants(trame)
        return emptyList()
    }

    override fun finMorceau(tMs: Long): ResultatStt.Final {
        val total = tampon.sumOf { it.size }
        if (total == 0) return ResultatStt.Final(emptyList(), tMs)
        val audio = FloatArray(total)
        var i = 0
        for (t in tampon) {
            t.copyInto(audio, i)
            i += t.size
        }
        tampon.clear()
        val flux = reconnaisseur.createStream()
        try {
            flux.acceptWaveform(audio, FREQUENCE_HZ)
            reconnaisseur.decode(flux)
            return ResultatStt.Final(repartir(nettoyer(reconnaisseur.getResult(flux).text), origineMs ?: tMs, dernierMs), tMs)
        } finally {
            flux.release()
        }
    }

    override fun abandonner() = tampon.clear()

    override fun close() = reconnaisseur.release()
}

/** Les moteurs du comparatif, mêmes noms courts que dans le banc. */
object CatalogueMoteurs {
    private val moteurs: Map<String, Pair<String, (File) -> SpeechToText>> = linkedMapOf(
        "vosk" to ("vosk-model-small-fr-0.22" to { d -> SttVosk(d) }),
        "vosk-onnx" to ("vosk-model-small-fr-0.22-onnx-int8" to { d -> SttSherpaEnLigne(d) }),
        "pguyot-onnx" to ("vosk-model-small-fr-pguyot-0.3-onnx-int8" to { d -> SttSherpaEnLigne(d) }),
        "kroko" to ("sherpa-onnx-streaming-zipformer-fr-kroko-2025-08-06" to { d -> SttSherpaEnLigne(d) }),
        "fastconformer" to ("sherpa-onnx-nemo-fast-conformer-transducer-en-de-es-fr-14288-int8" to { d -> SttSherpaHorsLigne(d) }),
        "canary" to ("sherpa-onnx-nemo-canary-180m-flash-en-es-de-fr-int8" to { d -> SttSherpaHorsLigne(d, dimension = 128) }),
        "parakeet" to ("sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8" to { d -> SttSherpaHorsLigne(d, dimension = 128) }),
    )

    val empreinteParDefaut = "3dspeaker_speech_campplus_sv_en_voxceleb_16k"

    fun disponibles(modeles: File): List<String> = moteurs.filter { File(modeles, it.value.first).isDirectory }.keys.toList()

    fun creer(nom: String, modeles: File): SpeechToText {
        val (dossier, fabrique) = moteurs.getValue(nom)
        return fabrique(File(modeles, dossier))
    }
}
