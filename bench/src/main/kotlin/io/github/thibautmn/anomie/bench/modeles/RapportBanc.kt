package io.github.thibautmn.anomie.bench.modeles

import io.github.thibautmn.anomie.bench.Statistiques
import io.github.thibautmn.anomie.bench.Statistiques.dollars
import io.github.thibautmn.anomie.bench.Statistiques.ms
import io.github.thibautmn.anomie.bench.Statistiques.part
import io.github.thibautmn.anomie.core.prediction.Candidat
import io.github.thibautmn.anomie.core.texte.ComparaisonMots
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.time.LocalDateTime

/**
 * Sorties du banc des modèles, dans un dossier daté de `bench/resultats/` (exclu de git) :
 * - `appels.csv` : une ligne par appel ;
 * - `reponses.jsonl` : le texte brut de chaque réponse ;
 * - `debuts.tsv` : les débuts proposés, pour la liste de contrôle de la synthèse sur le téléphone ;
 * - `resume.md` : les tableaux récapitulatifs.
 */
class RapportBanc(private val appels: List<Appel>, private val jeu: JeuDeCas, private val options: OptionsBanc) {

    /** Synthèse vocale comptée dans le délai : démarrage estimé à 0,4 s au pire, à mesurer sur le téléphone. */
    private val syntheseMs = 400.0

    fun ecrire(dossier: File) {
        dossier.mkdirs()
        File(dossier, "appels.csv").writeText(csv())
        File(dossier, "reponses.jsonl").writeText(reponses())
        File(dossier, "debuts.tsv").writeText(debuts())
        File(dossier, "resume.md").writeText(resume())
    }

    // ------------------------------------------------------------------ CSV

    fun csv(): String = buildString {
        appendLine(
            listOf(
                "cas", "categorie", "modele", "condition", "repetition", "statut", "prechauffage_ms", "tokens_estimes",
                "entetes_ms", "premier_texte_ms", "premier_debut_ms", "premier_debut", "total_ms", "json_valide", "raison",
                "rang", "candidats", "debuts", "debuts_coherents", "tokens_entree", "tokens_sortie", "tokens_raisonnement", "cout",
            ).joinToString(","),
        )
        for (a in appels) {
            appendLine(
                listOf(
                    a.cas.id, a.cas.categorie, a.modele.nom, a.condition.name.lowercase(), a.repetition, a.statut, a.prechauffageMs,
                    a.tokensEstimes, a.entetesMs, a.premierTexteMs, a.premierDebutMs, a.premierDebut, a.totalMs, a.jsonValide,
                    a.raison, a.rang?.plus(1), a.candidats.joinToString(" / ") { it.mot }, a.candidats.joinToString(" / ") { it.debut },
                    "${a.debutsCoherents}/${a.candidats.size}", a.usage?.tokensEntree, a.usage?.tokensSortie,
                    a.usage?.tokensRaisonnement, a.usage?.cout,
                ).joinToString(",") { champ(it) },
            )
        }
    }

    private fun champ(v: Any?): String {
        val s = v?.toString() ?: return ""
        return if (s.any { it == ',' || it == '"' || it == '\n' }) "\"" + s.replace("\"", "\"\"") + "\"" else s
    }

    private fun reponses(): String = appels.joinToString("\n", postfix = "\n") { a ->
        buildJsonObject {
            put("cas", a.cas.id)
            put("modele", a.modele.nom)
            put("condition", a.condition.name.lowercase())
            put("repetition", a.repetition)
            put("statut", a.statut)
            put("brut", a.brut)
        }.toString()
    }

    private fun debuts(): String = buildString {
        appendLine("debut\tmot\tcoherent\tnombre\tmodeles")
        val tous = appels.flatMap { a -> a.candidats.map { it to a.modele.nom } }
        tous.groupBy { (c, _) -> c.debut.lowercase() to c.mot.lowercase() }
            .toList()
            .sortedWith(compareBy({ it.first.second }, { it.first.first }))
            .forEach { (cle, liste) ->
                val c: Candidat = liste.first().first
                val coherent = ComparaisonMots.commencePar(c.mot, c.debut)
                appendLine("${cle.first}\t${cle.second}\t${if (coherent) "oui" else "NON"}\t${liste.size}\t${liste.map { it.second }.distinct().joinToString(",")}")
            }
    }

    // ------------------------------------------------------------------ Markdown

