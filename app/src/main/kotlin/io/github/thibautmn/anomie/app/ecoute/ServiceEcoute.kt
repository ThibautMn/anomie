package io.github.thibautmn.anomie.app.ecoute

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioRecordingConfiguration
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import androidx.core.app.ServiceCompat
import androidx.lifecycle.LifecycleService
import io.github.thibautmn.anomie.app.audio.Dossiers
import io.github.thibautmn.anomie.app.audio.Micros
import io.github.thibautmn.anomie.app.audio.SourceAudioMicro
import io.github.thibautmn.anomie.app.audio.SourceMicro
import io.github.thibautmn.anomie.app.labo.JournalLabo
import io.github.thibautmn.anomie.app.labo.LaboActivity
import io.github.thibautmn.anomie.app.labo.horodatage
import io.github.thibautmn.anomie.app.moteurs.CatalogueMoteurs
import io.github.thibautmn.anomie.app.moteurs.CreationEmpreinte
import io.github.thibautmn.anomie.app.moteurs.DetecteurSilero
import io.github.thibautmn.anomie.app.moteurs.EmpreinteSherpa
import io.github.thibautmn.anomie.core.audio.ChaineAudio
import io.github.thibautmn.anomie.core.evenements.CodecJsonl
import io.github.thibautmn.anomie.core.evenements.Evenement
import io.github.thibautmn.anomie.core.voix.ReglagesVoix
import io.github.thibautmn.anomie.core.voix.TriVoix
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.io.PrintWriter
import java.time.LocalDateTime
import java.util.Locale

/**
 * Écoute continue au premier plan (type microphone) : la vraie chaîne audio tourne sans fin
 * sur le micro, écrit le journal JSONL et relève la batterie et le temps de calcul toutes les
 * minutes. Sert à mesurer la consommation sur une journée et la tenue dans la durée.
 *
 * Sans LLM : la clé n'est pas sur le téléphone pendant la Phase 2 ; les blocages se mesurent
 * en rejouant le journal sur le PC.
 */
class ServiceEcoute : LifecycleService() {

    data class Etat(
        val actif: Boolean = false,
        val moteur: String = "",
        val debut: Long = 0,
        val dernierTexte: String = "",
        val derniereVoix: String = "",
        val morceaux: Int = 0,
        val micro: String = "",
        val cpuPourcent: Double = 0.0,
        val batterie: String = "",
        val erreur: String? = null,
    )

    private var fil: Thread? = null

    @Volatile
    private var arret = false
    private var verrou: PowerManager.WakeLock? = null
    private var source: SourceAudioMicro? = null
    private var journal: PrintWriter? = null
    private var batterie: PrintWriter? = null
    private val principal = Handler(Looper.getMainLooper())
    private var origine = 0L
    private var cpuOrigineMs = 0L

    private val audio by lazy { getSystemService(AudioManager::class.java) }

