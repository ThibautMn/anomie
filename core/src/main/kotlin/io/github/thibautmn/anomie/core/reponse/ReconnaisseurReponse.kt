package io.github.thibautmn.anomie.core.reponse

import io.github.thibautmn.anomie.core.prediction.Candidat
import io.github.thibautmn.anomie.core.texte.ComparaisonMots
import io.github.thibautmn.anomie.core.texte.MotsOutils
import io.github.thibautmn.anomie.core.texte.Normalisation
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.math.ceil

@Serializable
enum class NatureReponse {
    @SerialName("oui") OUI,
    @SerialName("non") NON,

    /** Le mot proposé, précédé d'une négation : « non, pas Marie ». */
    @SerialName("rejet") REJET,

    /** Elle termine sa phrase avec le mot proposé. */
    @SerialName("mot_propose") MOT_PROPOSE,

    /** Elle répète seulement le mot (peut-être par écho : confiance moyenne en Phase 4). */
    @SerialName("mot_repete") MOT_REPETE,

    /** Elle dit un autre mot qui commence par le début proposé : c'est ce mot-là. */
    @SerialName("autre_mot_meme_debut") AUTRE_MOT_MEME_DEBUT,

    /** Elle répète sa phrase d'origine juste après la proposition : ce n'est pas ce mot-là (comme « non »). */
    @SerialName("phrase_repetee") PHRASE_REPETEE,

    /** Autre chose : changement de sujet. */
    @SerialName("autre") AUTRE,

    /** Rien dans la fenêtre d'écoute (écrit par la machine de conversation, jamais rendu par le reconnaisseur). */
    @SerialName("silence") SILENCE,
}

@Serializable
data class ReglagesReponse(
    val oui: Set<String> = setOf("oui", "ouais", "ouai", "voila", "exactement", "exact", "bien sur", "c est ca", "c est lui", "c est elle"),
    val negations: Set<String> = setOf("non", "nan", "pas", "ne", "n", "jamais"),
    /** Une négation compte si elle est au plus à N mots avant le mot proposé. */
    val fenetreNegationMots: Int = 3,
    /** Au-delà de N mots (hors hésitations), ce n'est plus un simple « oui » ou « non ». */
    val motsMaxOuiNon: Int = 5,
    /**
     * Sa phrase d'origine est répétée si la réponse en reprend au moins cette part des mots,
     * dans l'ordre (hésitations exclues), et finit sur le même mot.
     */
    val repetitionPartMin: Double = 0.6,
    val repetitionMotsMin: Int = 2,
)

/** Ce qui a été proposé jusqu'ici, pour interpréter sa réponse. */
data class ContexteReponse(
    /** Le candidat de l'indice en cours (null si seul un début a été donné, candidat pas encore reçu). */
    val candidatCourant: Candidat?,
    /** Tous les candidats reçus, pour reconnaître un mot proposé plus tard dans la liste. */
    val candidats: List<Candidat>,
    /** Débuts de mots déjà prononcés. */
    val debutsDonnes: List<String>,
    /** La phrase sur laquelle elle a bloqué. */
    val phraseOrigine: String? = null,
)

data class Reponse(
    val nature: NatureReponse,
    /** Le candidat reconnu (mot proposé, répété ou rejeté). */
    val candidat: Candidat? = null,
    /** Le mot à enregistrer : bien orthographié s'il vient d'un candidat, tel qu'entendu sinon. */
    val mot: String? = null,
)

/**
 * Interprète ce qu'elle dit pendant la fenêtre d'écoute qui suit un indice :
 * oui, non, négation placée avant le mot, mot proposé, autre mot au même début.
 *
 * Ordre des règles :
 * 1. un candidat est reconnu : rejeté si une négation le précède, sinon validé ;
 * 2. phrase courte avec négation : non ;
 * 3. sa phrase d'origine répétée : comme non ;
 * 4. un mot plein qui commence (à l'oreille) par un début prononcé : ce mot ;
 * 5. phrase courte qui dit oui : oui ;
 * 6. sinon : autre chose.
 */
class ReconnaisseurReponse(private val reglages: ReglagesReponse = ReglagesReponse()) {

