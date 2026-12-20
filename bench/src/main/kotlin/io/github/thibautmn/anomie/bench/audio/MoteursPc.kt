package io.github.thibautmn.anomie.bench.audio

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
 * Adaptations PC des moteurs audio, derrière les interfaces de :core. Elles sont fines :
 * toute la logique (aiguillage, pré-enregistrement, tri des voix) reste dans ChaineAudio.
 * Leurs jumelles Android seront dans :app, avec la même API sherpa-onnx et Vosk.
 */

private fun ms(echantillons: Long): Long = echantillons * 1000 / FREQUENCE_HZ

private fun flottants(t: Trame) = FloatArray(t.echantillons.size) { t.echantillons[it] / 32768f }

/** Réglages de Silero, valeurs de départ à régler sur le journal réel. */
data class ReglagesSilero(
    val seuil: Float = 0.5f,
    /** Silence qui termine un morceau. Plus court : morceaux hachés ; plus long : blocage décidé plus tard. */
    val silenceMinS: Float = 0.5f,
    val paroleMinS: Float = 0.25f,
    /** Un monologue (télé) est découpé en morceaux de cette durée au plus. */
    val paroleMaxS: Float = 15f,
)

/**
 * Détecteur de parole Silero (sherpa-onnx). Le début est signalé quand Silero bascule en parole
 * (au plus tôt [ReglagesSilero.paroleMinS] après le vrai début : le pré-enregistrement de la chaîne
 * le rattrape) ; la fin, quand un morceau complet sort de la file.
 */
class DetecteurSilero(modele: File, private val reglages: ReglagesSilero = ReglagesSilero()) : DetecteurParole, AutoCloseable {
    private val vad = Vad(
        VadModelConfig.builder()
            .setSileroVadModelConfig(
                SileroVadModelConfig.builder()
                    .setModel(modele.path)
                    .setThreshold(reglages.seuil)
                    .setMinSilenceDuration(reglages.silenceMinS)
                    .setMinSpeechDuration(reglages.paroleMinS)
                    .setMaxSpeechDuration(reglages.paroleMaxS)
                    .setWindowSize(512)
                    .build(),
            )
            .setSampleRate(FREQUENCE_HZ)
            .setNumThreads(1)
            .setDebug(false)
            .build(),
    )
    private var origineMs: Long? = null
    private var enParole = false

