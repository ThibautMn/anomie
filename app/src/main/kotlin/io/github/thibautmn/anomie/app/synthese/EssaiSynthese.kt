package io.github.thibautmn.anomie.app.synthese

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import io.github.thibautmn.anomie.app.audio.Dossiers
import io.github.thibautmn.anomie.app.labo.horodatage
import io.github.thibautmn.anomie.app.moteurs.SttVosk
import io.github.thibautmn.anomie.app.moteurs.TramesWav
import io.github.thibautmn.anomie.core.audio.FREQUENCE_HZ
import io.github.thibautmn.anomie.core.audio.FormatWav
import io.github.thibautmn.anomie.core.audio.ResultatStt
import io.github.thibautmn.anomie.core.conversation.ReglagesIndices
import io.github.thibautmn.anomie.core.indices.PlanificateurIndices
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume
import kotlin.math.sqrt

/** Un début de mot à vérifier, avec le mot dont il vient (liste `debuts.tsv` du banc des modèles). */
data class DebutAVerifier(val debut: String, val mot: String)

/**
 * Essai de la synthèse vocale du téléphone :
 * 1. moteurs et voix françaises installés, voix choisie (hors ligne, meilleure qualité) ;
 * 2. latence entre `speak` et le début du son, à froid puis à chaud ;
 * 3. liste de contrôle des débuts : chaque début est synthétisé dans un fichier sous la forme
 *    que prononcera l'application (« far… »), puis mesuré (durée de la partie sonore) et
 *    retranscrit par Vosk. Un début épelé (« K, W, A ») dure bien plus longtemps qu'une syllabe
 *    et se retranscrit en plusieurs mots : ces cas sont marqués à écouter ;
 * 4. SSML `<phoneme>` : quelques débuts avec et sans balise, pour savoir si le moteur la suit.
 */
class EssaiSynthese(private val context: Context, private val dossiers: Dossiers, private val log: (String) -> Unit) {

    private val suffixeDebut = ReglagesIndices().suffixeDebut

    private class Suivi(val envoiNs: Long) {
        var debutSyntheseNs = 0L
        var premierSonNs = 0L
        var debutLectureNs = 0L
        val fin = CompletableDeferred<String?>()
    }

    private val suivis = ConcurrentHashMap<String, Suivi>()

    private val ecouteur = object : UtteranceProgressListener() {
        override fun onBeginSynthesis(id: String, frequence: Int, format: Int, canaux: Int) {
            suivis[id]?.let { if (it.debutSyntheseNs == 0L) it.debutSyntheseNs = System.nanoTime() }
        }

        override fun onAudioAvailable(id: String, audio: ByteArray) {
            suivis[id]?.let { if (it.premierSonNs == 0L) it.premierSonNs = System.nanoTime() }
        }

        override fun onStart(id: String) {
            suivis[id]?.let { if (it.debutLectureNs == 0L) it.debutLectureNs = System.nanoTime() }
        }

        override fun onDone(id: String) {
            suivis[id]?.fin?.complete(null)
        }

        @Deprecated("Remplacée par onError(String, Int)")
        override fun onError(id: String) {
            suivis[id]?.fin?.complete("erreur")
        }

        override fun onError(id: String, code: Int) {
            suivis[id]?.fin?.complete("erreur $code")
        }
    }

    private suspend fun ouvrir(moteur: String? = null): Pair<TextToSpeech, Long> {
        val t0 = System.nanoTime()
        var tts: TextToSpeech? = null
        val statut = suspendCancellableCoroutine { suite ->
            tts = TextToSpeech(context, { suite.resume(it) }, moteur)
        }
        check(statut == TextToSpeech.SUCCESS) { "Synthèse vocale indisponible (statut $statut)" }
        return tts!!.apply { setOnUtteranceProgressListener(ecouteur) } to (System.nanoTime() - t0) / 1_000_000
    }

