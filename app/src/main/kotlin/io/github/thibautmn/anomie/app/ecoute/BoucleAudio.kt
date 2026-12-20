package io.github.thibautmn.anomie.app.ecoute

import android.content.Context
import android.media.AudioDeviceInfo
import android.os.SystemClock
import io.github.thibautmn.anomie.app.audio.Dossiers
import io.github.thibautmn.anomie.app.audio.EnregistreurMorceaux
import io.github.thibautmn.anomie.app.audio.MesureRetard
import io.github.thibautmn.anomie.app.audio.Micros
import io.github.thibautmn.anomie.app.audio.SourceAudioFichier
import io.github.thibautmn.anomie.app.audio.SourceAudioMicro
import io.github.thibautmn.anomie.app.audio.SourceMicro
import io.github.thibautmn.anomie.app.moteurs.CatalogueMoteurs
import io.github.thibautmn.anomie.app.moteurs.DetecteurSilero
import io.github.thibautmn.anomie.app.moteurs.EmpreinteSherpa
import io.github.thibautmn.anomie.app.moteurs.ModelesEmbarques
import io.github.thibautmn.anomie.app.reglages.Configuration
import io.github.thibautmn.anomie.core.audio.ChaineAudio
import io.github.thibautmn.anomie.core.audio.SourceAudio
import io.github.thibautmn.anomie.core.audio.SpeechToText
import io.github.thibautmn.anomie.core.evenements.Evenement
import io.github.thibautmn.anomie.core.voix.ReferencesVoix
import io.github.thibautmn.anomie.core.voix.TriVoix
import java.io.File

/**
 * Le fil de calcul : il charge les moteurs (Silero, empreinte, reconnaissance), prend les
 * trames du micro (lues par un autre fil, voir [SourceAudioMicro]) ou de fichiers WAV pendant
 * un essai, et fait passer chacune dans la [ChaineAudio] de `:core`. Les événements produits partent vers l'orchestrateur ([sortie]).
 *
 * Il surveille aussi le micro muet : Android donne des zéros exacts quand l'application n'a
 * pas le droit d'écouter (service redémarré depuis l'arrière-plan) ou qu'une autre application
 * a pris le micro. Après [MUET_MS] de zéros, [surMicroMuet] est appelé.
 */
