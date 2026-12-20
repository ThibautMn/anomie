package io.github.thibautmn.anomie.app.synthese

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Bundle
import android.os.SystemClock
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import io.github.thibautmn.anomie.app.reglages.ReglagesAppli
import io.github.thibautmn.anomie.core.synthese.Enonce
import io.github.thibautmn.anomie.core.synthese.EtatSynthese
import io.github.thibautmn.anomie.core.synthese.TextToSpeech
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random
import android.speech.tts.TextToSpeech as TtsAndroid

/**
 * Synthèse vocale d'Android, en français : moteur de Google s'il est installé, sinon celui
 * du téléphone. Débit réglable (plutôt lent), volume de la sortie remonté s'il est trop bas.
 *
 * Préchauffage : la première phrase d'un moteur fraîchement ouvert met 3,8 s (Phase 2, § 3.4).
 * On synthétise donc un mot dans un fichier jeté à l'ouverture, puis à chaque début de parole
 * (au plus une fois par minute, avec le préchauffage du LLM).
 *
 * Sortie : celle d'Android (l'écouteur s'il est branché, sinon le haut-parleur). L'option
 * « les deux » viendra avec les réglages (Phase 5).
 */
class SyntheseAndroid(
    private val context: Context,
    private val reglages: ReglagesAppli,
    private val journal: (quoi: String, detail: String) -> Unit,
) : TextToSpeech {

    override val prendEnChargePhoneme: Boolean = false // SSML compris par Google, mais pas utilisé (syllabe écrite)

    private val suivis = ConcurrentHashMap<String, (EtatSynthese) -> Unit>()
    private val audio = context.getSystemService(AudioManager::class.java)
    // Flux « média » : le flux « assistant » a son propre volume (7/15 sur le XCover 7), que
    // l'application n'a pas le droit de régler. Les indices sortaient donc à moitié de volume.
    private val attributs = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()
    private val prechauffages = AtomicLong()

    /** Dernier usage du moteur (énoncé ou préchauffage), horloge elapsedRealtime. */
    @Volatile
    private var derniereActiviteMs = 0L
    private val ouverture = System.nanoTime()

    @Volatile
    private var pret = false
    private val tts: TtsAndroid

    private val ecouteur = object : UtteranceProgressListener() {
        override fun onStart(id: String) {
            suivis[id]?.invoke(EtatSynthese.Debut(id.toLongOrNull() ?: return))
        }

        override fun onDone(id: String) {
            if (id.startsWith(PRECHAUFFAGE)) return
            suivis.remove(id)?.invoke(EtatSynthese.Fin(id.toLongOrNull() ?: return))
        }

        override fun onStop(id: String, interrompu: Boolean) {
            suivis.remove(id)?.invoke(EtatSynthese.Fin(id.toLongOrNull() ?: return))
        }

        @Deprecated("Remplacée par onError(String, Int)")
        override fun onError(id: String) {
            suivis.remove(id)?.invoke(EtatSynthese.Erreur(id.toLongOrNull() ?: return, "erreur"))
        }

        override fun onError(id: String, code: Int) {
            if (id.startsWith(PRECHAUFFAGE)) {
                journal("synthese_prechauffage_erreur", "code $code")
                return
            }
            suivis.remove(id)?.invoke(EtatSynthese.Erreur(id.toLongOrNull() ?: return, "code $code"))
        }
    }

    init {
        var cree: TtsAndroid? = null
        val moteur = reglages.moteurSynthese?.takeIf { m -> moteursInstalles().contains(m) }
        cree = TtsAndroid(context, { statut -> ouvert(cree!!, statut) }, moteur)
        tts = cree
    }

    private fun moteursInstalles(): Set<String> {
        val intention = android.content.Intent(TtsAndroid.Engine.INTENT_ACTION_TTS_SERVICE)
        return context.packageManager.queryIntentServices(intention, 0).map { it.serviceInfo.packageName }.toSet()
    }

    private fun ouvert(t: TtsAndroid, statut: Int) {
        if (statut != TtsAndroid.SUCCESS) {
            journal("synthese_indisponible", "statut $statut")
            return
        }
        t.setOnUtteranceProgressListener(ecouteur)
        t.setAudioAttributes(attributs)
        t.setSpeechRate(reglages.debitSynthese)
        val francaises = t.voices.orEmpty().filter { it.locale.language == "fr" }
        val choisie = reglages.voix?.let { nom -> francaises.firstOrNull { it.name == nom } }
            ?: francaises.filter { !it.isNetworkConnectionRequired && it.locale.country == "FR" && TtsAndroid.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features }
                .sortedWith(compareBy<Voice>({ -it.quality }, { it.latency })).firstOrNull()
        if (choisie != null) t.voice = choisie else t.language = Locale.FRANCE
        pret = true
        val ms = (System.nanoTime() - ouverture) / 1_000_000
        journal("synthese_prete", "${t.defaultEngine}, voix ${t.voice?.name}, ouverte en $ms ms")
        prechauffer()
    }

    override fun prononcer(enonce: Enonce, suivi: (EtatSynthese) -> Unit) {
        if (!pret) {
            suivi(EtatSynthese.Erreur(enonce.id, "synthese_pas_prete"))
            return
        }
        remonterVolume()
        derniereActiviteMs = SystemClock.elapsedRealtime()
        val id = enonce.id.toString()
        suivis[id] = suivi
        val parametres = Bundle().apply { putFloat(TtsAndroid.Engine.KEY_PARAM_VOLUME, 1f) }
        val r = tts.speak(enonce.texte, TtsAndroid.QUEUE_FLUSH, parametres, id)
        if (r != TtsAndroid.SUCCESS) suivis.remove(id)?.invoke(EtatSynthese.Erreur(enonce.id, "speak $r"))
    }

    override fun arreter() {
        tts.stop()
    }

    /**
     * Synthèse dans un fichier jeté : charge la voix sans rien faire entendre. Google TTS la
     * décharge après un moment sans parler, et la recharger prend 2 s. Le texte change à chaque
     * fois (un nombre au hasard) : un texte fixe était servi par son cache, sans charger la voix.
     */
    fun prechauffer() {
        if (!pret) return
        derniereActiviteMs = SystemClock.elapsedRealtime()
        val f = File(context.cacheDir, "prechauffage.wav")
        tts.synthesizeToFile(Random.nextInt(100_000, 1_000_000).toString(), Bundle(), f, PRECHAUFFAGE + prechauffages.incrementAndGet())
    }

    /** Préchauffe si le moteur n'a pas servi depuis [apresMs] (appelé quand quelqu'un commence à parler). */
    fun prechaufferSiFroide(apresMs: Long) {
        if (SystemClock.elapsedRealtime() - derniereActiviteMs >= apresMs) prechauffer()
    }

    /** Le volume du flux de la synthèse remonte au minimum réglé (elle ne le réglera pas). */
    private fun remonterVolume() {
        val flux = AudioManager.STREAM_MUSIC // celui de USAGE_MEDIA
        val max = audio.getStreamMaxVolume(flux)
        val voulu = (max * reglages.volumeMinPourcent + 99) / 100
        val avant = audio.getStreamVolume(flux)
        if (avant >= voulu) return
        try {
            audio.setStreamVolume(flux, voulu, 0)
        } catch (e: SecurityException) {
            journal("volume_refuse", e.message ?: "")
            return
        }
        // Android peut refuser sans exception (il le dit seulement dans logcat) : on vérifie.
        val apres = audio.getStreamVolume(flux)
        journal(if (apres >= voulu) "volume_remonte" else "volume_refuse", "$avant → $apres sur $max")
    }

    fun fermer() {
        tts.stop()
        tts.shutdown()
    }

    private companion object {
        const val PRECHAUFFAGE = "prechauffage-"
    }
}
