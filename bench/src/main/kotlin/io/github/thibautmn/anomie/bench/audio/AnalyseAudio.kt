package io.github.thibautmn.anomie.bench.audio

import io.github.thibautmn.anomie.bench.Statistiques
import io.github.thibautmn.anomie.bench.Statistiques.ms
import io.github.thibautmn.anomie.bench.Statistiques.part
import io.github.thibautmn.anomie.core.audio.ChaineAudio
import io.github.thibautmn.anomie.core.audio.GainNumerique
import io.github.thibautmn.anomie.core.audio.FREQUENCE_HZ
import io.github.thibautmn.anomie.core.audio.IdMicro
import io.github.thibautmn.anomie.core.audio.MorceauAudio
import io.github.thibautmn.anomie.core.audio.SpeechToText
import io.github.thibautmn.anomie.core.audio.SttChronometre
import io.github.thibautmn.anomie.core.audio.TransitionParole
import io.github.thibautmn.anomie.core.conversation.Entree
import io.github.thibautmn.anomie.core.conversation.MachineConversation
import io.github.thibautmn.anomie.core.conversation.Reglages
import io.github.thibautmn.anomie.core.evenements.CodecJsonl
import io.github.thibautmn.anomie.core.evenements.Evenement
import io.github.thibautmn.anomie.core.evenements.Rejeu
import io.github.thibautmn.anomie.core.prompt.ConstructeurPrompt
import io.github.thibautmn.anomie.core.protocole.ElementProtocole
import io.github.thibautmn.anomie.core.protocole.EmpreinteMoyenne
import io.github.thibautmn.anomie.core.protocole.Etiquettes
import io.github.thibautmn.anomie.core.protocole.Transcription
import io.github.thibautmn.anomie.core.voix.ReferencesVoix
import io.github.thibautmn.anomie.core.voix.TriVoix
import io.github.thibautmn.anomie.core.voix.Voix
import java.io.File
import java.time.LocalDateTime
import java.util.Locale

/** Un enregistrement du protocole, chargé : échantillons (16 kHz) et éventuelles étiquettes. */
class Enregistrement(val element: ElementProtocole, val echantillons: ShortArray, val etiquettes: Etiquettes?) {
    val dureeMs: Long get() = echantillons.size * 1000L / FREQUENCE_HZ

    /** Qui parle dans ce morceau : le développeur (« dev », qui tient sa place) ou une autre voix. */
    fun locuteur(debutMs: Long, finMs: Long): String = when (element.type) {
        "alternance" -> if (etiquettes?.parle(debutMs, finMs) == true) "dev" else "autre"
        "empreinte" -> element.locuteur
        else -> "dev"
    }

    fun amplifie(gainDb: Double) = Enregistrement(element, amplifier(echantillons, gainDb), etiquettes)

    companion object {
        /** Gain numérique fixe, écrêté : celui que la chaîne de l'application applique au micro. */
        fun amplifier(e: ShortArray, gainDb: Double): ShortArray = GainNumerique.appliquer(e, gainDb)

        fun charger(dossier: File, protocole: List<ElementProtocole>): List<Enregistrement> = protocole.mapNotNull { e ->
            val wav = File(dossier, "${e.id}.wav")
            if (!wav.isFile) null else Enregistrement(e, Wav.lire(wav), lireEtiquettes(File(dossier, "${e.id}.labels.json")))
        }
    }
}

/**
 * Essai audio sur PC (§ 9 de la spécification) : les enregistrements du protocole passent dans
 * la vraie chaîne de `:core` ([ChaineAudio], [TriVoix], [MachineConversation] rejouée en temps
 * simulé), avec chaque moteur de reconnaissance et chaque modèle d'empreinte.
 */