class BoucleAudio(
    private val context: Context,
    private val dossiers: Dossiers,
    private val config: Configuration,
    private val references: ReferencesVoix,
    private val origineMs: Long,
    private val sortie: (Evenement) -> Unit,
    private val surMicroMuet: () -> Unit,
    /** Essai : fichiers joués à la place du micro. */
    private val essai: List<File> = emptyList(),
    private val pauseEssaiMs: Long = 20_000,
) {
    @Volatile
    private var arret = false
    @Volatile
    private var chaine: ChaineAudio? = null
    @Volatile
    private var ignorerJusquaMs = Long.MIN_VALUE
    @Volatile
    private var source: SourceAudio? = null
    private var fil: Thread? = null

    @Volatile
    var pret = false
        private set

    fun demarrer() {
        fil = Thread({ boucle() }, "micro").apply { start() }
    }

    /** Appelé par l'orchestrateur (autre fil) : effet `IgnorerMicro` de la machine. */
    fun ignorerJusqua(ms: Long) {
        ignorerJusquaMs = ms
        chaine?.ignorerJusqua(ms)
    }

    private fun maintenant() = SystemClock.elapsedRealtime() - origineMs

    private fun boucle() {
        val appli = config.appli
        var stt: SpeechToText? = null
        var empreinte: EmpreinteSherpa? = null
        var detecteur: DetecteurSilero? = null
        try {
            val t0 = SystemClock.elapsedRealtime()
            val copies = ModelesEmbarques.installer(context, dossiers.modeles)
            if (copies > 0) emettre(Evenement.Appli(maintenant(), "modeles_installes", "$copies fichiers copiés depuis l'APK"))
            val moteurStt = CatalogueMoteurs.creer(appli.moteur, dossiers.modeles).also { stt = it }
            val fichierEmpreinte = File(dossiers.modeles, "${appli.modeleEmpreinte}.onnx")
            empreinte = if (fichierEmpreinte.isFile) EmpreinteSherpa(fichierEmpreinte) else null
            val silero = DetecteurSilero(File(dossiers.modeles, "silero_vad.onnx"), appli.silero).also { detecteur = it }
            val enregistreur = if (appli.enregistrement) EnregistreurMorceaux(dossiers.enregistrements) else null
            val c = ChaineAudio(silero, moteurStt, empreinte, TriVoix(config.reglages.voix, references), config.reglages.chaine, enregistreur?.let { it::enregistrer })
            chaine = c
            c.ignorerJusqua(ignorerJusquaMs)
            // Arrêtée pendant le chargement (redémarrage) : surtout ne pas ouvrir le micro.
            if (arret) return
            emettre(Evenement.Appli(maintenant(), "moteurs_charges", "${moteurStt.nom}, empreinte ${empreinte?.modele ?: "absente"}, ${SystemClock.elapsedRealtime() - t0} ms"))

            val s = if (essai.isNotEmpty()) {
                SourceAudioFichier(essai, origineMs, pauseMs = pauseEssaiMs) { nom, t -> emettre(Evenement.Appli(t, "essai_fichier", nom)) }
            } else {
                SourceAudioMicro(SourceMicro.depuis(appli.sourceMicro), micropreferable(), origineMs)
            }
            source = s
            if (arret) return // arreter() a pu lire source avant son affectation : finally la ferme
            if (s is SourceAudioMicro) emettre(Evenement.MicroChange(maintenant(), s.micro))
            pret = true
            var zerosDepuis: Long? = null
            var muetSignale = false
            var retardNote = false
            var prochaineMesureMs = maintenant() + 10_000
            val retardTraitement = MesureRetard()
            val calculTrame = MesureRetard()
            var perduesSignalees = 0L
            var derniereMesureMs = Long.MIN_VALUE / 2
            while (!arret) {
                val trame = s.lire() ?: break
                if (s is SourceAudioMicro) {
                    val retard = maintenant() - trame.finMs
                    retardTraitement.noter(retard)
                    // Retard anormal : mesure anticipée, au plus une par minute.
                    val anormal = retard > ALERTE_RETARD_MS || s.tramesPerdues > perduesSignalees
                    if (anormal) prochaineMesureMs = minOf(prochaineMesureMs, derniereMesureMs + 60_000)
                }
                if (trame.echantillons.all { it.toInt() == 0 } && essai.isEmpty()) {
                    val debut = zerosDepuis ?: trame.debutMs.also { zerosDepuis = it }
                    if (!muetSignale && trame.finMs - debut >= MUET_MS) {
                        muetSignale = true
                        emettre(Evenement.Appli(maintenant(), "micro_muet", "${trame.finMs - debut} ms de zéros"))
                        surMicroMuet()
                    }
                } else {
                    if (muetSignale) emettre(Evenement.Appli(maintenant(), "micro_rendu"))
                    zerosDepuis = null
                    muetSignale = false
                }
                if (!retardNote && s is SourceAudioMicro) {
                    s.retardCaptureMs?.let {
                        retardNote = true
                        emettre(Evenement.Appli(maintenant(), "horloge_micro", "capture en retard de $it ms sur startRecording, corrigé"))
                    }
                }
                if (s is SourceAudioMicro && maintenant() >= prochaineMesureMs) {
                    // Retards entre la capture d'un son et sa lecture par le fil du micro, puis son
                    // traitement par la chaîne : le second s'ajoute à tous les délais (décision de
                    // blocage comprise). 10 s après l'ouverture, puis toutes les 10 min, ou dès
                    // qu'il dépasse 1 s (une fois par minute au plus) ; maximum depuis la mesure précédente.
                    val lecture = s.retardLecture.relever()
                    val traitement = retardTraitement.relever()
                    val calcul = calculTrame.relever()
                    if (lecture != null && traitement != null && calcul != null) {
                        derniereMesureMs = maintenant()
                        prochaineMesureMs = derniereMesureMs + 10 * 60_000
                        val perdues = s.tramesPerdues - perduesSignalees
                        perduesSignalees = s.tramesPerdues
                        emettre(
                            Evenement.Appli(
                                maintenant(), "retard_micro",
                                "lecture ${lecture.first} ms après la capture (médiane), ${lecture.second} ms au plus ; " +
                                    "traitement ${traitement.first} ms (médiane), ${traitement.second} ms au plus ; " +
                                    "calcul d'une trame de 32 ms : ${calcul.first} ms (médiane), ${calcul.second} ms au plus ; $perdues trames perdues",
                            ),
                        )
                    }
                }
                val avantCalcul = SystemClock.elapsedRealtime()
                val evenements = c.traiter(trame)
                calculTrame.noter(SystemClock.elapsedRealtime() - avantCalcul)
                for (e in evenements) emettre(e)
            }
        } catch (e: Throwable) {
            emettre(Evenement.Erreur(maintenant(), "micro", e.toString())) // sauf après l'arrêt (source fermée)
        } finally {
            pret = false
            source?.close()
            (stt as? AutoCloseable)?.close()
            empreinte?.close()
            detecteur?.close()
        }
    }

    /** Après l'arrêt, plus rien ne part vers l'orchestrateur : le journal de la séance est fermé. */
    private fun emettre(e: Evenement) {
        if (!arret) sortie(e)
    }

    fun micropreferable(): AudioDeviceInfo? =
        if (!config.appli.prefererEcouteur) null
        else Micros.entrees(context).firstOrNull { it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET || it.type == AudioDeviceInfo.TYPE_USB_HEADSET }

    /** Écouteur branché ou débranché : change de micro sans couper l'enregistrement. */
    fun choisirMicro() {
        val s = source as? SourceAudioMicro ?: return
        val avant = s.micro
        s.choisir(micropreferable())
        if (s.micro != avant) sortie(Evenement.MicroChange(maintenant(), s.micro))
    }

    val sessionAudio: Int? get() = (source as? SourceAudioMicro)?.sessionAudio

    fun arreter() {
        arret = true
        source?.close()
        // Court : appelé depuis le fil principal. Le micro est rendu dès la trame suivante ; une
        // boucle encore en chargement des modèles s'arrêtera seule, sans ouvrir le micro.
        fil?.join(1_000)
        fil = null
    }

    companion object {
        /** Zéros exacts pendant cette durée : le micro ne nous est pas donné. */
        const val MUET_MS = 3_000L

        /** Trame traitée plus d'une seconde après sa capture : noté au journal sans attendre. */
        const val ALERTE_RETARD_MS = 1_000L
    }
}