    suspend fun executer(debuts: List<DebutAVerifier>): File {
        val sortie = File(dossiers.resultats, "synthese-${horodatage()}").apply { mkdirs() }
        val md = StringBuilder("# Synthèse vocale sur le téléphone — ${horodatage()}\n\n")
        val (tts, initMs) = ouvrir()
        try {
            // 1. Moteurs et voix
            md.appendLine("Moteur par défaut : ${tts.defaultEngine}, ouvert en $initMs ms (à froid si l'application vient de démarrer).\n")
            md.appendLine("Moteurs installés : " + tts.engines.joinToString { "${it.label} (${it.name})" } + "\n")
            val francaises = tts.voices.orEmpty().filter { it.locale.language == "fr" }.sortedWith(compareBy<Voice>({ it.isNetworkConnectionRequired }, { -it.quality }, { it.latency }))
            md.appendLine("| Voix française | Pays | Qualité | Latence annoncée | Réseau | Installée |")
            md.appendLine("|---|---|---|---|---|---|")
            for (v in francaises) {
                val installee = TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in v.features
                md.appendLine("| ${v.name} | ${v.locale.country} | ${v.quality} | ${v.latency} | ${if (v.isNetworkConnectionRequired) "oui" else "non"} | ${if (installee) "oui" else "non"} |")
            }
            val voix = francaises.firstOrNull { !it.isNetworkConnectionRequired && it.locale.country == "FR" && TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features }
            if (voix != null) tts.voice = voix else tts.language = Locale.FRANCE
            md.appendLine("\nVoix retenue : ${tts.voice?.name}\n")
            log("Synthèse : ${tts.defaultEngine}, voix ${tts.voice?.name}, ${francaises.size} voix françaises")

            // 2. Latence
            md.appendLine("## Latence de `speak` au son\n")
            md.appendLine("Depuis l'appel à `speak` : début de la synthèse, premier morceau de son prêt, début de la lecture (`onStart`). Il faut ajouter la latence de sortie audio du téléphone (quelques dizaines de ms).\n")
            md.appendLine("| Essai | Texte | Synthèse | Son prêt | Lecture |")
            md.appendLine("|---|---|---|---|---|")
            val phrases = listOf("far…", "coi…", "C'est pour couper les cheveux ?", "coiffeur ?", "bou…", "pi…", "mé…", "lu…")
            for ((i, p) in phrases.withIndex()) {
                if (i == phrases.size - 2) delay(10_000) // le moteur se rendort-il après un silence ?
                val s = parler(tts, p, "lat$i")
                md.appendLine("| ${i + 1}${if (i >= phrases.size - 2) " (après 10 s)" else ""} | $p | ${ms(s.debutSyntheseNs, s.envoiNs)} | ${ms(s.premierSonNs, s.envoiNs)} | ${ms(s.debutLectureNs, s.envoiNs)} |")
                log("  « $p » : son prêt ${ms(s.premierSonNs, s.envoiNs)}, lecture ${ms(s.debutLectureNs, s.envoiNs)}")
                delay(300)
            }

            // 3. Débuts
            val dossierDebuts = File(sortie, "debuts").apply { mkdirs() }
            val vosk = SttVosk(File(dossiers.modeles, "vosk-model-small-fr-0.22"))
            try {
                md.appendLine("\n## Liste de contrôle des débuts\n")
                md.appendLine("Forme prononcée : « début$suffixeDebut ». Durée : partie sonore du fichier. « À écouter » : plus de 2 mots retranscrits, ou plus de 450 ms par lettre prononcée, signes d'un début épelé ou mal lu.\n")
                val uniques = debuts.distinctBy { PlanificateurIndices.normaliserDebut(it.debut) }
                File(sortie, "debuts.tsv").printWriter().use { w ->
                    w.println("debut\tmot\tfichier\tduree_ms\tvosk\ta_ecouter")
                    val aEcouter = mutableListOf<String>()
                    for ((i, d) in uniques.withIndex()) {
                        val texte = PlanificateurIndices.normaliserDebut(d.debut) + suffixeDebut
                        val f = File(dossierDebuts, "%03d.wav".format(i))
                        val mesure = synthetiser(tts, texte, f, vosk)
                        val lettres = d.debut.count { it.isLetter() }.coerceAtLeast(1)
                        val suspect = mesure.mots > 2 || mesure.dureeMs > 450L * lettres + 300
                        if (suspect) aEcouter += "${d.debut} (${d.mot}) : ${mesure.dureeMs} ms, « ${mesure.texte} » — ${f.name}"
                        w.println("${d.debut}\t${d.mot}\t${f.name}\t${mesure.dureeMs}\t${mesure.texte}\t${if (suspect) "oui" else ""}")
                        if (i % 20 == 0) log("  débuts : ${i + 1}/${uniques.size}")
                    }
                    md.appendLine("${uniques.size} débuts synthétisés, ${aEcouter.size} à écouter :\n")
                    aEcouter.forEach { md.appendLine("- $it") }
                    log("  débuts : ${uniques.size} synthétisés, ${aEcouter.size} à écouter")
                }

                // 4. SSML <phoneme>
                md.appendLine("\n## SSML `<phoneme>`\n")
                md.appendLine("Si la balise n'est pas comprise, le moteur la lit ou l'ignore : on compare durée et retranscription avec et sans balise.\n")
                md.appendLine("| Texte | Durée | Vosk |")
                md.appendLine("|---|---|---|")
                val essais = listOf(
                    "coi…", "<speak><phoneme alphabet=\"ipa\" ph=\"kwa\">coi</phoneme>…</speak>",
                    "kwa…", "<speak><phoneme alphabet=\"ipa\" ph=\"kwa\">kwa</phoneme>…</speak>",
                    "èd…", "<speak><phoneme alphabet=\"ipa\" ph=\"ɛd\">èd</phoneme>…</speak>",
                    "pié…", "<speak><phoneme alphabet=\"ipa\" ph=\"pje\">pié</phoneme>…</speak>",
                    "<speak><phoneme alphabet=\"x-sampa\" ph=\"kwa\">coi</phoneme>…</speak>",
                    "<speak>far<break time=\"500ms\"/>bou</speak>", "far bou",
                )
                for ((i, e) in essais.withIndex()) {
                    val m = synthetiser(tts, e, File(sortie, "ssml-$i.wav"), vosk)
                    md.appendLine("| `${e.replace("|", "\\|")}` | ${m.dureeMs} ms | ${m.texte} |")
                }
            } finally {
                vosk.close()
            }
        } finally {
            tts.shutdown()
        }
        File(sortie, "resume.md").writeText(md.toString())
        log("Résultats : ${sortie.path}")
        return sortie
    }

