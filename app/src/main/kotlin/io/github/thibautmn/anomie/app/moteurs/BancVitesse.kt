package io.github.thibautmn.anomie.app.moteurs

import android.os.Debug
import io.github.thibautmn.anomie.app.audio.Dossiers
import io.github.thibautmn.anomie.app.labo.horodatage
import io.github.thibautmn.anomie.core.audio.ChaineAudio
import io.github.thibautmn.anomie.core.audio.EmpreinteChronometre
import io.github.thibautmn.anomie.core.audio.FREQUENCE_HZ
import io.github.thibautmn.anomie.core.audio.FormatWav
import io.github.thibautmn.anomie.core.audio.IdMicro
import io.github.thibautmn.anomie.core.audio.SttChronometre
import io.github.thibautmn.anomie.core.audio.Trame
import io.github.thibautmn.anomie.core.evenements.Evenement
import io.github.thibautmn.anomie.core.protocole.Transcription
import io.github.thibautmn.anomie.core.voix.ReglagesVoix
import io.github.thibautmn.anomie.core.voix.TriVoix
import java.io.File
import java.util.Locale

/** Découpe un enregistrement en trames de 32 ms, en temps simulé (aussi vite que possible). */
class TramesWav(private val echantillons: ShortArray, private val micro: IdMicro = IdMicro.TELEPHONE, private val taille: Int = 512) : Iterator<Trame> {
    private var i = 0
    override fun hasNext() = i < echantillons.size
    override fun next(): Trame {
        val fin = minOf(i + taille, echantillons.size)
        val t = Trame(i * 1000L / FREQUENCE_HZ, echantillons.copyOfRange(i, fin), micro)
        i = fin
        return t
    }
}

/**
 * Vitesse des moteurs sur le téléphone : chaque moteur passe sur chaque enregistrement, dans
 * la vraie chaîne (Silero, reconnaissance, empreinte). Jumeau de `audio transcrire` du banc :
 * même tableau, pour comparer le XCover 7 au PC.
 */
class BancVitesse(private val dossiers: Dossiers, private val log: (String) -> Unit) {

    class Passage(
        val moteur: String,
        val fichier: String,
        val dureeAudioMs: Long,
        val chaineMs: Double,
        val sttMs: Double,
        val finsMs: List<Double>,
        val empreinteMs: List<Double>,
        val texte: String,
        val reference: String?,
    ) {
        val erreurs: Int? get() = reference?.let { Transcription.erreurs(it, texte) }
        val mots: Int? get() = reference?.let { Transcription.mots(it).size }
    }

    class Chargement(val moteur: String, val ms: Long, val pssMo: Double, val erreur: String? = null)

    fun executer(wavs: List<File>, moteurs: List<String>, references: Map<String, String>): File {
        val sortie = File(dossiers.resultats, "vitesse-${horodatage()}").apply { mkdirs() }
        val silero = File(dossiers.modeles, "silero_vad.onnx")
        val fichierEmpreinte = File(dossiers.modeles, CatalogueMoteurs.empreinteParDefaut + ".onnx")
        val audios = wavs.associate { it.nameWithoutExtension to FormatWav.decoder(it.readBytes(), it.name) }
        val silenceFinal = ShortArray(FREQUENCE_HZ * 8 / 10)
        val passages = mutableListOf<Passage>()
        val chargements = mutableListOf<Chargement>()

        val empreinte = EmpreinteSherpa(fichierEmpreinte)
        try {
            for (nom in moteurs) {
                System.gc()
                val pssAvant = Debug.getPss()
                val t0 = System.nanoTime()
                val stt = try {
                    CatalogueMoteurs.creer(nom, dossiers.modeles)
                } catch (e: Throwable) {
                    log("$nom : chargement impossible (${e.message})")
                    chargements += Chargement(nom, 0, 0.0, e.message ?: e.javaClass.simpleName)
                    continue
                }
                val chargementMs = (System.nanoTime() - t0) / 1_000_000
                val pssMo = (Debug.getPss() - pssAvant) / 1024.0
                chargements += Chargement(nom, chargementMs, pssMo)
                log("$nom : chargé en $chargementMs ms, +${"%.0f".format(Locale.FRANCE, pssMo)} Mo")
                try {
                    for ((id, echantillons) in audios) {
                        val chrono = SttChronometre(stt)
                        val emp = EmpreinteChronometre(empreinte)
                        val evenements = mutableListOf<Evenement>()
                        val t = System.nanoTime()
                        DetecteurSilero(silero).use { detecteur ->
                            val chaine = ChaineAudio(detecteur, chrono, emp, TriVoix(ReglagesVoix()))
                            TramesWav(echantillons + silenceFinal).forEach { evenements += chaine.traiter(it) }
                        }
                        val chaineMs = (System.nanoTime() - t) / 1e6
                        val texte = evenements.filterIsInstance<Evenement.Morceau>().joinToString(" ") { it.texte }.trim()
                        val p = Passage(
                            nom, id, echantillons.size * 1000L / FREQUENCE_HZ, chaineMs,
                            chrono.fluxNs / 1e6 + chrono.finsMs.sum(), chrono.finsMs.toList(), emp.calculsMs.toList(), texte, references[id],
                        )
                        passages += p
                        log("  $id : calcul/durée ${f2(p.chaineMs / p.dureeAudioMs)}, fin de morceau max ${p.finsMs.maxOrNull()?.toLong() ?: 0} ms" + (p.erreurs?.let { ", $it/${p.mots} erreurs" } ?: "") + " — $texte")
                    }
                } finally {
                    (stt as? AutoCloseable)?.close()
                }
            }
        } finally {
            empreinte.close()
        }
        ecrire(sortie, passages, chargements)
        log("Résultats : ${sortie.path}")
        return sortie
    }