    override fun analyser(trame: Trame): List<TransitionParole> {
        val origine = origineMs ?: trame.debutMs.also { origineMs = it }
        vad.acceptWaveform(flottants(trame))
        val transitions = mutableListOf<TransitionParole>()
        val detectee = vad.isSpeechDetected
        if (detectee && !enParole) transitions += TransitionParole.Debut(trame.debutMs)
        while (!vad.empty()) {
            val s = vad.front()
            vad.pop()
            val debut = origine + ms(s.start)
            transitions += TransitionParole.Fin(MorceauAudio(debut, debut + ms(s.samples.size.toLong()), s.samples, trame.micro))
        }
        // Un morceau coupé par la durée maximale est suivi d'un autre sans silence : nouveau début.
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

/** Empreinte vocale (sherpa-onnx : CAM++, ERes2Net, ResNet34…). */
class EmpreinteSherpa(private val fichier: File, threads: Int = 1) : EmpreinteVocale, AutoCloseable {
    override val modele: String = fichier.nameWithoutExtension
    private val extracteur = SpeakerEmbeddingExtractor(
        SpeakerEmbeddingExtractorConfig.builder().setModel(fichier.path).setNumThreads(threads).setDebug(false).build(),
    )
    val dimension: Int get() = extracteur.dim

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

/**
 * Base commune : la reconnaissance date les mots à partir de la première trame reçue
 * après [debutMorceau] (le pré-enregistrement de la chaîne commence avant le début détecté).
 */
abstract class SttBase : SpeechToText {
    protected var origineMs: Long? = null

    override fun debutMorceau(tMs: Long) {
        origineMs = null
    }

    protected fun dater(trame: Trame): Long = origineMs ?: trame.debutMs.also { origineMs = it }

    /** Ponctuation et majuscules retirées : la détection travaille sur des mots. */
    protected fun nettoyer(texte: String) = texte.lowercase().replace(Regex("[^\\p{L}\\p{N}'’ -]"), " ")

    /** Mots sans horodatage : répartis régulièrement sur le morceau. */
    protected fun repartir(texte: String, debutMs: Long, finMs: Long): List<MotReconnu> {
        val mots = texte.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (mots.isEmpty()) return emptyList()
        val pas = (finMs - debutMs).coerceAtLeast(1) / mots.size
        return mots.mapIndexed { i, m -> MotReconnu(m.lowercase(), debutMs + i * pas, debutMs + (i + 1) * pas) }
    }
}

/** Vosk (Kaldi, bibliothèque native par JNA) : en continu, mots datés avec leur confiance. */
class SttVosk(dossierModele: File) : SttBase(), AutoCloseable {
    override val nom: String = "vosk-" + dossierModele.name.removePrefix("vosk-model-")
    private val modele = run {
        // libvosk écrit ses nombres selon la langue du processus : « 0,91 » sur un PC en français,
        // ce qui rend son JSON illisible. Le format numérique « C » corrige cela (sans effet sur Android).
        LocaleC.forcerFormatNumerique()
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
    private var dernierMs = 0L

    override fun debutMorceau(tMs: Long) {
        super.debutMorceau(tMs)
        reconnaisseur.reset()
        mots.clear()
        dejaDonneMs = echantillonsDonnes * 1000 / FREQUENCE_HZ
    }

    override fun accepter(trame: Trame): List<ResultatStt.Partiel> {
        dater(trame)
        echantillonsDonnes += trame.echantillons.size
        dernierMs = trame.finMs
        return if (reconnaisseur.acceptWaveForm(trame.echantillons, trame.echantillons.size)) {
            // Vosk a découpé lui-même un énoncé à l'intérieur du morceau.
            mots += lireMots(reconnaisseur.result)
            emptyList()
        } else {
            val partiel = (json.parseToJsonElement(reconnaisseur.partialResult).jsonObject["partial"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            val deja = mots.joinToString(" ") { it.texte }
            listOf(ResultatStt.Partiel("$deja $partiel".trim(), trame.finMs))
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
            MotReconnu(
                texte = (m["word"] as JsonPrimitive).content,
                debutMs = origine + (d("start") * 1000).toLong(),
                finMs = origine + (d("end") * 1000).toLong(),
                confiance = d("conf").toFloat(),
            )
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

/** `setlocale(LC_NUMERIC, "C")` de la bibliothèque C, par JNA (dépendance de Vosk). */
private object LocaleC {
    private interface BibliothequeC : com.sun.jna.Library {
        fun setlocale(categorie: Int, locale: String): String?
    }

    /** LC_NUMERIC vaut 1 avec la glibc (Linux). */
    fun forcerFormatNumerique() {
        if (System.getProperty("os.name").startsWith("Linux")) {
            com.sun.jna.Native.load("c", BibliothequeC::class.java).setlocale(1, "C")
        }
    }
}

/** Fichier du dossier d'un modèle dont le nom commence par [prefixe] (version int8 de préférence). */
internal fun fichierModele(dossier: File, prefixe: String): File {
    val candidats = dossier.listFiles().orEmpty().filter { it.name.startsWith(prefixe) && it.name.endsWith(".onnx") }
    return candidats.firstOrNull { "int8" in it.name } ?: candidats.firstOrNull()
        ?: throw IllegalArgumentException("${dossier.name} : aucun fichier $prefixe*.onnx")
}

/** sherpa-onnx en continu : transducteur (Kroko) ou modèle Kaldi converti (Vosk en ONNX). */
class SttSherpaEnLigne(private val dossier: File, threads: Int = 2) : SttBase(), AutoCloseable {
    override val nom: String = "sherpa-" + dossier.name.removePrefix("sherpa-onnx-")
    private val reconnaisseur: OnlineRecognizer
    private var flux: OnlineStream? = null
    private var dernierMs = 0L

    init {
        val tokens = File(dossier, "tokens.txt")
        val modele = OnlineModelConfig.builder().setNumThreads(threads).setDebug(false)
        if (dossier.listFiles().orEmpty().any { it.name.startsWith("encoder") }) {
            modele.setTransducer(
                OnlineTransducerModelConfig.builder()
                    .setEncoder(fichierModele(dossier, "encoder").path)
                    .setDecoder(fichierModele(dossier, "decoder").path)
                    .setJoiner(fichierModele(dossier, "joiner").path)
                    .build(),
            ).setTokens(tokens.path)
        } else {
            modele.setKaldi(KaldiModelConfig.builder().setModelDir(dossier.path).build())
            if (tokens.isFile) modele.setTokens(tokens.path)
        }
        reconnaisseur = OnlineRecognizer(
            OnlineRecognizerConfig.builder()
                .setOnlineModelConfig(modele.build())
                .setFeatureConfig(FeatureConfig.builder().setSampleRate(FREQUENCE_HZ).setFeatureDim(80).build())
                .setEnableEndpoint(false)
                .setDecodingMethod("greedy_search")
                .build(),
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
        // Un peu de silence pousse les derniers mots hors du modèle (contexte à droite).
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

/**
 * sherpa-onnx morceau par morceau (non continu) : l'audio du morceau est gardé, puis
 * reconnu d'un coup à la fin. Aucun résultat partiel. Un blocage n'étant décidé qu'après
 * un silence, la reconnaissance a ce temps-là pour finir (§ 2.5 de la Phase 0).
 */
class SttSherpaHorsLigne(
    private val dossier: File,
    /** Bandes du spectrogramme attendues par le modèle : 80 (fast-conformer) ou 128 (Parakeet v3, Canary). */
    private val dimension: Int = 80,
    threads: Int = 2,
) : SttBase(), AutoCloseable {
    override val nom: String = "sherpa-" + dossier.name.removePrefix("sherpa-onnx-")
    private val reconnaisseur: OfflineRecognizer
    private val tampon = ArrayList<FloatArray>()
    private var dernierMs = 0L

    init {
        val modele = OfflineModelConfig.builder().setNumThreads(threads).setDebug(false).setTokens(File(dossier, "tokens.txt").path)
        val noms = dossier.listFiles().orEmpty().map { it.name }
        when {
            "canary" in dossier.name -> modele.setCanary(
                OfflineCanaryModelConfig.builder()
                    .setEncoder(fichierModele(dossier, "encoder").path)
                    .setDecoder(fichierModele(dossier, "decoder").path)
                    .setSrcLang("fr").setTgtLang("fr").setUsePnc(false)
                    .build(),
            )
            noms.any { it.startsWith("joiner") } -> {
                modele.setTransducer(
                    OfflineTransducerModelConfig.builder()
                        .setEncoder(fichierModele(dossier, "encoder").path)
                        .setDecoder(fichierModele(dossier, "decoder").path)
                        .setJoiner(fichierModele(dossier, "joiner").path)
                        .build(),
                )
                if ("nemo" in dossier.name) modele.setModelType("nemo_transducer")
            }
            else -> throw IllegalArgumentException("${dossier.name} : type de modèle non reconnu")
        }
        reconnaisseur = OfflineRecognizer(
            OfflineRecognizerConfig.builder()
                .setOfflineModelConfig(modele.build())
                .setFeatureConfig(FeatureConfig.builder().setSampleRate(FREQUENCE_HZ).setFeatureDim(dimension).build())
                .setDecodingMethod("greedy_search")
                .build(),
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
            val texte = reconnaisseur.getResult(flux).text
            return ResultatStt.Final(repartir(nettoyer(texte), origineMs ?: tMs, dernierMs), tMs)
        } finally {
            flux.release()
        }
    }

    override fun abandonner() = tampon.clear()

    override fun close() = reconnaisseur.release()
}