    private val rappelPeripheriques = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(ajoutes: Array<out AudioDeviceInfo>) = choisirMicro()
        override fun onAudioDevicesRemoved(retires: Array<out AudioDeviceInfo>) = choisirMicro()
    }

    private val rappelEnregistrement = object : AudioManager.AudioRecordingCallback() {
        override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>) {
            if (Build.VERSION.SDK_INT < 29) return
            val session = source?.sessionAudio ?: return
            val silencie = configs.firstOrNull { it.clientAudioSessionId == session }?.isClientSilenced ?: return
            ecrire(Evenement.MicroSilencie(maintenant(), silencie))
            JournalLabo.ecrire("Micro ${if (silencie) "silencié par Android (une autre application l'a pris)" else "rendu"}")
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (intent?.action == ACTION_ARRETER) {
            arreter()
            return START_NOT_STICKY
        }
        if (fil != null) return START_STICKY
        val moteur = intent?.getStringExtra(EXTRA_MOTEUR) ?: "vosk"
        demarrerPremierPlan()
        demarrer(moteur)
        return START_STICKY
    }

    private fun demarrerPremierPlan() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CANAL, "Écoute", NotificationManager.IMPORTANCE_LOW))
        val ouvrir = PendingIntent.getActivity(this, 0, Intent(this, LaboActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(this, CANAL)
            .setContentTitle("Anomie écoute")
            .setContentText("Écoute continue (labo)")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(ouvrir)
            .setOngoing(true)
            .build()
        ServiceCompat.startForeground(this, 1, notification, if (Build.VERSION.SDK_INT >= 30) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0)
    }

    private fun demarrer(moteur: String) {
        val dossiers = Dossiers(this)
        val nom = "ecoute-${horodatage()}-$moteur"
        journal = PrintWriter(File(dossiers.journaux, "$nom.jsonl").bufferedWriter(), true)
        batterie = PrintWriter(File(dossiers.journaux, "$nom.batterie.tsv").bufferedWriter(), true).apply {
            println("heure\tsecondes\tniveau_pourcent\ten_charge\ttemperature_dixiemes\tcourant_ua\tcpu_ms\tcpu_pourcent_d_un_coeur\tmorceaux")
        }
        verrou = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "anomie:ecoute").apply { acquire() }
        origine = SystemClock.elapsedRealtime()
        cpuOrigineMs = Process.getElapsedCpuTime()
        arret = false
        _etat.value = Etat(actif = true, moteur = moteur, debut = System.currentTimeMillis())
        ecrire(Evenement.Session(0, LocalDateTime.now().toString(), "labo-0.2", infos = mapOf("moteur" to moteur, "appareil" to "${Build.MANUFACTURER} ${Build.MODEL}", "android" to Build.VERSION.RELEASE)))
        audio.registerAudioDeviceCallback(rappelPeripheriques, principal)
        if (Build.VERSION.SDK_INT >= 29) audio.registerAudioRecordingCallback(rappelEnregistrement, principal)
        fil = Thread({ boucle(dossiers, moteur) }, "ecoute").apply { start() }
        principal.post(object : Runnable {
            override fun run() {
                if (arret) return
                releverBatterie()
                principal.postDelayed(this, RELEVE_MS)
            }
        })
        JournalLabo.ecrire("Écoute continue démarrée ($moteur) → ${dossiers.journaux.path}/$nom.jsonl")
    }

    private fun boucle(dossiers: Dossiers, moteur: String) {
        try {
            val modeleEmpreinte = CatalogueMoteurs.empreinteParDefaut
            val references = CreationEmpreinte.charger(dossiers, modeleEmpreinte)
            if (references.parMicro.isEmpty()) JournalLabo.ecrire("Pas d'empreinte : toutes les voix seront « inconnue » (mode prudent)")
            val stt = CatalogueMoteurs.creer(moteur, dossiers.modeles)
            val empreinte = EmpreinteSherpa(File(dossiers.modeles, "$modeleEmpreinte.onnx"))
            val detecteur = DetecteurSilero(File(dossiers.modeles, "silero_vad.onnx"))
            val s = SourceAudioMicro(SourceMicro.RECONNAISSANCE, micropreferable(), origine)
            source = s
            ecrire(Evenement.MicroChange(maintenant(), s.micro))
            _etat.update { it.copy(micro = s.micro.valeur) }
            val chaine = ChaineAudio(detecteur, stt, empreinte, TriVoix(ReglagesVoix(), references))
            try {
                while (!arret) {
                    val trame = s.lire() ?: break
                    for (e in chaine.traiter(trame)) {
                        ecrire(e)
                        if (e is Evenement.Morceau) {
                            _etat.update { it.copy(dernierTexte = e.texte, derniereVoix = "${e.voix}" + (e.ressemblance?.let { r -> " (%.2f)".format(Locale.FRANCE, r) } ?: ""), morceaux = it.morceaux + 1) }
                        }
                    }
                }
            } finally {
                s.close()
                (stt as? AutoCloseable)?.close()
                empreinte.close()
                detecteur.close()
            }
        } catch (e: Throwable) {
            JournalLabo.ecrire("Écoute arrêtée sur erreur : $e")
            _etat.update { it.copy(erreur = e.toString()) }
        }
    }

    private fun micropreferable(): AudioDeviceInfo? =
        Micros.entrees(this).firstOrNull { it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET || it.type == AudioDeviceInfo.TYPE_USB_HEADSET }

    private fun choisirMicro() {
        val s = source ?: return
        val d = micropreferable()
        val avant = s.micro
        s.choisir(d)
        if (s.micro != avant) {
            ecrire(Evenement.MicroChange(maintenant(), s.micro))
            _etat.update { it.copy(micro = s.micro.valeur) }
            JournalLabo.ecrire("Micro : ${s.micro}")
        }
    }

    private fun releverBatterie() {
        val i = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return
        val niveau = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) * 100 / i.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        val enCharge = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
        val temperature = i.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0)
        val courant = getSystemService(BatteryManager::class.java).getLongProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
        val secondes = (SystemClock.elapsedRealtime() - origine) / 1000
        val cpu = Process.getElapsedCpuTime() - cpuOrigineMs
        val pourcent = if (secondes > 0) cpu / 10.0 / secondes else 0.0
        batterie?.println("${LocalDateTime.now().withNano(0)}\t$secondes\t$niveau\t${if (enCharge) "oui" else "non"}\t$temperature\t$courant\t$cpu\t${"%.1f".format(Locale.ROOT, pourcent)}\t${_etat.value.morceaux}")
        _etat.update { it.copy(cpuPourcent = pourcent, batterie = "$niveau %${if (enCharge) " (en charge)" else ""}") }
    }

    private fun maintenant() = SystemClock.elapsedRealtime() - origine

    @Synchronized
    private fun ecrire(e: Evenement) {
        journal?.println(CodecJsonl.encoder(e))
    }

    private fun arreter() {
        arret = true
        source?.close()
        fil?.join(3_000)
        fil = null
        releverBatterie()
        audio.unregisterAudioDeviceCallback(rappelPeripheriques)
        if (Build.VERSION.SDK_INT >= 29) audio.unregisterAudioRecordingCallback(rappelEnregistrement)
        journal?.close()
        batterie?.close()
        verrou?.takeIf { it.isHeld }?.release()
        _etat.update { it.copy(actif = false) }
        JournalLabo.ecrire("Écoute continue arrêtée")
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        if (!arret) arreter()
        super.onDestroy()
    }

    companion object {
        const val ACTION_ARRETER = "arreter"
        const val EXTRA_MOTEUR = "moteur"
        private const val CANAL = "ecoute"
        private const val RELEVE_MS = 60 * 1000L

        private val _etat = MutableStateFlow(Etat())
        val etat: StateFlow<Etat> = _etat

        fun demarrer(context: Context, moteur: String) {
            context.startForegroundService(Intent(context, ServiceEcoute::class.java).putExtra(EXTRA_MOTEUR, moteur))
        }

        fun arreter(context: Context) {
            context.startService(Intent(context, ServiceEcoute::class.java).setAction(ACTION_ARRETER))
        }
    }
}