    private fun ecrire(sortie: File, passages: List<Passage>, chargements: List<Chargement>) {
        File(sortie, "passages.tsv").printWriter().use { w ->
            w.println("moteur\tfichier\tduree_audio_ms\tchaine_ms\tstt_ms\tfins_ms\tempreinte_ms\terreurs\tmots\ttexte")
            for (p in passages) {
                w.println(listOf(p.moteur, p.fichier, p.dureeAudioMs, f1(p.chaineMs), f1(p.sttMs), p.finsMs.joinToString(",") { f1(it) }, p.empreinteMs.joinToString(",") { f1(it) }, p.erreurs ?: "", p.mots ?: "", p.texte).joinToString("\t"))
            }
        }
        val md = StringBuilder()
        md.appendLine("# Vitesse des moteurs sur le téléphone — ${horodatage()}\n")
        md.appendLine("${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}, Android ${android.os.Build.VERSION.RELEASE}, ${Runtime.getRuntime().availableProcessors()} cœurs. ${passages.map { it.fichier }.distinct().size} enregistrement(s).\n")
        md.appendLine("« Calcul / durée » : temps de la chaîne entière (Silero, reconnaissance, empreinte) divisé par la durée de l'audio ; il doit rester nettement sous 1 pour l'écoute permanente.")
        md.appendLine("« Fin de morceau » : attente du texte final après la fin de la parole, avant de pouvoir décider d'un blocage.\n")
        md.appendLine("| Moteur | Chargement | Mémoire | Calcul / durée (chaîne) | dont reconnaissance | Fin de morceau p50 | max | Erreurs / mots |")
        md.appendLine("|---|---|---|---|---|---|---|---|")
        for (c in chargements) {
            val ps = passages.filter { it.moteur == c.moteur }
            if (c.erreur != null) {
                md.appendLine("| ${c.moteur} | échec : ${c.erreur} | | | | | | |")
                continue
            }
            val duree = ps.sumOf { it.dureeAudioMs }.coerceAtLeast(1).toDouble()
            val fins = ps.flatMap { it.finsMs }.sorted()
            val avecRef = ps.filter { it.reference != null }
            md.appendLine(
                "| ${c.moteur} | ${c.ms} ms | ${"%.0f".format(Locale.FRANCE, c.pssMo)} Mo | ${f2(ps.sumOf { it.chaineMs } / duree)} | ${f2(ps.sumOf { it.sttMs } / duree)} | " +
                    "${fins.getOrNull(fins.size / 2)?.toLong() ?: "–"} ms | ${fins.lastOrNull()?.toLong() ?: "–"} ms | " +
                    (if (avecRef.isEmpty()) "–" else "${avecRef.sumOf { it.erreurs ?: 0 }}/${avecRef.sumOf { it.mots ?: 0 }}") + " |",
            )
        }
        val empreintes = passages.filter { it.moteur == chargements.firstOrNull { c -> c.erreur == null }?.moteur }.flatMap { it.empreinteMs }.sorted()
        if (empreintes.isNotEmpty()) {
            md.appendLine("\nEmpreinte (${CatalogueMoteurs.empreinteParDefaut}) : ${empreintes.size} morceaux, p50 ${empreintes[empreintes.size / 2].toLong()} ms, max ${empreintes.last().toLong()} ms par morceau.")
        }
        md.appendLine("\n## Transcriptions\n")
        for ((fichier, ps) in passages.groupBy { it.fichier }) {
            md.appendLine("**$fichier**" + (ps.first().reference?.let { " — référence : $it" } ?: ""))
            md.appendLine()
            for (p in ps) md.appendLine("- ${p.moteur} : ${p.texte}" + (p.erreurs?.let { " ($it/${p.mots})" } ?: ""))
            md.appendLine()
        }
        File(sortie, "resume.md").writeText(md.toString())
    }

    private fun f1(x: Double) = "%.1f".format(Locale.ROOT, x)
    private fun f2(x: Double) = "%.2f".format(Locale.FRANCE, x)
}
