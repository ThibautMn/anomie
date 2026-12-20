package io.github.thibautmn.anomie.app.ecoute

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioRecordingConfiguration
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.lifecycle.LifecycleService
import io.github.thibautmn.anomie.app.accueil.AccueilActivity
import io.github.thibautmn.anomie.app.audio.Dossiers
import io.github.thibautmn.anomie.app.journal.JournalJsonl
import io.github.thibautmn.anomie.app.moteurs.CreationEmpreinte
import io.github.thibautmn.anomie.app.reglages.Configuration
import io.github.thibautmn.anomie.app.reglages.ReglagesAppli
import io.github.thibautmn.anomie.app.securite.ConfigTelephone
import io.github.thibautmn.anomie.app.synthese.SyntheseAndroid
import io.github.thibautmn.anomie.core.conversation.Ecran
import io.github.thibautmn.anomie.core.conversation.MachineConversation
import io.github.thibautmn.anomie.core.conversation.TypeBouton
import io.github.thibautmn.anomie.core.evenements.CodecJsonl
import io.github.thibautmn.anomie.core.evenements.Evenement
import io.github.thibautmn.anomie.core.prompt.ConstructeurPrompt
import io.github.thibautmn.anomie.core.prompt.ContexteExterne
import io.github.thibautmn.anomie.core.prompt.SourceContexte
import io.github.thibautmn.anomie.core.voix.ReferencesVoix
import io.github.thibautmn.anomie.llm.ClientMammouth
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.time.LocalDateTime

/**
 * Écoute permanente : service au premier plan de type microphone, démarré par l'écran
 * d'accueil (Android interdit d'ouvrir le micro depuis l'arrière-plan). Il assemble la boucle
 * audio, l'orchestrateur (machine de conversation, LLM, synthèse) et le journal.
 *
 * Reprise : redémarré par Android après un arrêt du processus (`START_STICKY`), il est en
 * arrière-plan et n'a pas le micro. Il ramène alors l'écran d'accueil au premier plan (permission
 * « Afficher par-dessus les autres applications »), qui le relance avec le micro. Même chose
 * si le micro ne rend que des zéros.
 */
class ServiceEcoute : LifecycleService() {

    /** Ce que l'écran d'accueil et l'atelier affichent. */
    data class Etat(
        val actif: Boolean = false,
        val pret: Boolean = false,
        val moteur: String = "",
        val micro: String = "",
        val empreinte: String = "",
        val llm: String = "",
        val essai: Boolean = false,
        val morceaux: Int = 0,
        val blocages: Int = 0,
        val derniereLatenceMs: Long? = null,
        val dernierTexte: String = "",
        val derniereVoix: String = "",
        val journal: String = "",
        val cpuPourcent: Double = 0.0,
        val batterie: String = "",
        val erreur: String? = null,
    )

    /** Ce que montre l'écran d'accueil : rien, ou le mot en très gros, avec la photo s'il s'agit d'un proche. */
    data class Affichage(val mot: String? = null, val photo: File? = null)

    private var boucle: BoucleAudio? = null
    private var orchestrateur: Orchestrateur? = null
    private var synthese: SyntheseAndroid? = null
    private var journal: JournalJsonl? = null
    private var releve: ReleveBatterie? = null
    private var verrou: PowerManager.WakeLock? = null
    private var config: Configuration? = null
    private var essai: List<File> = emptyList()
    private var pauseEssaiMs = 20_000L
    private var origine = 0L
    private var dernierRetourAccueil = 0L
    private val principal = Handler(Looper.getMainLooper())
    private val audio by lazy { getSystemService(AudioManager::class.java) }
    private val dossiers by lazy { Dossiers(this) }

    private val rappelPeripheriques = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(ajoutes: Array<out AudioDeviceInfo>) {
            boucle?.choisirMicro()
        }

