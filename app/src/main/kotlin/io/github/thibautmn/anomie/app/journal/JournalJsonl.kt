package io.github.thibautmn.anomie.app.journal

import io.github.thibautmn.anomie.core.evenements.CodecJsonl
import io.github.thibautmn.anomie.core.evenements.Evenement
import java.io.File
import java.io.FileOutputStream
import java.io.PrintWriter
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime

/**
 * Journal d'écoute (JSONL) : un fichier par session d'écoute et par jour,
 * `journaux/journal-AAAA-MM-JJTHH-MM-SS.jsonl` (heure d'ouverture du fichier).
 * Exporté par câble (`adb pull`) jusqu'à l'export chiffré de la Phase 5 : ce sont des
 * données de santé, et il retranscrit aussi les voix présentes dans la pièce.
 *
 * Chaque fichier commence par une ligne `session` (heure réelle, version, réglages) :
 * un fichier se rejoue seul. Les dates `t` continuent d'un fichier à l'autre (horloge
 * monotone de la session d'écoute).
 *
 * Écrit seulement depuis le fil de l'orchestrateur ; [ecrire] est tout de même synchronisé
 * pour les rares écritures d'autres fils (démarrage, arrêt).
 */
class JournalJsonl(
    private val dossier: File,
    private val entete: (tMs: Long, suite: Boolean) -> Evenement.Session,
    private val maintenant: () -> LocalDateTime = { LocalDateTime.now() },
) : AutoCloseable {
    private var jour: LocalDate? = null
    private var sortie: PrintWriter? = null

    var fichierCourant: File? = null
        private set

    @Synchronized
    fun ecrire(e: Evenement) {
        val m = maintenant()
        if (m.toLocalDate() != jour) ouvrir(m, e.t)
        sortie?.println(CodecJsonl.encoder(e))
    }

    /** Un nouveau fichier : `t` y est monotone, il se rejoue seul. */
    private fun ouvrir(m: LocalDateTime, tMs: Long) {
        val suite = jour != null
        sortie?.close()
        jour = m.toLocalDate()
        dossier.mkdirs()
        val f = File(dossier, "journal-${m.withNano(0).toString().replace(':', '-')}.jsonl")
        fichierCourant = f
        sortie = PrintWriter(FileOutputStream(f, true).bufferedWriter(), true)
        sortie?.println(CodecJsonl.encoder(entete(tMs, suite)))
    }

    @Synchronized
    override fun close() {
        sortie?.close()
        sortie = null
    }

    companion object {
        fun heureReelle(): String = OffsetDateTime.now().withNano(0).toString()
    }
}
