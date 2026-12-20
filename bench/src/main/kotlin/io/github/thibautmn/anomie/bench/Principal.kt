package io.github.thibautmn.anomie.bench

import io.github.thibautmn.anomie.bench.audio.AnalyseAudio
import io.github.thibautmn.anomie.bench.audio.CatalogueMoteurs
import io.github.thibautmn.anomie.bench.audio.Enregistrement
import io.github.thibautmn.anomie.bench.audio.EnregistreurPc
import io.github.thibautmn.anomie.bench.audio.Wav
import io.github.thibautmn.anomie.bench.audio.lireProtocole
import io.github.thibautmn.anomie.bench.modeles.BancModeles
import io.github.thibautmn.anomie.bench.modeles.Condition
import io.github.thibautmn.anomie.bench.modeles.JeuDeCas
import io.github.thibautmn.anomie.bench.modeles.ModeleBanc
import io.github.thibautmn.anomie.bench.modeles.OptionsBanc
import io.github.thibautmn.anomie.bench.modeles.RapportBanc
import io.github.thibautmn.anomie.core.audio.GainNumerique
import io.github.thibautmn.anomie.core.audio.IdMicro
import io.github.thibautmn.anomie.core.conversation.Reglages
import io.github.thibautmn.anomie.core.evenements.Evenement
import io.github.thibautmn.anomie.core.protocole.Transcription
import io.github.thibautmn.anomie.core.voix.ReferencesVoix
import io.github.thibautmn.anomie.core.conversation.MachineConversation
import io.github.thibautmn.anomie.core.evenements.CodecJsonl
import io.github.thibautmn.anomie.core.evenements.RejeuJournal
import io.github.thibautmn.anomie.core.prompt.ConstructeurPrompt
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.system.exitProcess
import kotlinx.coroutines.runBlocking

private const val AIDE = """Banc d'anomie (Phases 2 et 3).

  modeles   compare les modèles Mammouth sur les cas écrits à la main (PAYANT)
      --cas bench/cas/cas_v1.jsonl   --profil bench/cas/profil.json
      --modeles gpt-6-luna:none,claude-haiku-5-5:none,mistral-small-2603:none,glm-5.3-flash:minimal
      --conditions chaud,froid   --repetitions 1   --limite N (N premiers cas)   --sans-memoire
      --gabarit prediction_v2 (prompts/<nom>.txt, pour comparer deux versions)
      --sortie bench/resultats

  audio transcrire   fait passer des WAV dans la chaîne de :core avec chaque moteur de reconnaissance
      --wav a.wav,b.wav   --moteurs vosk,kroko,…   --reference "texte attendu"   --gain-db 0
  audio enregistrer  enregistre le protocole au micro du PC (hors de Gradle : bench/build/install/bench/bin/bench)
      --dossier donnees-privees/enregistrements/pc-AAAA-MM-JJ   --protocole bench/audio/protocole_v1.jsonl   --refaire
  audio analyser     essai audio complet sur un dossier d'enregistrements du protocole (PC ou téléphone)
      --dossier …   --moteurs …   --empreintes …   --empreinte-chaine 3dspeaker_speech_campplus_sv_en_voxceleb_16k
      --gain-db 12 (gain numérique avant la chaîne ; par défaut, celui des réglages pour le micro du téléphone)
      --reglages reglages.json (partiel)   --suffixe nom

  rejouer   rejoue un journal du téléphone dans :core (LLM et synthèse reproduits d'après le journal)
      --journal donnees-privees/journaux/…/journal-….jsonl
      --reglages autres.json (partiel, appliqué par-dessus les réglages de la séance)
      Sans --reglages, les décisions doivent être identiques (code de sortie 1 sinon).

  Lancer par Gradle :  ./gradlew :bench:run --args="modeles --limite 3"
"""

fun main(args: Array<String>) {
    val commande = args.firstOrNull()
    val a = Arguments(args.drop(1))
    val code = when (commande) {
        "modeles" -> modeles(a)
        "audio" -> audio(a)
        "rejouer" -> rejouer(a)
        else -> {
            println(AIDE)
            if (commande == null || commande == "aide") 0 else 2
        }
    }
    exitProcess(code)
}

private fun horodatage(): String = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH-mm"))

