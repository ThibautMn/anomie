package io.github.thibautmn.anomie.bench.audio

import io.github.thibautmn.anomie.core.audio.FREQUENCE_HZ
import io.github.thibautmn.anomie.core.audio.Volume
import io.github.thibautmn.anomie.core.protocole.ElementProtocole
import io.github.thibautmn.anomie.core.protocole.Etiquettes
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.TargetDataLine
import kotlin.concurrent.thread
import kotlin.math.abs

/**
 * Enregistreur du protocole sur PC, dans le terminal : affiche chaque consigne, enregistre en
 * 16 kHz mono 16 bits, écrit `<id>.wav` (et `<id>.labels.json` pour l'alternance).
 * À lancer hors de Gradle (entrée clavier) : `bench/build/install/bench/bin/bench audio enregistrer …`.
 */
class EnregistreurPc(private val dossier: File) {

    private val format = AudioFormat(FREQUENCE_HZ.toFloat(), 16, 1, true, false)
    private val clavier = LinkedBlockingQueue<String>()

    init {
        thread(isDaemon = true, name = "clavier") {
            while (true) clavier.put(readlnOrNull() ?: break)
        }
    }

    private fun attendreLigne(): String = clavier.take().trim().lowercase()

    fun executer(protocole: List<ElementProtocole>, refaire: Boolean) {
        dossier.mkdirs()
        println("Enregistrements dans ${dossier.path}. Micro : ${AudioSystem.getTargetDataLine(format).lineInfo}")
        for ((i, e) in protocole.withIndex()) {
            val wav = File(dossier, "${e.id}.wav")
            if (wav.isFile && !refaire) continue
            while (true) {
                println()
                println("──────── [${i + 1}/${protocole.size}] ${e.id} — ${e.conditions}")
                println("Consigne : ${e.consigne}")
                if (e.texte.isNotBlank()) println("\n    ${e.texte}\n")
                println("Entrée : enregistrer · p : passer · q : quitter")
                when (attendreLigne()) {
                    "q" -> return
                    "p" -> break
                }
                val (audio, etiquettes) = enregistrer(e)
                Wav.ecrire(wav, audio)
                etiquettes?.let { ecrireEtiquettes(File(dossier, "${e.id}.labels.json"), it) }
                val flottants = Wav.versFlottants(audio)
                val crete = audio.maxOfOrNull { abs(it.toInt()) } ?: 0
                println(
                    "Enregistré : ${audio.size / FREQUENCE_HZ.toDouble()} s, volume moyen ${"%.1f".format(Volume.dbfs(flottants))} dBFS, " +
                        "crête ${"%.1f".format(20 * kotlin.math.log10(crete.coerceAtLeast(1) / 32768.0))} dBFS" +
                        (if (crete >= 32700) " — SATURÉ, éloignez-vous un peu" else ""),
                )
                println("Entrée : suivant · r : refaire")
                if (attendreLigne() != "r") break
            }
        }
        println("\nTerminé.")
    }

    private fun enregistrer(e: ElementProtocole): Pair<ShortArray, Etiquettes?> {
        val ligne: TargetDataLine = AudioSystem.getTargetDataLine(format)
        ligne.open(format, FREQUENCE_HZ) // tampon d'une demi-seconde
        val tampon = ByteArrayOutputStream()
        val actif = java.util.concurrent.atomic.AtomicBoolean(true)
        val lecteur = thread(name = "micro") {
            val b = ByteArray(1024)
            ligne.start()
            while (actif.get()) {
                val n = ligne.read(b, 0, b.size)
                if (n > 0) synchronized(tampon) { tampon.write(b, 0, n) }
            }
            ligne.stop()
            ligne.close()
        }
        val debut = System.nanoTime()
        fun ecouleMs() = (System.nanoTime() - debut) / 1_000_000
        val parlez = mutableListOf<List<Long>>()

        when {
            e.type == "alternance" && e.periodeS > 0 -> {
                val periode = e.periodeS * 1000L
                var n = 0
                while (ecouleMs() < e.dureeS * 1000L) {
                    val a = n * periode
                    val parle = n % 2 == 0
                    println(if (parle) ">>> PARLEZ" else "... SILENCE")
                    while (ecouleMs() < a + periode && ecouleMs() < e.dureeS * 1000L) Thread.sleep(20)
                    if (parle) parlez += listOf(a, minOf(a + periode, e.dureeS * 1000L))
                    n++
                }
            }
            e.dureeS > 0 -> {
                println("Enregistrement (${e.dureeS} s, ou Entrée pour arrêter)…")
                while (ecouleMs() < e.dureeS * 1000L) {
                    if (clavier.poll(100, TimeUnit.MILLISECONDS) != null) break
                }
            }
            else -> {
                println("Enregistrement… restez silencieux 3 s à la fin, puis Entrée.")
                attendreLigne()
            }
        }
        actif.set(false)
        lecteur.join()
        val octets = synchronized(tampon) { tampon.toByteArray() }
        val b = ByteBuffer.wrap(octets).order(ByteOrder.LITTLE_ENDIAN)
        val audio = ShortArray(octets.size / 2) { b.getShort(2 * it) }
        return audio to if (e.type == "alternance") Etiquettes(parlez) else null
    }
}
