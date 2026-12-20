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

    /** « je voudrais que tu » puis silence : phrase arrêtée sur un pronom sujet, le verbe manque */
    @SerialName("pronom_silence") PRONOM_SILENCE,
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
    /**
     * Pronoms sujets qui, en fin de phrase, annoncent un verbe manquant (« est-ce que tu »).
     * Seulement après un mot de [liaisonsAvantPronom] : une question inversée (« allez-vous »,
     * « va-t-elle ») finit normalement sur un pronom, mais derrière un verbe.
     */
    val pronomsSujetsFinaux: Set<String> = setOf("je", "tu", "il", "elle", "on", "nous", "vous", "ils", "elles"),
    /** Mots qui annoncent un sujet puis son verbe : conjonctions, mots interrogatifs, pronoms toniques (« moi je »). */
    val liaisonsAvantPronom: Set<String> = setOf(
        "que", "qu", "et", "ou", "mais", "donc", "alors", "puis", "si", "quand", "lorsque", "puisque", "comme",
        "pourquoi", "comment", "où", "moi", "toi", "lui", "eux", "nous", "vous",
    ),
    /**
     * Pronoms qui sont aussi toniques : après « et », « ou », « comme », la phrase peut être
     * complète (« Pierre et elle », « comme vous »). Pas de blocage dans ce cas.
     */
    val pronomsAussiToniques: Set<String> = setOf("elle", "elles", "nous", "vous"),
    val liaisonsAvantTonique: Set<String> = setOf("et", "ou", "comme"),
    /** Nombre minimum de mots dans le tour (Vosk entend parfois « le » dans un bruit). */
    val motsMin: Int = 2,
    /** Confiance minimale de la reconnaissance sur le dernier mot, quand le moteur la donne. */
    val confianceMinDernierMot: Float = 0f,
    /**
     * « Euh » mal transcrit par la reconnaissance (Phase 2 : « je vais chez eux », « j'ai mal
     * au oh ») : compte comme une hésitation seulement juste après un mot-outil final. Ces
     * phrases peuvent être correctes : le silence exigé est alors celui du mot-outil seul.
     */
    val hesitationsApresMotOutil: Set<String> = setOf("eux", "oh", "uh", "heu"),
    val fenetreHesitationMots: Int = 6,
    /** Hésitations (« euh », mot répété) nécessaires dans la fenêtre. */
    val hesitationsMin: Int = 2,
    /** Silence (de sa part) avant de décider, selon la règle. */
    val silenceRemplacementMs: Long = 1_200,
    val silenceMotOutilMs: Long = 2_000,
    val silenceHesitationMs: Long = 2_000,
    val silencePronomMs: Long = 2_000,
    /** Au-delà de ce retard sur le silence prévu, le moment est passé : on ne dit rien. */
    val retardMaxMs: Long = 3_000,
)

/** Un blocage possible : il sera décidé si elle reste silencieuse [silenceRequisMs]. */
data class BlocagePossible(val regle: RegleBlocage, val silenceRequisMs: Long)

/**
 * Le mot de remplacement (« truc ») dans sa phrase, et ce qui l'entoure, tels qu'entendus :
 * `avant + mot + apres` redonne la phrase. Le mot à trouver est celui que « truc » remplace.
 */
