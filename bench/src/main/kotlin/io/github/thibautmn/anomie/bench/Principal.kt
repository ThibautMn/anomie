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
import io.github.thibautmn.anomie.core.conversation.Reglages
import io.github.thibautmn.anomie.core.evenements.Evenement
import io.github.thibautmn.anomie.core.protocole.Transcription
import io.github.thibautmn.anomie.core.voix.ReferencesVoix
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.system.exitProcess
import kotlinx.coroutines.runBlocking

private const val AIDE = """Banc d'anomie (Phase 2).

  modeles   compare les modèles Mammouth sur les cas écrits à la main (PAYANT)
      --cas bench/cas/cas_v1.jsonl   --profil bench/cas/profil.json
      --modeles gpt-6-luna:none,claude-haiku-5-5:none,mistral-small-2603:none,glm-5.3-flash:minimal
      --conditions chaud,froid   --repetitions 1   --limite N (N premiers cas)   --sans-memoire
      --sortie bench/resultats

  audio transcrire   fait passer des WAV dans la chaîne de :core avec chaque moteur de reconnaissance
      --wav a.wav,b.wav   --moteurs vosk,kroko,…   --reference "texte attendu"
  audio enregistrer  enregistre le protocole au micro du PC (hors de Gradle : bench/build/install/bench/bin/bench)
      --dossier donnees-privees/enregistrements/pc-AAAA-MM-JJ   --protocole bench/audio/protocole_v1.jsonl   --refaire
  audio analyser     essai audio complet sur un dossier d'enregistrements du protocole (PC ou téléphone)
      --dossier …   --moteurs …   --empreintes …   --empreinte-chaine 3dspeaker_speech_campplus_sv_en_voxceleb_16k
      --gain-db 12 (gain numérique avant la chaîne)   --reglages reglages.json (partiel)   --suffixe nom

  Lancer par Gradle :  ./gradlew :bench:run --args="modeles --limite 3"
"""

fun main(args: Array<String>) {
    val commande = args.firstOrNull()
    val a = Arguments(args.drop(1))
    val code = when (commande) {
        "modeles" -> modeles(a)
        "audio" -> audio(a)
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
    )
    val banc = BancModeles(ConfigurationLocale.llm(), jeu, options)
    val total = banc.nombreAppels
    println("Banc des modèles : ${jeu.cas.size} cas × ${options.modeles.size} modèles × ${options.conditions.size} conditions × ${options.repetitions} = $total appels")
    println("Modèles : ${options.modeles.joinToString()}")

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
            for (chemin in a.liste("wav", emptyList())) {
                val audio = Wav.lire(File(chemin))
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
            val gainDb = a.texte("gain-db")?.toDouble() ?: 0.0
            val enregistrements = Enregistrement.charger(dossier, protocole).map { if (gainDb == 0.0) it else it.amplifie(gainDb) }
            println("${enregistrements.size} enregistrements du protocole trouvés dans ${dossier.path}" + if (gainDb != 0.0) ", gain de $gainDb dB" else "")
            // Réglages partiels en JSON (les champs absents gardent leur valeur par défaut), pour essayer d'autres seuils.
            val reglages = a.texte("reglages")?.let { Reglages.depuisJson(File(it).readText()) } ?: Reglages()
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
