package io.github.thibautmn.anomie.app.ecoute

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import java.io.File
import java.io.FileOutputStream
import java.io.PrintWriter
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.Locale

/**
 * Relevé périodique de la batterie et du temps de calcul du processus, dans
 * `journaux/batterie-AAAA-MM-JJ.tsv` : sert à mesurer l'écoute sur une journée, téléphone débranché.
 */
class ReleveBatterie(
    private val context: Context,
    private val dossier: File,
    private val intervalleMs: Long,
    private val surReleve: (cpuPourcent: Double, batterie: String) -> Unit,
) {
    private val principal = Handler(Looper.getMainLooper())
    private val origine = SystemClock.elapsedRealtime()
    private val cpuOrigineMs = Process.getElapsedCpuTime()
    private var jour: LocalDate? = null
    private var sortie: PrintWriter? = null

    @Volatile
    private var arret = false

    private val tache = object : Runnable {
        override fun run() {
            if (arret) return
            relever()
            principal.postDelayed(this, intervalleMs)
        }
    }

    fun demarrer() {
        principal.post(tache)
    }

    private fun relever() {
        val i = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return
        val niveau = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) * 100 / i.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        val enCharge = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
        val temperature = i.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0)
        val courant = context.getSystemService(BatteryManager::class.java).getLongProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
        val secondes = (SystemClock.elapsedRealtime() - origine) / 1000
        val cpu = Process.getElapsedCpuTime() - cpuOrigineMs
        val pourcent = if (secondes > 0) cpu / 10.0 / secondes else 0.0
        val aujourdhui = LocalDate.now()
        if (aujourdhui != jour) {
            sortie?.close()
            jour = aujourdhui
            val f = File(dossier, "batterie-$aujourdhui.tsv")
            val nouveau = !f.exists()
            sortie = PrintWriter(FileOutputStream(f, true).bufferedWriter(), true)
            if (nouveau) sortie?.println("heure\tsecondes\tniveau_pourcent\ten_charge\ttemperature_dixiemes\tcourant_ua\tcpu_ms\tcpu_pourcent_d_un_coeur")
        }
        sortie?.println("${LocalDateTime.now().withNano(0)}\t$secondes\t$niveau\t${if (enCharge) "oui" else "non"}\t$temperature\t$courant\t$cpu\t${"%.1f".format(Locale.ROOT, pourcent)}")
        surReleve(pourcent, "$niveau %${if (enCharge) " (en charge)" else ""}")
    }

    fun arreter() {
        arret = true
        principal.removeCallbacks(tache)
        sortie?.close()
        sortie = null
    }
}