private fun modeles(a: Arguments): Int {
    val complet = JeuDeCas.lire(File(a.texte("cas", "bench/cas/cas_v1.jsonl")), File(a.texte("profil", "bench/cas/profil.json")))
    val limite = a.entier("limite", complet.cas.size)
    val jeu = JeuDeCas(complet.profil, complet.cas.take(limite))
    val options = OptionsBanc(
        modeles = a.liste("modeles", ModeleBanc.PAR_DEFAUT).map(ModeleBanc::lire),
        conditions = a.liste("conditions", Condition.entries.map { it.name.lowercase() }).map { Condition.valueOf(it.uppercase()) },
        repetitions = a.entier("repetitions", 1),
        avecMemoire = !a.drapeau("sans-memoire"),
        gabarit = a.texte("gabarit", ConstructeurPrompt.GABARIT_PAR_DEFAUT),
    )
    val banc = BancModeles(ConfigurationLocale.llm(), jeu, options)
    val total = banc.nombreAppels
    println("Banc des modèles : ${jeu.cas.size} cas × ${options.modeles.size} modèles × ${options.conditions.size} conditions × ${options.repetitions} = $total appels")
    println("Modèles : ${options.modeles.joinToString()} ; gabarit : ${options.gabarit}")

    var n = 0
    val appels = runBlocking {
        banc.executer { appel ->
            n++
            val debut = appel.premierDebutMs?.let { "début $it ms (« ${appel.premierDebut} »)" } ?: "pas de début"
            val rang = if (!appel.ok) appel.statut else appel.rang?.let { "rang ${it + 1}" } ?: "absent"
            val valide = if (appel.jsonValide) "" else " JSON invalide : ${appel.raison}"
            println(
                "[$n/$total] ${appel.cas.id} ${appel.modele.nom} ${appel.condition.name.lowercase()} : $debut, " +
                    "total ${appel.totalMs ?: "—"} ms, $rang, 1er = ${appel.candidats.firstOrNull()?.mot ?: "—"}$valide",
            )
        }
    }
    val dossier = File(a.texte("sortie", "bench/resultats"), "modeles-${horodatage()}")
    RapportBanc(appels, jeu, options).ecrire(dossier)
    println("\nCoût réel : ${Statistiques.dollars(appels.sumOf { it.usage?.cout ?: 0.0 }, 4)} $")
    println("Résultats : ${dossier.path}/resume.md")
    return 0
}

private val dossierModeles = File("modeles")

private fun audio(a: Arguments): Int {
    val sous = a.libres.firstOrNull()
    val protocole = lireProtocole(File(a.texte("protocole", "bench/audio/protocole_v1.jsonl")))
    return when (sous) {
        "transcrire" -> {
            val moteurs = a.liste("moteurs", CatalogueMoteurs.disponibles(dossierModeles))
            val reference = a.texte("reference")
            val analyse = AnalyseAudio(dossierModeles)
            val gainDb = a.texte("gain-db")?.toDouble() ?: 0.0
            for (chemin in a.liste("wav", emptyList())) {
                val audio = GainNumerique.appliquer(Wav.lire(File(chemin)), gainDb)
                println("\n== $chemin (${audio.size / 16} ms)")
                for (nom in moteurs) {
                    val moteur = CatalogueMoteurs.creer(nom, dossierModeles)
                    try {
                        val p = analyse.passer(audio, moteur, null, ReferencesVoix.AUCUNE)
                        val texte = p.evenements.filterIsInstance<Evenement.Morceau>().joinToString(" | ") { it.texte }
                        val erreurs = reference?.let { r -> " — erreurs ${Transcription.erreurs(r, texte)}/${Transcription.mots(r).size}" }.orEmpty()
                        val fins = p.stt.finsMs.joinToString("/") { Math.round(it).toString() }
                        println(String.format(Locale.ROOT, "%-14s %s%s  [fin de morceau %s ms, calcul/durée %.2f]", nom, texte, erreurs, fins, p.calculMs / (audio.size / 16.0)))
                    } finally {
                        (moteur as? AutoCloseable)?.close()
                    }
                }
            }
            0
        }
        "enregistrer" -> {
            val dossier = File(a.texte("dossier", "donnees-privees/enregistrements/pc-${horodatage().take(10)}"))
            EnregistreurPc(dossier).executer(protocole, a.drapeau("refaire"))
            0
        }
        "analyser" -> {
            val dossier = File(a.texte("dossier") ?: error("--dossier manquant"))
            // Réglages partiels en JSON (les champs absents gardent leur valeur par défaut), pour essayer d'autres seuils.
            val reglages = a.texte("reglages")?.let { Reglages.depuisJson(File(it).readText()) } ?: Reglages()
            // Le gain est appliqué aux enregistrements eux-mêmes (l'étude de l'empreinte les voit aussi),
            // celui de l'application par défaut ; la chaîne du banc n'en ajoute pas (voir AnalyseAudio.passer).
            val gainDb = a.texte("gain-db")?.toDouble() ?: reglages.chaine.gainDb(IdMicro.TELEPHONE)
            val enregistrements = Enregistrement.charger(dossier, protocole).map { if (gainDb == 0.0) it else it.amplifie(gainDb) }
            println("${enregistrements.size} enregistrements du protocole trouvés dans ${dossier.path}, gain de $gainDb dB")
            val suffixe = a.texte("suffixe")?.let { "-$it" } ?: ""
            val sortie = File(a.texte("sortie", "bench/resultats"), "audio-${dossier.name}$suffixe-${horodatage()}")
            AnalyseAudio(dossierModeles, reglages).analyser(
                enregistrements,
                moteurs = a.liste("moteurs", CatalogueMoteurs.disponibles(dossierModeles)),
                modelesEmpreinte = a.liste("empreintes", CatalogueMoteurs.empreintes),
                empreinteChaine = a.texte("empreinte-chaine", CatalogueMoteurs.empreintes.first()),
                sortie = sortie,
                journal = ::println,
            )
            println("Résultats : ${sortie.path}/resume.md")
            0
        }
        else -> {
            println(AIDE)
            2
        }
    }
}

