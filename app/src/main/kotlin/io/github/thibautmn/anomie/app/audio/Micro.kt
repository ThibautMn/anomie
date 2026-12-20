package io.github.thibautmn.anomie.app.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTimestamp
import android.media.MediaRecorder
import android.os.Process
import android.os.SystemClock
import io.github.thibautmn.anomie.core.audio.FREQUENCE_HZ
import io.github.thibautmn.anomie.core.audio.IdMicro
import io.github.thibautmn.anomie.core.audio.SourceAudio
import io.github.thibautmn.anomie.core.audio.Trame
import java.io.File
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

/** Sources d'enregistrement comparées : sans traitement si possible (pas de gain automatique). */
enum class SourceMicro(val code: Int, val libelle: String) {
    RECONNAISSANCE(MediaRecorder.AudioSource.VOICE_RECOGNITION, "VOICE_RECOGNITION"),
    BRUT(MediaRecorder.AudioSource.UNPROCESSED, "UNPROCESSED"),
    MICRO(MediaRecorder.AudioSource.MIC, "MIC");

    companion object {
        fun depuis(libelle: String): SourceMicro = entries.firstOrNull { it.libelle == libelle } ?: RECONNAISSANCE
    }
}

object Micros {
    /** Les micros d'entrée : celui du téléphone, l'écouteur filaire (jack) ou USB s'ils sont branchés. */
    fun entrees(context: Context): List<AudioDeviceInfo> {
        val am = context.getSystemService(AudioManager::class.java)
        return am.getDevices(AudioManager.GET_DEVICES_INPUTS).filter {
            it.type in setOf(AudioDeviceInfo.TYPE_BUILTIN_MIC, AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE)
        }
    }

    fun idMicro(d: AudioDeviceInfo?): IdMicro = when (d?.type) {
        AudioDeviceInfo.TYPE_WIRED_HEADSET -> IdMicro.JACK
        AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE -> IdMicro("usb:${d.productName}")
        else -> IdMicro.TELEPHONE
    }

    fun libelle(d: AudioDeviceInfo): String = when (d.type) {
        AudioDeviceInfo.TYPE_BUILTIN_MIC -> "Téléphone (${d.address.ifBlank { "micro ${d.id}" }})"
        AudioDeviceInfo.TYPE_WIRED_HEADSET -> "Écouteur filaire"
        else -> "USB ${d.productName}"
    }

    fun brutPrisEnCharge(context: Context): Boolean =
        context.getSystemService(AudioManager::class.java).getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true"
}

/**
 * Le micro lu par l'application elle-même (`AudioRecord`, 16 kHz mono 16 bits), en trames de
 * 32 ms. Les trames sont datées sur l'horloge monotone, depuis [origineMs].
 *
 * Un fil à priorité audio lit le micro sans attendre le calcul : les trames attendent dans une
 * file (30 s au plus) que [lire] les prenne. Sans lui, la reconnaissance et l'empreinte, en fin
 * de morceau, retardaient la lecture jusqu'à 1,4 s, au-delà du tampon d'`AudioRecord` (0,5 s) :
 * le son de ce moment-là était perdu.
 */
