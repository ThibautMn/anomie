package io.github.thibautmn.anomie.app.audio

import android.media.AudioDeviceInfo
import android.os.Build
import io.github.thibautmn.anomie.app.labo.JournalLabo
import io.github.thibautmn.anomie.core.audio.FREQUENCE_HZ
import io.github.thibautmn.anomie.core.audio.FormatWav
import io.github.thibautmn.anomie.core.protocole.ElementProtocole
import io.github.thibautmn.anomie.core.protocole.Etiquettes
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Enregistrement du protocole sur le téléphone, mêmes fichiers que l'enregistreur du PC
 * (`<id>.wav`, `<id>.labels.json`), à récupérer par `adb pull` puis à analyser sur le PC
 * avec `bench audio analyser`.
 */
class EnregistreurProtocole(private val dossiers: Dossiers, val protocole: List<ElementProtocole>) {

    data class Etat(
        val index: Int = 0,
        val enCours: Boolean = false,
        val parlez: Boolean? = null,
        val ecouleMs: Long = 0,
        val niveauDb: Float = -90f,
        val saturation: Boolean = false,
        val faits: Set<String> = emptySet(),
        val dossier: String = "",
    )

    private val _etat = MutableStateFlow(Etat())
    val etat: StateFlow<Etat> = _etat

    @Volatile
    private var arreter = false
    private var fil: Thread? = null
    private var seance: File? = null

    fun element(): ElementProtocole = protocole[_etat.value.index]

    fun aller(index: Int) {
        if (_etat.value.enCours) return
        _etat.update { it.copy(index = index.coerceIn(0, protocole.lastIndex)) }
    }

    /** Une séance par jour, micro et source : `telephone-2026-12-19-jack-VOICE_RECOGNITION`. */
    fun ouvrirSeance(peripherique: AudioDeviceInfo?, source: SourceMicro) {
        val nom = "telephone-${LocalDate.now()}-${Micros.idMicro(peripherique).valeur.replace(':', '-')}-${source.libelle}"
        val d = dossiers.seance(nom)
        File(d, "infos.txt").writeText(
            "appareil=${Build.MANUFACTURER} ${Build.MODEL}\nandroid=${Build.VERSION.RELEASE}\nmicro=${peripherique?.let { Micros.libelle(it) } ?: "par défaut"}\nsource=${source.libelle}\nfrequence=$FREQUENCE_HZ\n",
        )
        seance = d
        val faits = d.listFiles().orEmpty().filter { it.extension == "wav" }.map { it.nameWithoutExtension }.toSet()
        _etat.update { it.copy(faits = faits, dossier = d.path, index = protocole.indexOfFirst { e -> e.id !in faits }.coerceAtLeast(0)) }
    }

    fun demarrer(peripherique: AudioDeviceInfo?, source: SourceMicro) {
        if (_etat.value.enCours) return
        if (seance == null) ouvrirSeance(peripherique, source)
        val e = element()
        arreter = false
        _etat.update { it.copy(enCours = true, ecouleMs = 0, saturation = false, parlez = if (e.type == "alternance") true else null) }
        fil = Thread({ enregistrer(e, peripherique, source) }, "enregistreur").apply { start() }
    }

    fun arreter() {
        arreter = true
    }

    private fun enregistrer(e: ElementProtocole, peripherique: AudioDeviceInfo?, source: SourceMicro) {
        val morceaux = ArrayList<ShortArray>()
        val parlez = mutableListOf<List<Long>>()
        var saturation = false
        try {
            SourceAudioMicro(source, peripherique).use { micro ->
                var ecoule = 0L
                while (!arreter && (e.dureeS == 0 || ecoule < e.dureeS * 1000L)) {
                    val t = micro.lire() ?: break
                    morceaux += t.echantillons
                    ecoule = t.finMs
                    if (t.echantillons.any { abs(it.toInt()) >= 32000 }) saturation = true
                    val rms = sqrt(t.echantillons.sumOf { it.toDouble() * it } / t.echantillons.size)
                    val db = if (rms < 1) -90f else (20 * log10(rms / 32768)).toFloat()
                    val phase = if (e.type == "alternance" && e.periodeS > 0) (ecoule / (e.periodeS * 1000L)) % 2 == 0L else null
                    _etat.update { it.copy(ecouleMs = ecoule, niveauDb = db, saturation = saturation, parlez = phase) }
                }
            }
            if (e.type == "alternance" && e.periodeS > 0) {
                val periode = e.periodeS * 1000L
                val total = morceaux.sumOf { it.size } * 1000L / FREQUENCE_HZ
                var a = 0L
                while (a < total) {
                    parlez += listOf(a, minOf(a + periode, total))
                    a += 2 * periode
                }
            }
            val audio = ShortArray(morceaux.sumOf { it.size })
            var i = 0
            for (m in morceaux) {
                m.copyInto(audio, i)
                i += m.size
            }
            val d = seance!!
            File(d, "${e.id}.wav").writeBytes(FormatWav.encoder(audio))
            if (e.type == "alternance") File(d, "${e.id}.labels.json").writeText(Etiquettes(parlez).encoder())
            JournalLabo.ecrire("${e.id} : ${audio.size * 1000L / FREQUENCE_HZ} ms enregistrées" + if (saturation) " — SATURATION, à refaire plus loin" else "")
            _etat.update { s ->
                val faits = s.faits + e.id
                val suivant = protocole.indices.firstOrNull { it > s.index && protocole[it].id !in faits } ?: protocole.indexOfFirst { it.id !in faits }.takeIf { it >= 0 } ?: s.index
                s.copy(enCours = false, parlez = null, faits = faits, index = suivant)
            }
        } catch (ex: Exception) {
            JournalLabo.ecrire("Enregistrement impossible : ${ex.message}")
            _etat.update { it.copy(enCours = false, parlez = null) }
        }
    }
}