/** Rejeu fidèle d'un journal du téléphone ; n'affiche jamais les phrases entendues. */
private fun rejouer(a: Arguments): Int {
    val fichier = File(a.texte("journal") ?: error("--journal manquant"))
    // Tolérant : la dernière ligne d'un journal copié pendant l'écoute peut être incomplète.
    val lu = CodecJsonl.decoderTout(fichier.readText(), tolerant = true)
    if (lu.lignesIgnorees.isNotEmpty()) println("Lignes illisibles ignorées : ${lu.lignesIgnorees}")
    val journal = lu.evenements
    val session = journal.filterIsInstance<Evenement.Session>().firstOrNull() ?: error("pas de ligne session en tête du journal")
    val autres = a.texte("reglages")?.let { CodecJsonl.json.parseToJsonElement(File(it).readText()) }
    val base = session.reglages ?: JsonObject(emptyMap())
    val reglages = Reglages.depuisJson((if (autres == null) base else fusionner(base, autres)).toString())
    val machine = MachineConversation(reglages, ConstructeurPrompt(ConstructeurPrompt.gabaritPrediction(), reglages.prompt, reglages.prediction))
    val r = RejeuJournal.rejouer(journal, machine)

    fun compter(l: List<Evenement>) = l.groupingBy { it::class.simpleName }.eachCount()
    println("Journal ${fichier.name} : séance ${session.heure}, version ${session.version}, ${journal.size} événements")
    println("Décisions   journal ${compter(r.attendues)}")
    println("            rejeu   ${compter(r.obtenues)}")
    println("Blocages    journal " + r.attendues.filterIsInstance<Evenement.Blocage>().joinToString { "${it.t} ${it.regle}" })
    println("            rejeu   " + r.obtenues.filterIsInstance<Evenement.Blocage>().joinToString { "${it.t} ${it.regle}" })
    if (r.identique) {
        println("Identique : ${r.attendues.size} décisions, décalage maximal ${r.decalageMaxMs} ms")
    } else {
        println("${r.ecarts.size} écarts (10 premiers) :")
        r.ecarts.take(10).forEach { e ->
            println("  #${e.rang}  journal : ${e.attendue?.let(RejeuJournal::resume) ?: "—"}")
            println("        rejeu   : ${e.obtenue?.let(RejeuJournal::resume) ?: "—"}")
        }
    }
    return if (autres == null && !r.identique) 1 else 0
}

/** Réglages partiels par-dessus d'autres : les objets sont fusionnés, le reste remplacé. */
private fun fusionner(base: JsonElement, dessus: JsonElement): JsonElement =
    if (base is JsonObject && dessus is JsonObject) {
        JsonObject(base + dessus.mapValues { (cle, valeur) -> base[cle]?.let { fusionner(it, valeur) } ?: valeur })
    } else {
        dessus
    }