    private suspend fun parler(tts: TextToSpeech, texte: String, id: String): Suivi {
        val s = Suivi(System.nanoTime())
        suivis[id] = s
        tts.speak(texte, TextToSpeech.QUEUE_FLUSH, Bundle(), id)
        withTimeout(15_000) { s.fin.await() }?.let { log("  « $texte » : $it") }
        return s
    }

    class Mesure(val dureeMs: Long, val texte: String, val mots: Int)

    private suspend fun synthetiser(tts: TextToSpeech, texte: String, fichier: File, vosk: SttVosk): Mesure {
        val id = "f-" + fichier.name
        val s = Suivi(System.nanoTime())
        suivis[id] = s
        tts.synthesizeToFile(texte, Bundle(), fichier, id)
        val erreur = withTimeout(15_000) { s.fin.await() }
        if (erreur != null || !fichier.isFile) return Mesure(0, erreur ?: "aucun fichier", 0)
        val e = FormatWav.decoder(fichier.readBytes(), fichier.name)
        vosk.debutMorceau(0)
        TramesWav(e + ShortArray(FREQUENCE_HZ / 2)).forEach { vosk.accepter(it) }
        val fin: ResultatStt.Final = vosk.finMorceau(e.size * 1000L / FREQUENCE_HZ)
        return Mesure(dureeSonore(e), fin.mots.joinToString(" ") { it.texte }, fin.mots.size)
    }

    /** Durée entre la première et la dernière trame de 10 ms au-dessus de -40 dB du maximum. */
    private fun dureeSonore(e: ShortArray): Long {
        val pas = FREQUENCE_HZ / 100
        val rms = (0 until e.size / pas).map { k -> sqrt((0 until pas).sumOf { val x = e[k * pas + it].toDouble(); x * x } / pas) }
        val max = rms.maxOrNull() ?: return 0
        if (max == 0.0) return 0
        val seuil = max / 100
        val premiere = rms.indexOfFirst { it > seuil }
        val derniere = rms.indexOfLast { it > seuil }
        return (derniere - premiere + 1) * 10L
    }

    private fun ms(t: Long, origine: Long) = if (t == 0L) "–" else "${(t - origine) / 1_000_000} ms"

    companion object {
        /** `debuts.tsv` du banc des modèles (colonnes debut, mot, …), poussé par adb ; sinon une petite liste. */
        fun lireDebuts(fichier: File): List<DebutAVerifier> {
            if (!fichier.isFile) return PAR_DEFAUT
            return fichier.readLines().drop(1).mapNotNull { l -> l.split('\t').takeIf { it.size >= 2 }?.let { DebutAVerifier(it[0], it[1]) } }
        }

        val PAR_DEFAUT = listOf(
            "coi" to "coiffeur", "kwa" to "coiffeur", "far" to "pharmacie", "bou" to "boulangerie", "pi" to "Pierre", "pié" to "pied",
            "mé" to "médecin", "sé" to "sécateur", "té" to "télécommande", "lu" to "lunettes", "tri" to "tricot", "mo" to "mots fléchés",
            "si" to "cimetière", "èd" to "aide", "an" to "Henri", "jeu" to "genou", "cho" to "chaussons", "o" to "eau", "ès" to "escalier",
        ).map { DebutAVerifier(it.first, it.second) }
    }
}
