package io.github.thibautmn.anomie.app.moteurs

import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognitionSupport
import android.speech.RecognitionSupportCallback
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import io.github.thibautmn.anomie.app.audio.Dossiers
import io.github.thibautmn.anomie.app.labo.horodatage
import io.github.thibautmn.anomie.core.audio.FREQUENCE_HZ
import io.github.thibautmn.anomie.core.audio.FormatWav
import io.github.thibautmn.anomie.core.audio.TransitionParole
import io.github.thibautmn.anomie.core.protocole.Transcription
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.coroutines.resume

/**
 * La reconnaissance d'Android (`SpeechRecognizer`), comparée à Vosk.
 *
 * L'application lit le micro elle-même : la reconnaissance d'Android ne peut servir que si on
 * lui donne notre flux, ce que permet `EXTRA_AUDIO_SOURCE` depuis Android 13. On lui envoie
 * donc nos enregistrements en temps réel, par un tube, et l'on mesure le texte et l'attente
 * entre la fin de l'audio et le résultat final.
 */
class ReconnaissanceAndroid(private val context: Context, private val dossiers: Dossiers, private val log: (String) -> Unit) {

    suspend fun disponibilite(): String = withContext(Dispatchers.Main) {
        val l = mutableListOf<String>()
        l += "Reconnaissance disponible : ${SpeechRecognizer.isRecognitionAvailable(context)}"
        if (Build.VERSION.SDK_INT >= 31) l += "Reconnaissance sur l'appareil : ${SpeechRecognizer.isOnDeviceRecognitionAvailable(context)}"
        if (Build.VERSION.SDK_INT >= 33 && SpeechRecognizer.isOnDeviceRecognitionAvailable(context)) {
            val r = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
            try {
                val support = suspendCancellableCoroutine<String> { suite ->
                    r.checkRecognitionSupport(intention(), Executors.newSingleThreadExecutor(), object : RecognitionSupportCallback {
                        override fun onSupportResult(s: RecognitionSupport) {
                            suite.resume(
                                "installées ${s.installedOnDeviceLanguages}, en téléchargement ${s.pendingOnDeviceLanguages}, " +
                                    "téléchargeables ${s.supportedOnDeviceLanguages.filter { it.startsWith("fr") }}, en ligne ${s.onlineLanguages.filter { it.startsWith("fr") }}",
                            )
                        }

                        override fun onError(erreur: Int) = suite.resume("erreur $erreur")
                    })
                }
                l += "Langues : $support"
            } finally {
                r.destroy()
            }
        }
        l.joinToString("\n")
    }

    /** Demande le téléchargement du modèle français hors ligne (Android 13+). */
    suspend fun telechargerFrancais() = withContext(Dispatchers.Main) {
        if (Build.VERSION.SDK_INT < 33) return@withContext
        val r = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        r.triggerModelDownload(intention())
        delay(1000)
        r.destroy()
    }