        override fun onAudioDevicesRemoved(retires: Array<out AudioDeviceInfo>) {
            boucle?.choisirMicro()
        }
    }

    private val rappelEnregistrement = object : AudioManager.AudioRecordingCallback() {
        override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>) {
            if (Build.VERSION.SDK_INT < 29) return
            val session = boucle?.sessionAudio ?: return
            val silencie = configs.firstOrNull { it.clientAudioSessionId == session }?.isClientSilenced ?: return
            orchestrateur?.evenementAudio(Evenement.MicroSilencie(maintenant(), silencie))
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (intent?.action == ACTION_ARRETER) {
            arreter()
            return START_NOT_STICKY
        }
        if (intent == null) {
            // Redémarré par Android après l'arrêt du processus : depuis l'arrière-plan, sans micro.
            Log.i(ETIQUETTE, "Service redémarré par le système : retour à l'écran d'accueil")
            if (!passerAuPremierPlan()) {
                ramenerAccueil()
                stopSelf()
                return START_NOT_STICKY
            }
            // On écoute quand même (le micro sera peut-être donné), et l'écran d'accueil relancera l'écoute.
            relancerAuProchainAppel = true
            if (boucle == null) demarrer()
            ramenerAccueil()
            return START_STICKY
        }
        val nouvelEssai = intent.getStringExtra(EXTRA_ESSAI)?.let { fichiersEssai(it) }.orEmpty()
        if (!passerAuPremierPlan()) return START_NOT_STICKY
        when {
            boucle == null -> {
                essai = nouvelEssai
                pauseEssaiMs = intent.getLongExtra(EXTRA_PAUSE_MS, 20_000)
                demarrer()
            }
            // Appelé depuis l'écran d'accueil visible : si le micro était muet, on le rouvre maintenant.
            micromuet || relancerAuProchainAppel || nouvelEssai.isNotEmpty() || intent.getBooleanExtra(EXTRA_RELANCER, false) -> {
                relancerAuProchainAppel = false
                arreterEcoute()
                essai = nouvelEssai
                pauseEssaiMs = intent.getLongExtra(EXTRA_PAUSE_MS, 20_000)
                demarrer()
            }
        }
        return START_STICKY
    }

    @Volatile
    private var micromuet = false

    /** Redémarré par le système, depuis l'arrière-plan : le prochain démarrage depuis l'écran d'accueil relance l'écoute. */
    private var relancerAuProchainAppel = false

    private fun passerAuPremierPlan(): Boolean = try {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CANAL, "Écoute", NotificationManager.IMPORTANCE_LOW))
        val ouvrir = PendingIntent.getActivity(this, 0, Intent(this, AccueilActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(this, CANAL)
            .setContentTitle("Anomie écoute")
            .setContentText("Aide à trouver les mots")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(ouvrir)
            .setOngoing(true)
            .build()
        ServiceCompat.startForeground(this, 1, notification, if (Build.VERSION.SDK_INT >= 30) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0)
        true
    } catch (e: Exception) {
        Log.w(ETIQUETTE, "Premier plan refusé : $e")
        _etat.update { it.copy(erreur = "premier plan refusé : ${e.javaClass.simpleName}") }
        false
    }

    private fun fichiersEssai(chemin: String): List<File> {
        val f = File(chemin)
        return if (f.isDirectory) f.listFiles().orEmpty().filter { it.extension == "wav" }.sorted() else listOf(f).filter { it.isFile }
    }

    private fun maintenant() = SystemClock.elapsedRealtime() - origine

    private fun demarrer() {
        micromuet = false
        origine = SystemClock.elapsedRealtime()
        val importe = ConfigTelephone.importer(this)
        val c = Configuration.lire(dossiers)
        config = c
        val telephone = try {
            ConfigTelephone.charger(this)
        } catch (e: Exception) {
            Log.w(ETIQUETTE, "Configuration du LLM illisible : ${e.javaClass.simpleName}")
            null
        }
        val references = empreintes(c)
        val descriptionEmpreinte = if (references.parMicro.isEmpty()) "aucune (mode prudent)" else "${c.appli.empreinte} : ${references.parMicro.keys.joinToString()}"
        val descriptionLlm = telephone?.let { "${it.llm.modele}, repli ${it.modeleRepli ?: "aucun"}" } ?: "non configuré"

        val j = JournalJsonl(dossiers.journaux, { t, suite ->
            Evenement.Session(
                t, JournalJsonl.heureReelle(), VERSION, c.reglages.enJson(),
                mapOf(
                    "appli" to CodecJsonl.json.encodeToString(ReglagesAppli.serializer(), c.appli),
                    "appareil" to "${Build.MANUFACTURER} ${Build.MODEL}",
                    "android" to Build.VERSION.RELEASE,
                    "empreinte" to descriptionEmpreinte,
                    "llm" to descriptionLlm,
                    "proches" to c.proches.size.toString(),
                    "essai" to essai.joinToString { it.name },
                    "suite" to suite.toString(),
                ),
            )
        })
        journal = j
        val s = SyntheseAndroid(this, c.appli) { quoi, detail -> orchestrateur?.noter { t -> Evenement.Appli(t, quoi, detail) } }
        synthese = s
        val machine = MachineConversation(
            c.reglages,
            ConstructeurPrompt(ConstructeurPrompt.gabaritPrediction(), c.reglages.prompt, c.reglages.prediction),
            SourceContexte { ContexteExterne(heureLocale = LocalDateTime.now(), proches = c.prochesPrompt) },
        )
        val o = Orchestrateur(
            machine = machine,
            horloge = ::maintenant,
            llm = telephone?.let { ClientMammouth(it.llm) },
            config = telephone,
            synthese = s,
            prechaufferSynthese = s::prechauffer,
            reveillerSynthese = { s.prechaufferSiFroide(SYNTHESE_FROIDE_MS) },
            journal = ::journaliser,
            ignorerMicro = { ms -> boucle?.ignorerJusqua(ms) },
            surEcran = ::afficher,
            surPhase = { p -> _phase.value = p },
        )
        orchestrateur = o
        o.demarrer()
        o.noter { t -> Evenement.Appli(t, "demarrage", "version $VERSION") }
        importe?.let { m -> o.noter { t -> Evenement.Appli(t, "configuration", m) } }
        c.erreurs.forEach { m -> o.noter { t -> Evenement.Erreur(t, "configuration", m) } }
        if (telephone == null) o.noter { t -> Evenement.Appli(t, "llm_absent", "aucune configuration : aucun indice ne sera donné") }

        val b = BoucleAudio(this, dossiers, c, references, origine, o::evenementAudio, ::surMicroMuet, essai, pauseEssaiMs)
        boucle = b
        b.demarrer()
        audio.registerAudioDeviceCallback(rappelPeripheriques, principal)
        if (Build.VERSION.SDK_INT >= 29) audio.registerAudioRecordingCallback(rappelEnregistrement, principal)
        verrou = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "anomie:ecoute").apply { acquire() }
        releve = ReleveBatterie(this, dossiers.journaux, c.appli.releveBatterieMs) { cpu, batterie ->
            _etat.update { it.copy(cpuPourcent = cpu, batterie = batterie) }
        }.also { it.demarrer() }
        _etat.value = Etat(
            actif = true, moteur = c.appli.moteur, empreinte = descriptionEmpreinte, llm = descriptionLlm,
            essai = essai.isNotEmpty(), journal = j.fichierCourant?.name.orEmpty(),
        )
        Log.i(ETIQUETTE, "Écoute démarrée : ${c.appli.moteur}, empreinte $descriptionEmpreinte, LLM $descriptionLlm" + if (essai.isNotEmpty()) ", essai ${essai.size} fichiers" else "")
    }

    /** Les empreintes qui valent « elle » ([io.github.thibautmn.anomie.app.reglages.ReglagesAppli.empreinte]). */
    private fun empreintes(c: Configuration): ReferencesVoix =
        CreationEmpreinte.charger(dossiers, c.appli.modeleEmpreinte, qui = c.appli.empreinte)

    private fun journaliser(e: Evenement) {
        journal?.ecrire(e)
        when (e) {
            is Evenement.Morceau -> _etat.update {
                it.copy(morceaux = it.morceaux + 1, dernierTexte = e.texte, derniereVoix = e.voix.name.lowercase() + (e.ressemblance?.let { r -> " %.2f".format(r) } ?: ""))
            }
            is Evenement.Blocage -> _etat.update { it.copy(blocages = it.blocages + 1) }
            is Evenement.SyntheseDebut -> e.latenceBlocageMs?.let { l -> _etat.update { it.copy(derniereLatenceMs = l) } }
            is Evenement.MicroChange -> _etat.update { it.copy(micro = e.micro.valeur, pret = true) }
            is Evenement.Appli -> if (e.quoi == "moteurs_charges") _etat.update { it.copy(pret = true) }
            is Evenement.Erreur -> _etat.update { it.copy(erreur = "${e.ou} : ${e.message}") }
            else -> Unit
        }
        if (e is Evenement.Session) _etat.update { it.copy(journal = journal?.fichierCourant?.name.orEmpty()) }
    }

    private fun afficher(ecran: Ecran) {
        when (ecran) {
            Ecran.Vide -> _affichage.value = Affichage()
            is Ecran.Mot -> {
                _affichage.value = Affichage(ecran.mot, config?.photoPour(ecran.mot))
                allumerEcran()
            }
        }
    }

    /** Le mot affiché allume l'écran quelques secondes (la voix suffit, l'image aide). */
    @Suppress("DEPRECATION") // SCREEN_BRIGHT_WAKE_LOCK : seul moyen d'allumer l'écran depuis un service
    private fun allumerEcran() {
        val duree = config?.appli?.ecranAllumeMs ?: return
        getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP, "anomie:mot")
            .acquire(duree)
    }

    private fun surMicroMuet() {
        if (essai.isNotEmpty()) return
        micromuet = true
        principal.post { ramenerAccueil() }
    }

    /** Ramène l'écran d'accueil, qui relancera l'écoute avec le micro (au plus une fois par minute). */
    private fun ramenerAccueil() {
        val t = SystemClock.elapsedRealtime()
        if (t - dernierRetourAccueil < 60_000) return
        dernierRetourAccueil = t
        try {
            startActivity(Intent(this, AccueilActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
            orchestrateur?.noter { tt -> Evenement.Appli(tt, "retour_accueil") }
        } catch (e: Exception) {
            orchestrateur?.noter { tt -> Evenement.Erreur(tt, "retour_accueil", e.toString()) }
        }
    }

    private fun arreterEcoute(raison: String = "") {
        orchestrateur?.noter { t -> Evenement.Appli(t, "arret", raison) }
        boucle?.arreter()
        boucle = null
        // Laisse l'orchestrateur écrire ses dernières lignes.
        Thread.sleep(100)
        orchestrateur?.arreter()
        orchestrateur = null
        synthese?.fermer()
        synthese = null
        releve?.arreter()
        releve = null
        journal?.close()
        journal = null
        try {
            audio.unregisterAudioDeviceCallback(rappelPeripheriques)
            if (Build.VERSION.SDK_INT >= 29) audio.unregisterAudioRecordingCallback(rappelEnregistrement)
        } catch (_: Exception) {
            // pas enregistrés
        }
        verrou?.takeIf { it.isHeld }?.release()
        verrou = null
        _affichage.value = Affichage()
    }

    private fun arreter() {
        arreterEcoute("demande")
        _etat.update { it.copy(actif = false, pret = false) }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        instance = null
        if (boucle != null) arreterEcoute()
        _etat.update { it.copy(actif = false, pret = false) }
        super.onDestroy()
    }

    companion object {
        const val VERSION = "0.3.0"
        const val ACTION_ARRETER = "arreter"
        const val EXTRA_ESSAI = "essai"
        const val EXTRA_PAUSE_MS = "pause_ms"
        const val EXTRA_RELANCER = "relancer"
        const val ETIQUETTE = "anomie"
        private const val CANAL = "ecoute"

        private val _etat = MutableStateFlow(Etat())
        val etat: StateFlow<Etat> = _etat

        /** Sans énoncé ni préchauffage depuis 30 s, la synthèse est préchauffée au début de toute parole. */
        private const val SYNTHESE_FROIDE_MS = 30_000L

        private val _affichage = MutableStateFlow(Affichage())
        val affichage: StateFlow<Affichage> = _affichage

        /** Labo : montre un mot (avec la photo s'il désigne un proche) sans passer par la conversation. */
        fun montrerPourEssai(mot: String?) {
            _affichage.value = if (mot == null) Affichage() else Affichage(mot, instance?.config?.photoPour(mot))
        }

        private val _phase = MutableStateFlow(MachineConversation.Phase.ECOUTE)
        val phase: StateFlow<MachineConversation.Phase> = _phase

        @Volatile
        private var instance: ServiceEcoute? = null

        /** Bouton Oui, Non / autre ou Stop de l'écran d'accueil. */
        fun bouton(b: TypeBouton) {
            instance?.orchestrateur?.bouton(b)
        }

        /** Démarre l'écoute, ou la relance ; efface un arrêt demandé. */
        fun demarrer(context: Context, essai: String? = null, pauseMs: Long? = null, relancer: Boolean = false) {
            noterArretVoulu(context, false)
            val i = Intent(context, ServiceEcoute::class.java)
            essai?.let { i.putExtra(EXTRA_ESSAI, it) }
            pauseMs?.let { i.putExtra(EXTRA_PAUSE_MS, it) }
            if (relancer) i.putExtra(EXTRA_RELANCER, true)
            context.startForegroundService(i)
        }

        /** L'écran d'accueil visible : démarre l'écoute, sauf si on l'a arrêtée exprès. */
        fun demarrerSaufArretVoulu(context: Context) {
            if (!arretVoulu(context)) demarrer(context)
        }

        /**
         * [voulu] : arrêt demandé (bouton Pause, atelier, labo). L'écran d'accueil ne relance
         * plus l'écoute, jusqu'à « Écouter » ou au prochain démarrage du téléphone : une pause
         * oubliée ne la laisse pas sans écoute. Sinon (labo), l'écoute reprend au retour à l'accueil.
         */
        fun arreter(context: Context, voulu: Boolean) {
            if (voulu) noterArretVoulu(context, true)
            context.startService(Intent(context, ServiceEcoute::class.java).setAction(ACTION_ARRETER))
        }

        private const val PREFERENCES = "ecoute"
        private const val CLE_ARRET_VOULU = "arret_voulu_au_demarrage"
        private const val AUCUN = Int.MIN_VALUE

        /** Numéro du démarrage du téléphone (-1 si Android ne le donne pas). */
        private fun numeroDemarrage(context: Context): Int =
            Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)

        fun arretVoulu(context: Context): Boolean {
            val note = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).getInt(CLE_ARRET_VOULU, AUCUN)
            return note != AUCUN && note == numeroDemarrage(context)
        }

        private fun noterArretVoulu(context: Context, oui: Boolean) {
            val p = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).edit()
            if (oui) p.putInt(CLE_ARRET_VOULU, numeroDemarrage(context)) else p.remove(CLE_ARRET_VOULU)
            p.apply()
        }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
    }
}
