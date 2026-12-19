package io.github.thibautmn.anomie.app.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.SystemClock
import io.github.thibautmn.anomie.core.audio.FREQUENCE_HZ
import io.github.thibautmn.anomie.core.audio.IdMicro
import io.github.thibautmn.anomie.core.audio.SourceAudio
import io.github.thibautmn.anomie.core.audio.Trame
import java.io.File

/** Sources d'enregistrement comparées : sans traitement si possible (pas de gain automatique). */
enum class SourceMicro(val code: Int, val libelle: String) {
    RECONNAISSANCE(MediaRecorder.AudioSource.VOICE_RECOGNITION, "VOICE_RECOGNITION"),
    BRUT(MediaRecorder.AudioSource.UNPROCESSED, "UNPROCESSED"),
    MICRO(MediaRecorder.AudioSource.MIC, "MIC"),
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
    private var echantillonsLus = 0L
    private var debutSourceMs = 0L
    var micro: IdMicro = Micros.idMicro(peripherique)
        private set

    init {
        val minimum = AudioRecord.getMinBufferSize(FREQUENCE_HZ, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        enregistreur = creer(source.code, maxOf(minimum, FREQUENCE_HZ)) // tampon d'au moins une demi-seconde
        check(enregistreur.state == AudioRecord.STATE_INITIALIZED) { "Micro indisponible (source ${source.libelle})" }
        peripherique?.let { enregistreur.preferredDevice = it }
        enregistreur.startRecording()
        debutSourceMs = SystemClock.elapsedRealtime() - origineMs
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

    override fun lire(): Trame? {
        if (ferme) return null
        val tampon = ShortArray(tailleTrame)
        var lus = 0
        while (lus < tailleTrame && !ferme) {
            val n = enregistreur.read(tampon, lus, tailleTrame - lus)
            if (n < 0) return null
            lus += n
        }
        if (lus == 0) return null
        // Datée par le nombre d'échantillons lus depuis l'ouverture du micro, sur l'horloge de la
        // session (origineMs) : pas de dérive due à la latence de lecture.
        val debut = debutSourceMs + echantillonsLus * 1000 / FREQUENCE_HZ
        echantillonsLus += lus
        return Trame(debut, if (lus == tailleTrame) tampon else tampon.copyOf(lus), micro)
    }

    override fun close() {
        ferme = true
        try {
            enregistreur.stop()
        } catch (_: IllegalStateException) {
            // déjà arrêté
        }
        enregistreur.release()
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

    fun seance(nom: String) = File(enregistrements, nom).apply { mkdirs() }
}
