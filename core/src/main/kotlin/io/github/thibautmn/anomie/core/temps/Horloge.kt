package io.github.thibautmn.anomie.core.temps

/**
 * Horloge monotone, en millisecondes.
 *
 * La machine de conversation ne la lit jamais : toutes ses entrées sont horodatées.
 * Seul l'orchestrateur de l'application (horloge réelle) ou le rejeu (horloge simulée)
 * s'en servent pour dater ce qu'ils transmettent.
 */
fun interface Horloge {
    fun maintenantMs(): Long
}

/** Horloge des tests et du rejeu : elle n'avance que quand on le lui demande. */
class HorlogeSimulee(debutMs: Long = 0) : Horloge {
    private var t = debutMs

    override fun maintenantMs(): Long = t

    fun avancerJusqua(ms: Long) {
        require(ms >= t) { "Une horloge monotone ne recule pas ($ms < $t)" }
        t = ms
    }

    fun avancer(deltaMs: Long) = avancerJusqua(t + deltaMs)
}