class AnalyseAudio(
    private val dossierModeles: File,
    private val reglages: Reglages = Reglages(),
    private val silero: ReglagesSilero = ReglagesSilero(),
) {
    private val fichierSilero = File(dossierModeles, "silero_vad.onnx")

    /** Silence ajouté à la fin, pour que le détecteur ferme le dernier morceau. */
    private val silenceFinal = ShortArray(FREQUENCE_HZ * 8 / 10)

    // ------------------------------------------------------------------ chaîne complète

    class Passage(val evenements: List<Evenement>, val stt: SttChronometre, val calculMs: Double)

    fun passer(echantillons: ShortArray, stt: SpeechToText, empreinte: EmpreinteSherpa?, references: ReferencesVoix): Passage {
        val chrono = SttChronometre(stt)
        val evenements = mutableListOf<Evenement>()
        val t0 = System.nanoTime()
        DetecteurSilero(fichierSilero, silero).use { detecteur ->
            // Les enregistrements ont déjà reçu leur gain (Enregistrement.amplifie) : pas de second gain ici.
            val sansGain = reglages.chaine.copy(gainDbParMicro = emptyMap(), gainDbParDefaut = 0.0)
            val chaine = ChaineAudio(detecteur, chrono, empreinte, TriVoix(reglages.voix, references), sansGain)
            val source = SourceWav(echantillons + silenceFinal, IdMicro.TELEPHONE)
            while (true) {
                val trame = source.lire() ?: break
                evenements += chaine.traiter(trame)
            }
        }
        return Passage(evenements, chrono, (System.nanoTime() - t0) / 1e6)
    }

    /**
     * Rejoue les événements dans la machine de conversation (LLM muet : seuls les blocages
     * comptent ici). Avec [forcerElle], chaque morceau est attribué à sa voix : on mesure
     * alors la reconnaissance seule, sans l'empreinte.
     */
    fun blocages(evenements: List<Evenement>, dureeMs: Long, forcerElle: Boolean = false): List<Evenement.Blocage> {
        val entrees = evenements.mapNotNull { e ->
            val f = if (forcerElle && e is Evenement.Morceau) e.copy(voix = Voix.ELLE) else e
            Entree.depuis(f)
        }
        val machine = MachineConversation(reglages, ConstructeurPrompt(ConstructeurPrompt.gabaritPrediction(), reglages.prompt, reglages.prediction))
        // Après la fin de l'enregistrement, le protocole demande 3 s de silence : on le suppose.
        return Rejeu(machine).executer(entrees, finMs = dureeMs + 3_000).evenements<Evenement.Blocage>()
    }

    // ------------------------------------------------------------------ empreinte

    fun morceaux(echantillons: ShortArray): List<MorceauAudio> {
        val resultat = mutableListOf<MorceauAudio>()
        DetecteurSilero(fichierSilero, silero).use { d ->
            val source = SourceWav(echantillons + silenceFinal)
            while (true) {
                val trame = source.lire() ?: break
                d.analyser(trame).filterIsInstance<TransitionParole.Fin>().forEach { resultat += it.morceau }
            }
        }
        return resultat
    }

    /** Moyenne des empreintes normalisées des morceaux d'au moins [dureeMinMs]. */
    fun reference(modele: EmpreinteSherpa, morceaux: List<MorceauAudio>, dureeMinMs: Long = 1_000): FloatArray {
        val vecteurs = morceaux.filter { it.dureeMs >= dureeMinMs }.map { modele.calculer(it) }.filter { it.isNotEmpty() }
        require(vecteurs.isNotEmpty()) { "Aucun morceau d'au moins $dureeMinMs ms pour créer l'empreinte" }
        return EmpreinteMoyenne.calculer(vecteurs)
    }

    // ------------------------------------------------------------------ rapport complet

    class LigneScenario(
        val moteur: String,
        val id: String,
        val conditions: String,
        val blocageAttendu: Boolean,
        val reference: String,
        val hypothese: String,
        val erreurs: Int,
        val motsReference: Int,
        val euhReference: Int,
        val euhHypothese: Int,
        val dernierMotJuste: Boolean,
        val blocageDetecte: Boolean,
        val blocageTexteSeul: Boolean,
        val regle: String?,
        val voix: String,
        val finsMs: List<Double>,
        val calculMs: Double,
        val dureeMs: Long,
    )

    class LigneEmpreinte(val modele: String, val id: String, val conditions: String, val locuteur: String, val debutMs: Long, val dureeMs: Long, val score: Float, val calculMs: Double)

    fun analyser(
        enregistrements: List<Enregistrement>,
        moteurs: List<String>,
        modelesEmpreinte: List<String>,
        empreinteChaine: String,
        sortie: File,
        journal: (String) -> Unit,
    ) {
        sortie.mkdirs()
        val enrolement = enregistrements.firstOrNull { it.element.id == "empreinte-pres-1" }
            ?: throw IllegalArgumentException("Il manque l'enregistrement empreinte-pres-1 (création de l'empreinte du développeur)")
        val morceauxParId = enregistrements.associate { it.element.id to morceaux(it.echantillons) }
        journal("Morceaux de parole : " + morceauxParId.entries.joinToString { "${it.key} ${it.value.size}" })

        // 1. Empreinte : chaque modèle, chaque morceau des autres enregistrements.
        val lignesEmpreinte = mutableListOf<LigneEmpreinte>()
        val references = mutableMapOf<String, FloatArray>()
        for (nom in modelesEmpreinte) {
            EmpreinteSherpa(File(dossierModeles, "$nom.onnx")).use { modele ->
                val ref = reference(modele, morceauxParId.getValue(enrolement.element.id))
                references[nom] = ref
                for (e in enregistrements) {
                    if (e === enrolement) continue
                    for (m in morceauxParId.getValue(e.element.id)) {
                        val t = System.nanoTime()
                        val v = modele.calculer(m)
                        val calcul = (System.nanoTime() - t) / 1e6
                        if (v.size != ref.size) continue
                        lignesEmpreinte += LigneEmpreinte(nom, e.element.id, e.element.conditions, e.locuteur(m.debutMs, m.finMs), m.debutMs, m.dureeMs, TriVoix.cosinus(v, ref), calcul)
                    }
                }
            }
            journal("Empreinte $nom : ${lignesEmpreinte.count { it.modele == nom }} morceaux notés")
        }

        // 2. Reconnaissance et blocages : chaque moteur, chaque scénario, avec l'empreinte retenue.
        val scenarios = enregistrements.filter { it.element.type == "scenario" }
        val lignesScenario = mutableListOf<LigneScenario>()
        val refsChaine = ReferencesVoix(empreinteChaine, commune = references[empreinteChaine])
        EmpreinteSherpa(File(dossierModeles, "$empreinteChaine.onnx")).use { empreinte ->
            for (nomMoteur in moteurs) {
                val moteur = CatalogueMoteurs.creer(nomMoteur, dossierModeles)
                try {
                    for (e in scenarios) {
                        val p = passer(e.echantillons, moteur, empreinte, refsChaine)
                        ecrireJournal(File(sortie, "journaux/$nomMoteur/${e.element.id}.jsonl"), e, nomMoteur, p.evenements)
                        val morceaux = p.evenements.filterIsInstance<Evenement.Morceau>()
                        val hypothese = morceaux.joinToString(" ") { it.texte }.trim()
                        val ref = e.element.reference
                        val duree = e.dureeMs + silenceFinal.size * 1000L / FREQUENCE_HZ
                        val b = blocages(p.evenements, duree)
                        lignesScenario += LigneScenario(
                            moteur = nomMoteur, id = e.element.id, conditions = e.element.conditions, blocageAttendu = e.element.blocage,
                            reference = ref, hypothese = hypothese,
                            erreurs = Transcription.erreurs(ref, hypothese), motsReference = Transcription.mots(ref).size,
                            euhReference = Transcription.hesitations(ref), euhHypothese = Transcription.hesitations(hypothese),
                            dernierMotJuste = Transcription.dernierMot(ref) == Transcription.dernierMot(hypothese),
                            blocageDetecte = b.isNotEmpty(), blocageTexteSeul = blocages(p.evenements, duree, forcerElle = true).isNotEmpty(),
                            regle = b.firstOrNull()?.regle?.name?.lowercase(),
                            voix = morceaux.joinToString("/") { "${it.voix.name.lowercase()}${it.ressemblance?.let { r -> String.format(Locale.ROOT, ":%.2f", r) } ?: ""}" },
                            finsMs = p.stt.finsMs.toList(), calculMs = p.calculMs, dureeMs = e.dureeMs,
                        )
                    }
                } finally {
                    (moteur as? AutoCloseable)?.close()
                }
                journal("Reconnaissance $nomMoteur : ${scenarios.size} scénarios")
            }
        }

        File(sortie, "scenarios.csv").writeText(csvScenarios(lignesScenario))
        File(sortie, "empreinte.csv").writeText(csvEmpreinte(lignesEmpreinte))
        File(sortie, "resume.md").writeText(resume(enregistrements, moteurs, modelesEmpreinte, empreinteChaine, lignesScenario, lignesEmpreinte))
    }

    private fun ecrireJournal(fichier: File, e: Enregistrement, moteur: String, evenements: List<Evenement>) {
        fichier.parentFile.mkdirs()
        val session = Evenement.Session(
            0, LocalDateTime.now().withNano(0).toString(), "banc-audio", reglages.enJson(),
            mapOf("enregistrement" to e.element.id, "moteur" to moteur, "conditions" to e.element.conditions),
        )
        fichier.writeText((listOf(session) + evenements).joinToString("\n", postfix = "\n") { CodecJsonl.encoder(it) })
    }

    // ------------------------------------------------------------------ sorties

    private fun csvScenarios(lignes: List<LigneScenario>): String = buildString {
        appendLine("moteur,id,conditions,blocage_attendu,blocage_detecte,blocage_texte_seul,regle,erreurs,mots_reference,euh_reference,euh_hypothese,dernier_mot_juste,fin_morceau_ms_max,calcul_ms,duree_ms,voix,reference,hypothese")
        for (l in lignes) {
            appendLine(
                listOf(
                    l.moteur, l.id, l.conditions, l.blocageAttendu, l.blocageDetecte, l.blocageTexteSeul, l.regle, l.erreurs, l.motsReference,
                    l.euhReference, l.euhHypothese, l.dernierMotJuste, l.finsMs.maxOrNull()?.let { Math.round(it) }, Math.round(l.calculMs), l.dureeMs,
                    l.voix, l.reference, l.hypothese,
                ).joinToString(",") { v -> v?.toString()?.let { if (',' in it || '"' in it) "\"" + it.replace("\"", "\"\"") + "\"" else it }.orEmpty() },
            )
        }
    }

    private fun csvEmpreinte(lignes: List<LigneEmpreinte>): String = buildString {
        appendLine("modele,id,conditions,locuteur,debut_ms,duree_ms,score,calcul_ms")
        for (l in lignes) appendLine("${l.modele},${l.id},\"${l.conditions}\",${l.locuteur},${l.debutMs},${l.dureeMs},${String.format(Locale.ROOT, "%.3f", l.score)},${String.format(Locale.ROOT, "%.1f", l.calculMs)}")
    }

    private fun resume(
        enregistrements: List<Enregistrement>,
        moteurs: List<String>,
        modelesEmpreinte: List<String>,
        empreinteChaine: String,
        scenarios: List<LigneScenario>,
        empreinte: List<LigneEmpreinte>,
    ): String = buildString {
        appendLine("# Essai audio — ${LocalDateTime.now().withNano(0)}")
        appendLine()
        appendLine("${enregistrements.size} enregistrements (${enregistrements.sumOf { it.dureeMs } / 1000} s). Empreinte de référence : empreinte-pres-1. Empreinte utilisée dans la chaîne : $empreinteChaine.")
        appendLine("Détecteur Silero : seuil ${silero.seuil}, silence ${silero.silenceMinS} s. Seuils de voix : elle ≥ ${reglages.voix.seuilElle} (${reglages.voix.seuilElleCourt} sous ${reglages.voix.dureeMinDecisionMs} ms), autre ≤ ${reglages.voix.seuilAutre}.")
        appendLine()

        appendLine("## Reconnaissance et blocages")
        appendLine()
        appendLine("« Texte seul » : la même chose en attribuant tous les morceaux à sa voix, pour séparer la reconnaissance de l'empreinte.")
        appendLine("Fin de morceau : temps de calcul sur ce PC entre la fin de la parole et le texte final (le téléphone sera plus lent).")
        appendLine()
        appendLine("| Moteur | Erreurs par mot | « euh » conservés | Dernier mot juste (blocages) | Blocages détectés | Texte seul | Fausses alertes | Texte seul | Fin de morceau p50 / max | Calcul / durée |")
        appendLine("|---|---|---|---|---|---|---|---|---|---|")
        for (m in moteurs) {
            val l = scenarios.filter { it.moteur == m }
            if (l.isEmpty()) continue
            val avec = l.filter { it.blocageAttendu }
            val sans = l.filter { !it.blocageAttendu }
            val fins = l.flatMap { it.finsMs }
            appendLine(
                "| $m | ${pourcent(l.sumOf { it.erreurs }, l.sumOf { it.motsReference })} | ${l.sumOf { minOf(it.euhHypothese, it.euhReference) }}/${l.sumOf { it.euhReference }} | " +
                    "${part(avec.count { it.dernierMotJuste }, avec.size)} | ${part(avec.count { it.blocageDetecte }, avec.size)} | ${part(avec.count { it.blocageTexteSeul }, avec.size)} | " +
                    "${part(sans.count { it.blocageDetecte }, sans.size)} | ${part(sans.count { it.blocageTexteSeul }, sans.size)} | " +
                    "${ms(Statistiques.centile(fins, 50.0))} / ${ms(fins.maxOrNull())} ms | ${String.format(Locale.ROOT, "%.2f", l.sumOf { it.calculMs } / l.sumOf { it.dureeMs })} |",
            )
        }
        appendLine()
        appendLine("### Transcriptions")
        appendLine()
        appendLine("| Scénario | Référence | " + moteurs.joinToString(" | ") + " |")
        appendLine("|---|---|" + moteurs.joinToString("") { "---|" })
        for (id in scenarios.map { it.id }.distinct()) {
            val l = scenarios.filter { it.id == id }
            val attendu = if (l.first().blocageAttendu) "**blocage**" else "sans"
            val cellules = moteurs.map { m ->
                val x = l.firstOrNull { it.moteur == m } ?: return@map ""
                val b = if (x.blocageDetecte) " ⚑" else if (x.blocageTexteSeul) " (⚑ texte seul)" else ""
                "${x.hypothese}$b"
            }
            appendLine("| $id ($attendu) | ${l.first().reference} | ${cellules.joinToString(" | ")} |")
        }
        appendLine()
        appendLine("⚑ : blocage détecté. Voix et ressemblance de chaque morceau dans `scenarios.csv`.")
        appendLine()

        if (empreinte.isNotEmpty()) {
            appendLine("## Empreinte vocale")
            appendLine()
            appendLine("Ressemblance (cosinus) de chaque morceau avec l'empreinte du développeur, par situation.")
            appendLine()
            appendLine("| Modèle | Situation | Locuteur | Morceaux | Moyenne | Min | Max | Décision actuelle elle / indécis / autre |")
            appendLine("|---|---|---|---|---|---|---|---|")
            for (modele in modelesEmpreinte) for ((cle, l) in empreinte.filter { it.modele == modele }.groupBy { it.id to it.locuteur }) {
                val s = l.map { it.score.toDouble() }
                val decisions = l.map { decision(it) }
                appendLine(
                    "| ${court(modele)} | ${cle.first} | ${cle.second} | ${l.size} | ${f2(Statistiques.moyenne(s))} | ${f2(s.minOrNull())} | ${f2(s.maxOrNull())} | " +
                        "${decisions.count { it == Voix.ELLE }} / ${decisions.count { it == Voix.INDECIS }} / ${decisions.count { it == Voix.AUTRE }} |",
                )
            }
            appendLine()
            appendLine("### Erreurs selon le seuil")
            appendLine()
            appendLine("Rejet à tort : un morceau du développeur sous le seuil. Acceptation à tort : un morceau d'une autre voix (télé, radio, autre personne) au-dessus.")
            appendLine()
            val seuils = (4..16).map { it * 0.05f }
            appendLine("| Modèle | Durée | " + seuils.joinToString(" | ") { String.format(Locale.ROOT, "%.2f", it) } + " |")
            appendLine("|---|---|" + seuils.joinToString("") { "---|" })
            for (modele in modelesEmpreinte) for ((nomDuree, filtre) in listOf<Pair<String, (LigneEmpreinte) -> Boolean>>("< 1 s" to { it.dureeMs < 1000 }, "≥ 1 s" to { it.dureeMs >= 1000 })) {
                val l = empreinte.filter { it.modele == modele && filtre(it) }
                val dev = l.filter { it.locuteur == "dev" }
                val autres = l.filter { it.locuteur != "dev" }
                if (l.isEmpty()) continue
                val cellules = seuils.map { s ->
                    val rejet = dev.count { it.score < s }
                    val accept = autres.count { it.score >= s }
                    "${pc(rejet, dev.size)} / ${pc(accept, autres.size)}"
                }
                appendLine("| ${court(modele)} | $nomDuree (${dev.size} dev, ${autres.size} autres) | ${cellules.joinToString(" | ")} |")
            }
            appendLine()
            appendLine("Chaque case : rejet à tort / acceptation à tort.")
            appendLine()
            appendLine("### Temps de calcul de l'empreinte (ce PC)")
            appendLine()
            for (modele in modelesEmpreinte) {
                val l = empreinte.filter { it.modele == modele }
                val parSeconde = l.map { it.calculMs / (it.dureeMs / 1000.0).coerceAtLeast(0.1) }
                appendLine("- ${court(modele)} : ${ms(Statistiques.centile(l.map { it.calculMs }, 50.0))} ms par morceau (p50), ${ms(Statistiques.centile(parSeconde, 50.0))} ms par seconde de parole")
            }
            appendLine()
        }
    }

    private fun decision(l: LigneEmpreinte): Voix {
        val v = reglages.voix
        val court = l.dureeMs < v.dureeMinDecisionMs
        return when {
            l.score >= (if (court) v.seuilElleCourt else v.seuilElle) -> Voix.ELLE
            l.score <= (if (court) v.seuilAutreCourt else v.seuilAutre) -> Voix.AUTRE
            else -> Voix.INDECIS
        }
    }

    private fun court(modele: String) = modele.removePrefix("3dspeaker_speech_").removePrefix("wespeaker_").removeSuffix("_16k")
    private fun f2(v: Double?) = v?.let { String.format(Locale.ROOT, "%.2f", it) } ?: "—"
    private fun pc(n: Int, total: Int) = if (total == 0) "—" else "${Math.round(100.0 * n / total)} %"
    private fun pourcent(n: Int, total: Int) = if (total == 0) "—" else "${Math.round(100.0 * n / total)} % ($n/$total)"
}