    private fun intention() = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        putExtra(RecognizerIntent.EXTRA_LANGUAGE, "fr-FR")
        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
    }

    /**
     * [latencesMs] : pour chaque phrase rendue, délai entre la fin de la parole (repérée par Silero
     * dans le fichier) et l'arrivée du texte, mesuré sur la position de l'audio déjà envoyé.
     */
    class Resultat(val fichier: String, val dureeAudioMs: Long, val texte: String, val latencesMs: List<Long>, val partiels: Int, val erreur: String?, val reference: String?) {
        val attenteMs: Long? get() = latencesMs.lastOrNull()
    }

    suspend fun transcrire(wavs: List<File>, references: Map<String, String>, surAppareil: Boolean = true): File {
        check(Build.VERSION.SDK_INT >= 33) { "EXTRA_AUDIO_SOURCE demande Android 13" }
        val sortie = File(dossiers.resultats, "speechrecognizer-${horodatage()}").apply { mkdirs() }
        val resultats = wavs.map { f ->
            val r = transcrireUn(FormatWav.decoder(f.readBytes(), f.name), f.nameWithoutExtension, references[f.nameWithoutExtension], surAppareil)
            log("  ${r.fichier} : ${r.erreur ?: "attente ${r.attenteMs} ms"}" + (r.reference?.let { ", ${Transcription.erreurs(it, r.texte)}/${Transcription.mots(it).size} erreurs" } ?: "") + " — ${r.texte}")
            r
        }
        val md = StringBuilder("# SpeechRecognizer sur le téléphone — ${horodatage()}\n\n")
        md.appendLine(disponibilite().lines().joinToString("\n") { "- $it" })
        md.appendLine("\nReconnaissance ${if (surAppareil) "sur l'appareil (createOnDeviceSpeechRecognizer)" else "par défaut"}, audio fourni en temps réel par EXTRA_AUDIO_SOURCE.\n")
        val avecRef = resultats.filter { it.reference != null && it.erreur == null }
        val attentes = resultats.flatMap { it.latencesMs }.sorted()
        md.appendLine("Erreurs par mot : ${avecRef.sumOf { Transcription.erreurs(it.reference!!, it.texte) }}/${avecRef.sumOf { Transcription.mots(it.reference!!).size }} ; texte rendu après la fin de la parole (Silero) : p50 ${attentes.getOrNull(attentes.size / 2) ?: "–"} ms, max ${attentes.lastOrNull() ?: "–"} ms, sur ${attentes.size} phrases.\n")
        md.appendLine("| Fichier | Durée | Délais après la fin de la parole | Partiels | Erreurs | Texte |")
        md.appendLine("|---|---|---|---|---|---|")
        for (r in resultats) {
            md.appendLine("| ${r.fichier} | ${r.dureeAudioMs} ms | ${r.latencesMs.joinToString(", ").ifEmpty { "–" }} | ${r.partiels} | ${r.reference?.let { "${Transcription.erreurs(it, r.texte)}/${Transcription.mots(it).size}" } ?: "–"} | ${r.erreur ?: r.texte} |")
        }
        File(sortie, "resume.md").writeText(md.toString())
        log("Résultats : ${sortie.path}")
        return sortie
    }

    private suspend fun transcrireUn(e: ShortArray, nom: String, reference: String?, surAppareil: Boolean): Resultat = coroutineScope {
        val (lecture, ecriture) = ParcelFileDescriptor.createPipe()
        val fin = CompletableDeferred<String?>()
        val ecritMs = java.util.concurrent.atomic.AtomicLong(0)
        val positions = java.util.Collections.synchronizedList(mutableListOf<Long>())
        var partiels = 0
        var dernierPartiel = ""
        // En session segmentée (Android 13+), chaque phrase arrive par onSegmentResults et la fin par
        // onEndOfSegmentedSession : c'est le mode d'une écoute continue sur notre propre flux.
        val segments = mutableListOf<String>()
        val reconnaisseur = withContext(Dispatchers.Main) {
            val r = if (surAppareil && SpeechRecognizer.isOnDeviceRecognitionAvailable(context)) SpeechRecognizer.createOnDeviceSpeechRecognizer(context) else SpeechRecognizer.createSpeechRecognizer(context)
            r.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onEvent(eventType: Int, params: Bundle?) {}
                override fun onPartialResults(r: Bundle?) {
                    partiels++
                    r?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.takeIf { it.isNotBlank() }?.let { dernierPartiel = it }
                }

                override fun onSegmentResults(r: Bundle) {
                    r.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.takeIf { it.isNotBlank() }?.let {
                        segments += it
                        positions += ecritMs.get()
                    }
                }

                override fun onEndOfSegmentedSession() {
                    fin.complete(null)
                }

                override fun onResults(r: Bundle?) {
                    r?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.takeIf { it.isNotBlank() }?.let {
                        segments += it
                        positions += ecritMs.get()
                    }
                    fin.complete(null)
                }

                override fun onError(erreur: Int) {
                    fin.complete("erreur ${nomErreur(erreur)}")
                }
            })
            r.startListening(
                intention().apply {
                    putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, lecture)
                    putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                    putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                    putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, FREQUENCE_HZ)
                    putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_AUDIO_SOURCE)
                },
            )
            r
        }
        // L'audio, puis 1,5 s de silence, au rythme réel (trames de 32 ms).
        val audio = e + ShortArray(FREQUENCE_HZ * 3 / 2)
        launch(Dispatchers.IO) {
            try {
                FileOutputStream(ecriture.fileDescriptor).use { out ->
                    val t0 = System.nanoTime()
                    var i = 0
                    while (i < audio.size && !fin.isCompleted) {
                        val n = minOf(512, audio.size - i)
                        val b = ByteBuffer.allocate(n * 2).order(ByteOrder.LITTLE_ENDIAN)
                        for (k in 0 until n) b.putShort(audio[i + k])
                        out.write(b.array())
                        i += n
                        ecritMs.set(i * 1000L / FREQUENCE_HZ)
                        val attendu = t0 + i * 1_000_000_000L / FREQUENCE_HZ
                        val reste = (attendu - System.nanoTime()) / 1_000_000
                        if (reste > 0) delay(reste)
                    }
                }
            } catch (_: java.io.IOException) {
                // le reconnaisseur a fermé le tube : il a fini
            } finally {
                ecriture.close()
            }
        }
        var erreur: String? = null
        val termine = withTimeoutOrNull(e.size * 1000L / FREQUENCE_HZ + 15_000) { erreur = fin.await(); true } ?: false
        if (!termine) erreur = "délai dépassé"
        val texte = segments.joinToString(" ").ifBlank { dernierPartiel }
        val fins = finsDeParole(e)
        val latences = positions.toList().mapNotNull { p -> fins.lastOrNull { it <= p }?.let { p - it } }
        withContext(Dispatchers.Main) { reconnaisseur.destroy() }
        lecture.close()
        Resultat(nom, e.size * 1000L / FREQUENCE_HZ, texte.lowercase(Locale.FRANCE), latences, partiels, erreur.takeIf { segments.isEmpty() }, reference)
    }

    /** Fins des morceaux de parole du fichier, d'après Silero (réglages de la chaîne). */
    private fun finsDeParole(e: ShortArray): List<Long> {
        val fins = mutableListOf<Long>()
        DetecteurSilero(File(dossiers.modeles, "silero_vad.onnx")).use { d ->
            TramesWav(e + ShortArray(FREQUENCE_HZ)).forEach { t ->
                d.analyser(t).filterIsInstance<TransitionParole.Fin>().forEach { fins += it.morceau.finMs }
            }
        }
        return fins.sorted()
    }

    private fun nomErreur(code: Int) = when (code) {
        SpeechRecognizer.ERROR_NO_MATCH -> "aucun mot reconnu"
        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "pas de parole"
        SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED -> "langue non prise en charge"
        SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> "langue non installée"
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "occupé"
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "permission"
        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "réseau"
        SpeechRecognizer.ERROR_CLIENT -> "client"
        SpeechRecognizer.ERROR_AUDIO -> "audio"
        SpeechRecognizer.ERROR_SERVER -> "serveur"
        else -> "$code"
    }
}
