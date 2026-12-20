package io.github.thibautmn.anomie.core.blocage

import io.github.thibautmn.anomie.core.texte.MotsOutils
import io.github.thibautmn.anomie.core.texte.Normalisation
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
enum class RegleBlocage {
    /** « passe-moi le truc », « le machin » */
    @SerialName("mot_remplacement") MOT_REMPLACEMENT,

    /** « je vais chez… euh » : mot-outil suivi d'hésitations, en fin de phrase */
    @SerialName("mot_outil_hesitation") MOT_OUTIL_HESITATION,

    /** « je vais chez » puis silence */
    @SerialName("mot_outil_silence") MOT_OUTIL_SILENCE,

    /** « je voudrais euh… euh » : hésitations répétées en fin de phrase */
    @SerialName("hesitations") HESITATIONS,
}

/** Sa voix reconnue par l'empreinte, ou mode prudent (pas d'empreinte, ou voix indécise). */
@Serializable
enum class ModeTri {
    @SerialName("empreinte") EMPREINTE,
    @SerialName("prudent") PRUDENT,
}

/**
 * Tous les seuils de la détection. Principe : mieux vaut rater un blocage que d'interrompre.
 * Les mots-outils sont en minuscules avec leurs accents (« à » n'est pas « a », du verbe avoir) ;
 * les autres listes sont en clés de comparaison (minuscules, sans accents).
 */
@Serializable
data class ReglagesBlocage(
    val motsRemplacement: Set<String> = setOf("truc", "machin", "chose", "bidule", "trucmuche", "machinchose", "machintruc"),
    /** Mots qui, juste avant un mot de remplacement, en font une expression normale (« quelque chose »). */
    val exclusionsAvantRemplacement: Set<String> = setOf("quelque", "autre", "grand", "meme", "petite"),
    /** Le mot de remplacement doit être parmi les N derniers mots du tour : plus loin, elle a continué seule. */
    val fenetreRemplacementMots: Int = 8,
    /**
     * Mots-outils qui, en fin de phrase, annoncent un nom manquant. Les conjonctions
     * (et, mais, que) en sont exclues : la suite attendue n'est pas un mot.
     */
    val motsOutilsFinaux: Set<String> = setOf(
        "le", "la", "les", "l", "un", "une", "des", "du", "de", "d",
        "chez", "à", "au", "aux", "pour", "avec", "sans", "dans", "sur", "sous", "par", "vers", "entre",
        "mon", "ma", "mes", "ton", "ta", "tes", "son", "sa", "ses",
        "notre", "nos", "votre", "vos", "leur", "leurs", "ce", "cet", "cette", "ces",
    ),
    /** Nombre minimum de mots dans le tour (Vosk entend parfois « le » dans un bruit). */
    val motsMin: Int = 2,
    /** Confiance minimale de la reconnaissance sur le dernier mot, quand le moteur la donne. */
    val confianceMinDernierMot: Float = 0f,
    val fenetreHesitationMots: Int = 6,
    /** Hésitations (« euh », mot répété) nécessaires dans la fenêtre. */
    val hesitationsMin: Int = 2,
    /** Silence (de sa part) avant de décider, selon la règle. */
    val silenceRemplacementMs: Long = 1_200,
    val silenceMotOutilMs: Long = 2_000,
    val silenceHesitationMs: Long = 2_000,
    /** Au-delà de ce retard sur le silence prévu, le moment est passé : on ne dit rien. */
    val retardMaxMs: Long = 3_000,
)

/** Un blocage possible : il sera décidé si elle reste silencieuse [silenceRequisMs]. */
data class BlocagePossible(val regle: RegleBlocage, val silenceRequisMs: Long)

/**
 * Règles locales de détection d'un blocage, sur le texte d'un tour de parole (sans LLM).
 * Toutes les règles exigent ensuite un silence : c'est la machine de conversation qui l'attend.
 */
class DetecteurBlocage(private val reglages: ReglagesBlocage = ReglagesBlocage()) {

    /**
     * @param tokens mots du tour, tels que [Normalisation.tokens] les rend
     * @param confianceDernierMot confiance du dernier mot si le moteur la donne
     */
    fun analyser(tokens: List<String>, confianceDernierMot: Float? = null): BlocagePossible? {
        val mots = tokens.map { it.lowercase() }.filter { Normalisation.cle(it).isNotEmpty() }
        val cles = mots.map { Normalisation.cle(it) }
        if (cles.count { !MotsOutils.estHesitation(it) } < reglages.motsMin) return null

        val hesitationsFinales = cles.takeLastWhile { MotsOutils.estHesitation(it) }.size
        val sansHesitationsFinales = cles.dropLast(hesitationsFinales)
        val dernierMot = mots.getOrNull(mots.size - hesitationsFinales - 1) ?: return null
        val finitParMotOutil = dernierMot in reglages.motsOutilsFinaux

        // « je vais chez… euh » : le cas le plus net, on peut parler plus tôt.
        if (hesitationsFinales > 0 && finitParMotOutil) {
            return BlocagePossible(RegleBlocage.MOT_OUTIL_HESITATION, reglages.silenceRemplacementMs)
        }
        if (contientRemplacement(sansHesitationsFinales)) {
            return BlocagePossible(RegleBlocage.MOT_REMPLACEMENT, reglages.silenceRemplacementMs)
        }
        if (hesitationsFinales == 0 && finitParMotOutil) {
            val confianceSuffisante = confianceDernierMot == null || confianceDernierMot >= reglages.confianceMinDernierMot
            return if (confianceSuffisante) BlocagePossible(RegleBlocage.MOT_OUTIL_SILENCE, reglages.silenceMotOutilMs) else null
        }
        if (finitParHesitation(cles) && compterHesitations(cles.takeLast(reglages.fenetreHesitationMots)) >= reglages.hesitationsMin) {
            return BlocagePossible(RegleBlocage.HESITATIONS, reglages.silenceHesitationMs)
        }
        return null
    }

    private fun contientRemplacement(cles: List<String>): Boolean {
        val debutFenetre = (cles.size - reglages.fenetreRemplacementMots).coerceAtLeast(0)
        for (i in debutFenetre until cles.size) {
            if (cles[i] !in reglages.motsRemplacement) continue
            val precedent = cles.getOrNull(i - 1)
            // « quelque chose », « pas grand-chose » : expressions normales.
            if (precedent != null && precedent in reglages.exclusionsAvantRemplacement) continue
            return true
        }
        return false
    }

    private fun finitParHesitation(cles: List<String>): Boolean {
        val dernier = cles.last()
        return MotsOutils.estHesitation(dernier) || (cles.size >= 2 && cles[cles.size - 2] == dernier)
    }

    /** Hésitations : « euh » et mots répétés immédiatement (« le le »). */
    private fun compterHesitations(cles: List<String>): Int =
        cles.indices.count { i -> MotsOutils.estHesitation(cles[i]) || (i > 0 && cles[i] == cles[i - 1]) }
}
