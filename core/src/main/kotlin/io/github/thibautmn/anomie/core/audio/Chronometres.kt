package io.github.thibautmn.anomie.core.audio

/**
 * Mesure du temps de calcul des moteurs, pour le banc (PC) et le labo (téléphone) :
 * temps passé dans le flux, et attente à chaque fin de morceau (ce que l'on attend avant
 * de pouvoir décider d'un blocage).
 */
class SttChronometre(private val moteur: SpeechToText) : SpeechToText by moteur {
    var fluxNs = 0L
        private set
    val finsMs = mutableListOf<Double>()

    override fun accepter(trame: Trame): List<ResultatStt.Partiel> {
        val t = System.nanoTime()
        try {
            return moteur.accepter(trame)
        } finally {
            fluxNs += System.nanoTime() - t
        }
    }

    override fun finMorceau(tMs: Long): ResultatStt.Final {
        val t = System.nanoTime()
        try {
            return moteur.finMorceau(tMs)
        } finally {
            finsMs += (System.nanoTime() - t) / 1e6
        }
    }
}

class EmpreinteChronometre(private val moteur: EmpreinteVocale) : EmpreinteVocale by moteur {
    val calculsMs = mutableListOf<Double>()

    override fun calculer(morceau: MorceauAudio): FloatArray {
        val t = System.nanoTime()
        try {
            return moteur.calculer(morceau)
        } finally {
            calculsMs += (System.nanoTime() - t) / 1e6
        }
    }
}
