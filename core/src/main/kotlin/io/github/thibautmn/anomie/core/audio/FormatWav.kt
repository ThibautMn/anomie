package io.github.thibautmn.anomie.core.audio

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Format WAV PCM 16 bits, en mémoire (aucune entrée/sortie) : partagé par le banc et
 * l'application pour les enregistrements du protocole. Au décodage, la stéréo est ramenée
 * en mono et la fréquence à 16 kHz (interpolation linéaire, suffisante pour la parole).
 */
object FormatWav {

    fun encoder(echantillons: ShortArray, frequence: Int = FREQUENCE_HZ): ByteArray {
        val donnees = echantillons.size * 2
        val b = ByteBuffer.allocate(44 + donnees).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(36 + donnees).put("WAVE".toByteArray())
        b.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(frequence).putInt(frequence * 2).putShort(2).putShort(16)
        b.put("data".toByteArray()).putInt(donnees)
        echantillons.forEach { b.putShort(it) }
        return b.array()
    }

    fun decoder(octets: ByteArray, nom: String = "WAV"): ShortArray {
        val b = ByteBuffer.wrap(octets).order(ByteOrder.LITTLE_ENDIAN)
        require(b.remaining() >= 12 && texte(b, 0) == "RIFF" && texte(b, 8) == "WAVE") { "$nom : pas un fichier WAV" }
        var position = 12
        var canaux = 0
        var frequence = 0
        var bits = 0
        var format = 0
        var donnees: ShortArray? = null
        while (position + 8 <= b.limit()) {
            val id = texte(b, position)
            val taille = b.getInt(position + 4)
            val debut = position + 8
            when (id) {
                "fmt " -> {
                    format = b.getShort(debut).toInt()
                    canaux = b.getShort(debut + 2).toInt()
                    frequence = b.getInt(debut + 4)
                    bits = b.getShort(debut + 14).toInt()
                }
                "data" -> {
                    require(format == 1 || format == -2) { "$nom : seul le PCM est lu (format $format)" }
                    require(bits == 16) { "$nom : 16 bits attendus ($bits)" }
                    val n = minOf(taille, b.limit() - debut) / 2
                    donnees = ShortArray(n) { b.getShort(debut + 2 * it) }
                }
            }
            position = debut + taille + (taille and 1)
        }
        val brut = donnees ?: throw IllegalArgumentException("$nom : aucune donnée audio")
        val mono = if (canaux <= 1) brut else ShortArray(brut.size / canaux) { i -> ((0 until canaux).sumOf { brut[i * canaux + it].toInt() } / canaux).toShort() }
        return if (frequence == FREQUENCE_HZ) mono else reechantillonner(mono, frequence, FREQUENCE_HZ)
    }

    fun reechantillonner(e: ShortArray, de: Int, vers: Int): ShortArray {
        if (e.isEmpty() || de == vers) return e
        val n = (e.size.toLong() * vers / de).toInt()
        return ShortArray(n) { i ->
            val x = i.toDouble() * de / vers
            val a = x.toInt().coerceAtMost(e.size - 1)
            val c = (a + 1).coerceAtMost(e.size - 1)
            (e[a] + (e[c] - e[a]) * (x - a)).toInt().toShort()
        }
    }

    private fun texte(b: ByteBuffer, i: Int) = String(ByteArray(4) { b.get(i + it) }, Charsets.US_ASCII)
}