    fun resume(): String = buildString {
        val cout = appels.sumOf { it.usage?.cout ?: 0.0 }
        appendLine("# Banc des modèles — ${LocalDateTime.now().withNano(0)}")
        appendLine()
        appendLine(
            "${jeu.cas.size} cas, ${options.modeles.size} modèles, conditions ${options.conditions.joinToString { it.name.lowercase() }}, " +
                "${options.repetitions} répétition(s), mémoire ${if (options.avecMemoire) "incluse" else "retirée"}. " +
                "${appels.size} appels, coût réel ${dollars(cout, 4)} \$.",
        )
        appendLine()
        appendLine("Délais mesurés depuis l'envoi de la requête (la décision de blocage), réseau du PC.")
        appendLine("« ≤ 1,6 s » : premier début reçu assez tôt pour tenir les 2 s visées, si la synthèse démarre en 0,4 s au pire ; « ≤ 2,6 s » : pour les 3 s au maximum.")
        appendLine()

        appendLine("## Par modèle")
        appendLine()
        appendLine("| Modèle | Condition | Appels OK | JSON valide | Top-1 | Top-3 | 1er début p50 | p95 | max | ≤ 1,6 s | ≤ 2,6 s | Réponse complète p50 | p95 | Débuts cohérents | Tokens entrée / sortie | Coût pour 1 000 appels |")
        appendLine("|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|")
        for (modele in options.modeles) for (condition in options.conditions) {
            val liste = appels.filter { it.modele == modele && it.condition == condition }
            if (liste.isEmpty()) continue
            val n = liste.size
            val debuts = liste.mapNotNull { it.premierDebutMs?.toDouble() }
            val totaux = liste.mapNotNull { it.totalMs?.toDouble() }
            val candidats = liste.sumOf { it.candidats.size }
            val coherents = liste.sumOf { it.debutsCoherents }
            val entree = Statistiques.moyenne(liste.mapNotNull { it.usage?.tokensEntree?.toDouble() })
            val sortie = Statistiques.moyenne(liste.mapNotNull { it.usage?.tokensSortie?.toDouble() })
            val coutMoyen = Statistiques.moyenne(liste.mapNotNull { it.usage?.cout })
            appendLine(
                "| ${modele.nom} | ${condition.name.lowercase()} | ${part(liste.count { it.ok }, n)} | ${part(liste.count { it.jsonValide }, n)} | " +
                    "${part(liste.count { it.top1 }, n)} | ${part(liste.count { it.top3 }, n)} | " +
                    "${ms(Statistiques.centile(debuts, 50.0))} | ${ms(Statistiques.centile(debuts, 95.0))} | ${ms(debuts.maxOrNull())} | " +
                    "${part(debuts.count { it <= 2000 - syntheseMs }, n)} | ${part(debuts.count { it <= 3000 - syntheseMs }, n)} | " +
                    "${ms(Statistiques.centile(totaux, 50.0))} | ${ms(Statistiques.centile(totaux, 95.0))} | " +
                    "${part(coherents, candidats)} | ${ms(entree)} / ${ms(sortie)} | ${coutMoyen?.let { dollars(it * 1000, 3) } ?: "—"} \$ |",
            )
        }
        appendLine()

        appendLine("## Bonne réponse par famille de cas (toutes conditions)")
        appendLine()
        val categories = jeu.cas.map { it.categorie }.distinct()
        appendLine("| Modèle | " + categories.joinToString(" | ") { "$it (top-1 / top-3)" } + " |")
        appendLine("|---|" + categories.joinToString("") { "---|" })
        for (modele in options.modeles) {
            val cellules = categories.map { cat ->
                val liste = appels.filter { it.modele == modele && it.cas.categorie == cat }
                "${liste.count { it.top1 }} / ${liste.count { it.top3 }} sur ${liste.size}"
            }
            appendLine("| ${modele.nom} | ${cellules.joinToString(" | ")} |")
        }
        appendLine()

        appendLine("## Cas par cas")
        appendLine()
        appendLine("Rang du mot attendu pour chaque appel (✗ : absent), puis les candidats du premier appel.")
        appendLine()
        appendLine("| Cas | Attendu | " + options.modeles.joinToString(" | ") { it.nom } + " |")
        appendLine("|---|---|" + options.modeles.joinToString("") { "---|" })
        for (cas in jeu.cas) {
            val cellules = options.modeles.map { modele ->
                val liste = appels.filter { it.cas.id == cas.id && it.modele == modele }
                val rangs = liste.joinToString("·") { a -> if (!a.ok) "err" else a.rang?.let { (it + 1).toString() } ?: "✗" }
                val premiers = liste.firstOrNull()?.candidats?.take(3)?.joinToString(", ") { "${it.mot} (${it.debut})" }.orEmpty()
                "$rangs — ${premiers.replace("|", "/")}"
            }
            appendLine("| ${cas.id} | ${cas.attendus.first()} | ${cellules.joinToString(" | ")} |")
        }
        appendLine()

        val problemes = appels.filter { !it.jsonValide }
        if (problemes.isNotEmpty()) {
            appendLine("## Appels en erreur ou JSON invalide")
            appendLine()
            for (a in problemes) {
                appendLine("- ${a.cas.id}, ${a.modele.nom}, ${a.condition.name.lowercase()} : ${a.statut}, ${a.raison.orEmpty().replace("\n", " ")} — `${a.brut.take(100).replace("\n", " ").replace("`", "'")}`")
            }
            appendLine()
        }

        val incoherents = appels.flatMap { a -> a.candidats.filter { !ComparaisonMots.commencePar(it.mot, it.debut) }.map { a.modele.nom to it } }
        if (incoherents.isNotEmpty()) {
            appendLine("## Débuts qui ne commencent pas le mot, à l'oreille (clé phonétique)")
            appendLine()
            incoherents.groupBy { it.first }.forEach { (modele, liste) ->
                appendLine("- $modele : " + liste.map { "${it.second.debut} → ${it.second.mot}" }.distinct().joinToString(", "))
            }
            appendLine()
        }
    }
}