data class Remplacement(val avant: String, val mot: String, val apres: String)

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

        var hesitationsFinales = cles.takeLastWhile { MotsOutils.estHesitation(it) }.size
        // « chez eux » : un « euh » mal transcrit, s'il suit un mot-outil final.
        val i = cles.size - hesitationsFinales - 1
        val douteuse = hesitationsFinales == 0 && i >= 1 && cles[i] in reglages.hesitationsApresMotOutil &&
            !MotsOutils.estHesitation(cles[i]) && mots[i - 1] in reglages.motsOutilsFinaux
        if (douteuse) hesitationsFinales++
        val sansHesitationsFinales = cles.dropLast(hesitationsFinales)
        val dernierMot = mots.getOrNull(mots.size - hesitationsFinales - 1) ?: return null
        val finitParMotOutil = dernierMot in reglages.motsOutilsFinaux

        // « truc » entendu : c'est lui qu'on cherche à remplacer, même si la phrase continue.
        if (contientRemplacement(sansHesitationsFinales)) {
            return BlocagePossible(RegleBlocage.MOT_REMPLACEMENT, reglages.silenceRemplacementMs)
        }
        // « je vais chez… euh » : le cas le plus net, on peut parler plus tôt.
        if (hesitationsFinales > 0 && finitParMotOutil) {
            val silence = if (douteuse) reglages.silenceMotOutilMs else reglages.silenceRemplacementMs
            return BlocagePossible(RegleBlocage.MOT_OUTIL_HESITATION, silence)
        }
        if (hesitationsFinales == 0 && finitParMotOutil) {
            val confianceSuffisante = confianceDernierMot == null || confianceDernierMot >= reglages.confianceMinDernierMot
            return if (confianceSuffisante) BlocagePossible(RegleBlocage.MOT_OUTIL_SILENCE, reglages.silenceMotOutilMs) else null
        }
        if (finitParPronomSujet(mots, mots.size - hesitationsFinales - 1)) {
            val confianceSuffisante = hesitationsFinales > 0 || confianceDernierMot == null || confianceDernierMot >= reglages.confianceMinDernierMot
            return if (confianceSuffisante) BlocagePossible(RegleBlocage.PRONOM_SILENCE, reglages.silencePronomMs) else null
        }
        if (finitParHesitation(cles) && compterHesitations(cles.takeLast(reglages.fenetreHesitationMots)) >= reglages.hesitationsMin) {
            return BlocagePossible(RegleBlocage.HESITATIONS, reglages.silenceHesitationMs)
        }
        return null
    }

    /**
     * Le dernier mot de remplacement de la phrase (« truc », hors « quelque chose »), parmi
     * ses [ReglagesBlocage.fenetreRemplacementMots] derniers mots ; null s'il n'y en a pas.
     */
    fun remplacement(texte: String): Remplacement? {
        val mots = motTexte.findAll(texte).toList()
        val debutFenetre = (mots.size - reglages.fenetreRemplacementMots).coerceAtLeast(0)
        for (i in mots.indices.reversed()) {
            if (i < debutFenetre) break
            if (Normalisation.cle(mots[i].value) !in reglages.motsRemplacement) continue
            val precedent = mots.getOrNull(i - 1)?.let { Normalisation.cle(it.value) }
            if (precedent != null && precedent in reglages.exclusionsAvantRemplacement) continue
            val r = mots[i].range
            return Remplacement(texte.substring(0, r.first), mots[i].value, texte.substring(r.last + 1))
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

    /** « que tu », « moi je » ; pas « allez vous » (question inversée) ni « Pierre et elle ». */
    private fun finitParPronomSujet(mots: List<String>, i: Int): Boolean {
        val pronom = mots.getOrNull(i) ?: return false
        val avant = mots.getOrNull(i - 1) ?: return false
        if (pronom !in reglages.pronomsSujetsFinaux || avant !in reglages.liaisonsAvantPronom) return false
        return !(pronom in reglages.pronomsAussiToniques && avant in reglages.liaisonsAvantTonique)
    }

    private fun finitParHesitation(cles: List<String>): Boolean {
        val dernier = cles.last()
        return MotsOutils.estHesitation(dernier) || (cles.size >= 2 && cles[cles.size - 2] == dernier)
    }

    private companion object {
        /** Un mot du texte : lettres et chiffres (« passe-moi » en fait deux, « j'ai » aussi). */
        val motTexte = Regex("[\\p{L}\\p{N}]+")
    }

    /** Hésitations : « euh » et mots répétés immédiatement (« le le »). */
    private fun compterHesitations(cles: List<String>): Int =
        cles.indices.count { i -> MotsOutils.estHesitation(cles[i]) || (i > 0 && cles[i] == cles[i - 1]) }
}
