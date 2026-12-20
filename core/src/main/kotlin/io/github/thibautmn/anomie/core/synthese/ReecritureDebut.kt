package io.github.thibautmn.anomie.core.synthese

/**
 * Réécrit un début de mot pour que la synthèse le prononce comme une syllabe.
 *
 * Google TTS épelle une lettre accentuée quand le début ne ressemble pas à un mot français
 * (Phase 2, § 3.4 : 8 débuts sur 211, « èd » lu « e accent grave d »). Une graphie de mot
 * corrige tout. Règles, mot par mot :
 * - `é` seul → `hé` ;
 * - `û` → `u` (« jû » → « ju ») ;
 * - `è` ou `ê` en fin de mot → `ai` (« frè » → « frai », « è » → « ai ») ;
 * - `è` ou `ê` suivi de consonnes finales → on ajoute un `e` (« èd » → « ède », « vèr » → « vère »).
 *   Sauf un `s` seul : « ès » est bien lu tel quel, et « èse » se lirait « èze ».
 * Les exceptions (correspondance exacte) passent avant les règles : « cein » → « sein ».
 */
object ReecritureDebut {
    /** Voyelles écrites ; le `y` final compte ici comme une consonne (« vèy »). */
    private const val VOYELLES = "aeiouàâäéèêëîïôöùûüœæ"

    val EXCEPTIONS: Map<String, String> = mapOf("cein" to "sein")

    fun pourSynthese(debut: String, exceptions: Map<String, String> = EXCEPTIONS): String =
        debut.split(' ').filter { it.isNotEmpty() }.joinToString(" ") { mot(it, exceptions) }

    private fun mot(m: String, exceptions: Map<String, String>): String {
        exceptions[m]?.let { return it }
        if (m == "é") return "hé"
        val r = m.replace('û', 'u')
        if (r.endsWith('è') || r.endsWith('ê')) return r.dropLast(1) + "ai"
        val i = r.indexOfLast { it == 'è' || it == 'ê' }
        if (i >= 0) {
            val fin = r.substring(i + 1)
            if (fin.isNotEmpty() && fin.none { it in VOYELLES } && fin != "s") return r + "e"
        }
        return r
    }
}