    fun reconnaitre(texte: String, contexte: ContexteReponse): Reponse {
        val tokens = Normalisation.tokens(texte)
        val cles = tokens.map { Normalisation.cle(it) }
        val pleins = cles.filterNot { MotsOutils.estHesitation(it) }
        if (pleins.isEmpty()) return Reponse(NatureReponse.AUTRE)

        // 1. Un candidat reconnu, le candidat courant d'abord.
        val ordre = listOfNotNull(contexte.candidatCourant) + contexte.candidats.filter { it != contexte.candidatCourant }
        for (candidat in ordre) {
            val position = candidat.variantesEtMot.firstNotNullOfOrNull { ComparaisonMots.chercher(tokens, it) } ?: continue
            if (negationAvant(cles, position.first)) return Reponse(NatureReponse.REJET, candidat, candidat.mot)
            val nature = if (seulement(cles, position)) NatureReponse.MOT_REPETE else NatureReponse.MOT_PROPOSE
            return Reponse(nature, candidat, candidat.mot)
        }

        val court = pleins.size <= reglages.motsMaxOuiNon
        // 2. « non », « pas ça », « non non ».
        if (court && pleins.any { it in reglages.negations }) return Reponse(NatureReponse.NON)

        // 3. « j'ai allumé le truc », redit après la proposition : ce n'est pas ce mot-là.
        if (repete(pleins, contexte.phraseOrigine)) return Reponse(NatureReponse.PHRASE_REPETEE)

        // 4. Un autre mot au même début : « Ma… » → « Martine ».
        for (i in tokens.indices) {
            if (cles[i] in MotsOutils.grammaticaux) continue
            val debut = contexte.debutsDonnes.firstOrNull { ComparaisonMots.commencePar(tokens[i], it) } ?: continue
            if (negationAvant(cles, i)) continue
            return Reponse(NatureReponse.AUTRE_MOT_MEME_DEBUT, mot = tokens[i])
        }

        // 5. « oui », « voilà », « c'est ça ».
        if (court && contientOui(pleins)) return Reponse(NatureReponse.OUI)

        return Reponse(NatureReponse.AUTRE)
    }

    private fun repete(pleins: List<String>, origine: String?): Boolean {
        if (origine == null) return false
        val o = Normalisation.tokens(origine).map { Normalisation.cle(it) }.filterNot { MotsOutils.estHesitation(it) }
        if (o.size < reglages.repetitionMotsMin || pleins.size < reglages.repetitionMotsMin) return false
        if (!ComparaisonMots.proches(pleins.last(), o.last())) return false
        val communs = plusLongueSuiteCommune(o, pleins)
        return communs >= reglages.repetitionMotsMin && communs >= ceil(reglages.repetitionPartMin * o.size)
    }

    /** Nombre de mots communs aux deux listes, dans le même ordre (mots proches à l'oreille ou à l'écrit). */
    private fun plusLongueSuiteCommune(a: List<String>, b: List<String>): Int {
        val t = Array(a.size + 1) { IntArray(b.size + 1) }
        for (i in a.indices.reversed()) for (j in b.indices.reversed()) {
            t[i][j] = if (ComparaisonMots.proches(b[j], a[i])) t[i + 1][j + 1] + 1 else maxOf(t[i + 1][j], t[i][j + 1])
        }
        return t[0][0]
    }

    private fun negationAvant(cles: List<String>, position: Int): Boolean {
        val debut = (position - reglages.fenetreNegationMots).coerceAtLeast(0)
        return (debut until position).any { cles[it] in reglages.negations }
    }

    /**
     * Elle n'a dit que le mot (avec éventuellement un déterminant et des hésitations).
     * « Oui, Marie » n'est pas une simple répétition : c'est une confirmation.
     */
    private fun seulement(cles: List<String>, position: IntRange): Boolean =
        cles.indices.all { i -> i in position || MotsOutils.estHesitation(cles[i]) || cles[i] in MotsOutils.determinants }

    private fun contientOui(pleins: List<String>): Boolean {
        val phrase = pleins.joinToString(" ")
        return reglages.oui.any { expression -> " $phrase ".contains(" $expression ") }
    }
}
