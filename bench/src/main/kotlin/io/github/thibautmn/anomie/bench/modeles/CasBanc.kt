package io.github.thibautmn.anomie.bench.modeles

import io.github.thibautmn.anomie.core.blocage.DetecteurBlocage
import io.github.thibautmn.anomie.core.prompt.ContexteExterne
import io.github.thibautmn.anomie.core.prompt.DemandePrediction
import io.github.thibautmn.anomie.core.prompt.EchangeContexte
import io.github.thibautmn.anomie.core.prompt.Proche
import io.github.thibautmn.anomie.core.texte.Normalisation
import io.github.thibautmn.anomie.core.voix.Voix
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.time.LocalDateTime

/**
 * Une phrase prononcée avant l'arrêt, telle que la reconnaissance la rendrait :
 * minuscules, sans ponctuation.
 */
@Serializable
data class EchangeCas(
    val voix: Voix,
    val texte: String,
    @SerialName("il_y_a_s") val ilYaS: Long,
    /** Score « adressée à elle » ; les phrases sous le seuil du contexte sont écartées comme dans l'application. */
    val poids: Double = 1.0,
)

/** Un cas du petit banc, écrit à la main (fichier JSONL de `bench/cas/`, une ligne par cas). */
@Serializable
data class CasBanc(
    val id: String,
    /** mot_outil, remplacement, hesitation, nom_propre : pour lire les résultats par famille. */
    val categorie: String,
    /** Sa phrase inachevée, telle que la reconnaissance la rendrait. */
    val phrase: String,
    /** Les mots acceptés comme bonne réponse (comparaison sans accents ni majuscules, pluriel toléré). */
    val attendus: List<String>,
    /** Heure locale du blocage : `2026-12-17T14:10`. */
    val moment: String,
    val echanges: List<EchangeCas> = emptyList(),
    /** Faits propres au cas, placés avant ceux du profil (5 au plus dans le prompt). */
    @SerialName("faits_en_plus") val faitsEnPlus: List<String> = emptyList(),
    @SerialName("mots_en_plus") val motsEnPlus: List<String> = emptyList(),
    val note: String = "",
)

@Serializable
data class ProcheCas(val prenom: String, val lien: String)

/** Ce que la mémoire fournirait pour toutes les phrases : une personne fictive, jamais elle. */
@Serializable
data class ProfilBanc(
    val proches: List<ProcheCas>,
    val mots: List<String>,
    val faits: List<String>,
)

class JeuDeCas(val profil: ProfilBanc, val cas: List<CasBanc>) {

    /** La demande telle que la machine de conversation la construirait. */
    fun demande(c: CasBanc, avecMemoire: Boolean = true): DemandePrediction = DemandePrediction(
        phrase = c.phrase,
        remplacement = DetecteurBlocage().remplacement(c.phrase),
        echanges = c.echanges.map { EchangeContexte(it.voix, it.texte, it.poids, it.ilYaS * 1000) },
        externe = ContexteExterne(
            heureLocale = LocalDateTime.parse(c.moment),
            proches = profil.proches.map { Proche(it.prenom, it.lien) },
            motsMemoire = if (avecMemoire) (c.motsEnPlus + profil.mots).distinct() else emptyList(),
            faits = if (avecMemoire) (c.faitsEnPlus + profil.faits).distinct() else emptyList(),
        ),
    )

    companion object {
        private val json = Json { ignoreUnknownKeys = false }

        fun lire(fichierCas: File, fichierProfil: File): JeuDeCas {
            val profil = json.decodeFromString(ProfilBanc.serializer(), fichierProfil.readText())
            val cas = fichierCas.readLines().mapIndexedNotNull { i, ligne ->
                if (ligne.isBlank()) return@mapIndexedNotNull null
                try {
                    json.decodeFromString(CasBanc.serializer(), ligne)
                } catch (e: IllegalArgumentException) {
                    throw IllegalArgumentException("${fichierCas.name}, ligne ${i + 1} : ${e.message}", e)
                }
            }
            val jeu = JeuDeCas(profil, cas)
            jeu.verifier()
            return jeu
        }
    }

    /** Erreurs d'écriture des cas : identifiants en double, heure illisible, attendu vide. */
    fun verifier() {
        val doublons = cas.groupBy { it.id }.filterValues { it.size > 1 }.keys
        require(doublons.isEmpty()) { "Identifiants en double : $doublons" }
        for (c in cas) {
            require(c.attendus.isNotEmpty() && c.attendus.all { Normalisation.cle(it).isNotEmpty() }) { "${c.id} : attendus vides" }
            require(c.phrase.isNotBlank()) { "${c.id} : phrase vide" }
            require(c.categorie in CATEGORIES) { "${c.id} : catégorie inconnue ${c.categorie}" }
            LocalDateTime.parse(c.moment)
        }
    }

    object Correction {
        /** Clé de comparaison : sans accents ni majuscules ni espaces, pluriel en -s ou -x retiré. */
        fun cle(mot: String): String = Normalisation.cle(mot).let { if (it.length > 3 && (it.endsWith('s') || it.endsWith('x'))) it.dropLast(1) else it }

        /**
         * Rang (0 = premier) du premier candidat dont le `mot` est un des attendus, ou null.
         * Volontairement strict : seul le `mot` compte, pas les variantes (qui contiennent
         * des homophones : « Mamie » pour « Marie » ne doit pas compter comme juste).
         */
        fun rang(mots: List<String>, attendus: List<String>): Int? {
            val cles = attendus.map(::cle).toSet()
            return mots.indexOfFirst { cle(it) in cles }.takeIf { it >= 0 }
        }
    }
}

val CATEGORIES = setOf("mot_outil", "remplacement", "hesitation", "nom_propre")
