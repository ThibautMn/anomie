package io.github.thibautmn.anomie.core.texte

/**
 * Clé phonétique du français, inspirée de Phonex : deux mots qui se prononcent
 * à peu près pareil ont la même clé (« Marie » et « mari », « pain » et « pin »).
 *
 * Elle sert à deux choses :
 * - tolérer les fautes de la reconnaissance vocale quand on compare un mot entendu
 *   à un candidat ;
 * - savoir si un mot commence par le début de mot prononcé (« ché » → « chaise »,
 *   mais pas « chemise »).
 *
 * C'est une approximation : les exceptions du français (« ville », « femme »,
 * « parlent ») ne sont pas traitées. Symboles de la clé :
 * E = é/è/ai, 9 = eu, U = ou, A/I/O = an/in/on, X = ch, N = gn, Y = ill (yod).
 * « w » reste « w » : « kwa », « koi » et « coi » (débuts proposés pour coiffeur) se valent.
 */
object Phonetique {

    private const val VOYELLES_ECRITES = "aeiouyE"
    private const val FIN_OU_CONSONNE = "(?=[^aeiouyEAIOU9Ynm]|$)"

    private val regles: List<Pair<Regex, String>> = listOf(
        "(?<=[$VOYELLES_ECRITES])s(?=[$VOYELLES_ECRITES])" to "z", // « chaise », « maison »
        "(?<=[aeouE])ill" to "Y", // « paille »
        "ill" to "iY", // « fille »
        "eau" to "o",
        "au" to "o",
        "oeu" to "9",
        "eu" to "9",
        "ou" to "U",
        "oin$FIN_OU_CONSONNE" to "wI", // « loin »
        "o[iy]" to "wa",
        "ph" to "f",
        "th" to "t",
        "rh" to "r",
        "s?ch" to "X",
        "sh" to "X",
        "gn" to "N",
        "qu" to "k",
        "q" to "k",
        "gu(?=[eiyE])" to "g",
        "ge(?=[aoU])" to "j", // « mangeons »
        "sc(?=[eiyE])" to "s",
        "c(?=[eiyE])" to "s",
        "ck" to "k",
        "c" to "k",
        "g(?=[eiyE])" to "j",
        "ien$FIN_OU_CONSONNE" to "iI", // « chien »
        "[ae]i[nm]$FIN_OU_CONSONNE" to "I", // « pain », « plein »
        "[iyu][nm]$FIN_OU_CONSONNE" to "I", // « pin », « brun »
        "[ae][nm]$FIN_OU_CONSONNE" to "A", // « blanc », « temps »
        "o[nm]$FIN_OU_CONSONNE" to "O", // « bonbon »
        "[ae][iy]" to "E", // « lait », « neige »
    ).map { (motif, remplacement) -> Regex(motif) to remplacement }

    private val finPluriel = Regex("[sx]$")
    private val finInfinitif = Regex("(er|ez|et)$")
    private val finMuette = Regex("[tdzps]$")
    private val eMuetFinal = Regex("e$")
    private val doublons = Regex("(.)\\1+")

    fun cle(mot: String): String {
        var s = mot.lowercase()
            .replace(Regex("[éèêë]"), "E")
            .replace("œu", "9").replace("œ", "9")
            .replace('ç', 's')
        s = Normalisation.sansDiacritiques(s).filter { it in 'a'..'z' || it == 'E' || it == '9' }
        if (s.isEmpty()) return ""
        val longueurEcrite = s.length
        for ((motif, remplacement) in regles) s = s.replace(motif, remplacement)
        if (s.length > 2) s = s.replace(finPluriel, "")
        // « marcher », « nez », « poulet » ; pas « mer » ni « fer » (mots trop courts).
        if (longueurEcrite >= 5) s = s.replace(finInfinitif, "E")
        if (s.length > 2) s = s.replace(finMuette, "")
        s = s.replace("x", "ks").replace('y', 'i').replace("h", "")
        if (s.length > 1) s = s.replace(eMuetFinal, "")
        return s.replace(doublons, "$1")
    }
}