class SourceAudioMicro(
    source: SourceMicro,
    private val peripherique: AudioDeviceInfo?,
    private val origineMs: Long = SystemClock.elapsedRealtime(),
    private val tailleTrame: Int = 512,
) : SourceAudio {
    private val enregistreur: AudioRecord
    @Volatile
    private var ferme = false
    @Volatile
    private var lectureFinie = false
    private var echantillonsLus = 0L
    private var debutSourceMs = 0L
    @Volatile
    var micro: IdMicro = Micros.idMicro(peripherique)
        private set

    private val file = ArrayBlockingQueue<Trame>(CAPACITE_FILE)
    private val lecteur: Thread

    /** Trames jetées parce que la file était pleine (calcul en retard de plus de 30 s). */
    @Volatile
    var tramesPerdues = 0L
        private set

    // Ancrage sur l'horloge d'Android : la trame n° ancreTrame a été captée à ancreMs (horloge
    // de la session). Sans lui, on datait depuis startRecording(), alors que la capture démarre
    // plus tard : sur le XCover 7, tout était daté environ 1,1 s trop tôt, et la machine croyait
    // le silence plus long qu'il n'était.
    private val horodatage = AudioTimestamp()
    private var ancreTrame = -1L
    private var ancreMs = 0L
    private var lusALAncre = 0L
    private var finPrecedenteMs = Long.MIN_VALUE

    /** Retard de lecture : heure de lecture moins heure de capture, une fois ancré. */
    val retardLecture = MesureRetard()

    /** Retard de la capture sur startRecording(), mesuré au premier ancrage (pour le journal). */
    @Volatile
    var retardCaptureMs: Long? = null
        private set

    init {
        val minimum = AudioRecord.getMinBufferSize(FREQUENCE_HZ, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        enregistreur = creer(source.code, maxOf(minimum, FREQUENCE_HZ)) // tampon d'au moins une demi-seconde
        check(enregistreur.state == AudioRecord.STATE_INITIALIZED) { "Micro indisponible (source ${source.libelle})" }
        peripherique?.let { enregistreur.preferredDevice = it }
        enregistreur.startRecording()
        debutSourceMs = SystemClock.elapsedRealtime() - origineMs
        lecteur = Thread({ lireEnContinu() }, "micro-lecture").apply { start() }
    }

    private fun lireEnContinu() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        try {
            while (!ferme) {
                val trame = lireTrame() ?: break
                if (!file.offer(trame)) {
                    // Calcul en retard de 30 s : on jette la plus ancienne plutôt que de bloquer la lecture.
                    file.poll()
                    tramesPerdues++
                    file.offer(trame)
                }
            }
        } finally {
            lectureFinie = true
        }
    }

    @SuppressLint("MissingPermission") // la permission est demandée par l'écran avant
    private fun creer(source: Int, tailleOctets: Int) =
        AudioRecord(source, FREQUENCE_HZ, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, tailleOctets)

    /** Change de micro sans couper l'enregistrement (écouteur branché ou débranché). */
    fun choisir(d: AudioDeviceInfo?) {
        enregistreur.preferredDevice = d
        micro = Micros.idMicro(d)
    }

    val sessionAudio: Int get() = enregistreur.audioSessionId

    /** Prochaine trame de la file ; null quand le micro est fermé ou rendu. */
    override fun lire(): Trame? {
        while (!ferme) {
            file.poll(200, TimeUnit.MILLISECONDS)?.let { return it }
            if (lectureFinie) return file.poll()
        }
        return null
    }

    private fun lireTrame(): Trame? {
        val tampon = ShortArray(tailleTrame)
        var lus = 0
        while (lus < tailleTrame && !ferme) {
            val n = enregistreur.read(tampon, lus, tailleTrame - lus)
            if (n < 0) return null
            lus += n
        }
        if (lus == 0) return null
        // Tant que l'ancre manque (début de capture), on la redemande à chaque trame.
        if (ancreTrame < 0 || echantillonsLus - lusALAncre >= FREQUENCE_HZ * 2) ancrer()
        // Datée par sa position dans le flux, rapportée à l'ancre : ni la latence de lecture ni la
        // dérive entre l'horloge audio et celle du système (réancrée toutes les 2 s) ne s'y ajoutent.
        val calcule = if (ancreTrame >= 0) ancreMs + (echantillonsLus - ancreTrame) * 1000 / FREQUENCE_HZ
        else debutSourceMs + echantillonsLus * 1000 / FREQUENCE_HZ
        val debut = maxOf(calcule, finPrecedenteMs) // jamais en arrière après un réancrage
        echantillonsLus += lus
        val trame = Trame(debut, if (lus == tailleTrame) tampon else tampon.copyOf(lus), micro)
        finPrecedenteMs = trame.finMs
        if (ancreTrame >= 0) retardLecture.noter(SystemClock.elapsedRealtime() - origineMs - trame.finMs)
        return trame
    }

    private fun ancrer() {
        lusALAncre = echantillonsLus
        if (enregistreur.getTimestamp(horodatage, AudioTimestamp.TIMEBASE_BOOTTIME) != AudioRecord.SUCCESS) return
        ancreTrame = horodatage.framePosition
        ancreMs = horodatage.nanoTime / 1_000_000 - origineMs
        if (retardCaptureMs == null) retardCaptureMs = ancreMs - ancreTrame * 1000 / FREQUENCE_HZ - debutSourceMs
    }

    override fun close() {
        ferme = true
        try {
            enregistreur.stop()
        } catch (_: IllegalStateException) {
            // déjà arrêté
        }
        // read() rend la main après stop() : on attend le fil de lecture avant de libérer le micro.
        if (Thread.currentThread() !== lecteur) lecteur.join(500)
        enregistreur.release()
        file.clear()
    }

    companion object {
        /** 30 s de trames de 32 ms. */
        const val CAPACITE_FILE = 940
    }
}

/**
 * Retards en millisecondes, notés par un fil et lus par un autre : médiane des 128 derniers
 * (environ 4 s de trames) et maximum depuis la lecture précédente.
 */
class MesureRetard {
    private val derniers = LongArray(128)
    private var n = 0L
    private var maxDepuis = Long.MIN_VALUE

    @Synchronized
    fun noter(ms: Long) {
        derniers[(n++ % derniers.size).toInt()] = ms
        if (ms > maxDepuis) maxDepuis = ms
    }

    /** Médiane récente et maximum depuis l'appel précédent (remis à zéro), ou null avant 128 mesures. */
    @Synchronized
    fun relever(): Pair<Long, Long>? {
        if (n < derniers.size) return null
        val mediane = derniers.copyOf().also { it.sort() }[derniers.size / 2]
        return (mediane to maxDepuis).also { maxDepuis = Long.MIN_VALUE }
    }
}

/** Dossiers de l'application, accessibles par adb : `/sdcard/Android/data/io.github.thibautmn.anomie/files/`. */
class Dossiers(context: Context) {
    val racine: File = context.getExternalFilesDir(null) ?: context.filesDir
    // Créés par l'application : un dossier créé par adb n'est pas lisible par elle sur Android 11+.
    val modeles = File(racine, "modeles").apply { mkdirs() }
    val essais = File(racine, "essais").apply { mkdirs() }
    val enregistrements = File(racine, "enregistrements").apply { mkdirs() }
    val resultats = File(racine, "resultats").apply { mkdirs() }
    val journaux = File(racine, "journaux").apply { mkdirs() }
    val empreintes = File(racine, "empreintes").apply { mkdirs() }
    val proches = File(racine, "proches").apply { mkdirs() }

    fun seance(nom: String) = File(enregistrements, nom).apply { mkdirs() }
}
