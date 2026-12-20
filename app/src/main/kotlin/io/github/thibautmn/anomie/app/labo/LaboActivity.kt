package io.github.thibautmn.anomie.app.labo

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import io.github.thibautmn.anomie.app.audio.Dossiers
import io.github.thibautmn.anomie.app.audio.EnregistreurProtocole
import io.github.thibautmn.anomie.app.audio.Micros
import io.github.thibautmn.anomie.app.audio.SourceMicro
import io.github.thibautmn.anomie.app.ecoute.ServiceEcoute
import io.github.thibautmn.anomie.app.moteurs.BancVitesse
import io.github.thibautmn.anomie.app.moteurs.CatalogueMoteurs
import io.github.thibautmn.anomie.app.moteurs.CreationEmpreinte
import io.github.thibautmn.anomie.app.moteurs.ReconnaissanceAndroid
import io.github.thibautmn.anomie.app.synthese.EssaiSynthese
import io.github.thibautmn.anomie.core.protocole.ElementProtocole
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Application « labo » de la Phase 2, pour le développeur (texte permis : ce n'est pas son
 * interface à elle). Les essais automatiques se lancent aussi depuis le PC :
 *
 *   adb shell am start -n io.github.thibautmn.anomie/io.github.thibautmn.anomie.app.labo.LaboActivity --es tache vitesse [--es moteurs vosk,kroko] [--es dossier <chemin>]
 *
 * tâches : vitesse, synthese, speechrecognizer, disponibilite, telecharger-fr, empreinte,
 * ecoute, ecoute-arret, essai (--es dossier <WAV ou dossier> [--el pause_ms 20000]),
 * afficher (--es mot …, contrôle de l'écran d'accueil), jouer (--es dossier <WAV> : sur le
 * haut-parleur, pour essayer le vrai micro sans parler).
 * Suivi : `adb logcat -s anomie`.
 *
 * Phase 3 : l'écoute est celle de l'application (service d'écoute, journal du jour). Le labo la
 * suspend à son ouverture, pour garder le micro à ses enregistrements ; elle reprend au retour
 * à l'écran d'accueil. Il n'est plus dans le lanceur : on l'ouvre depuis l'atelier ou par adb.
 */
class LaboActivity : ComponentActivity() {

    private lateinit var dossiers: Dossiers
    private lateinit var protocole: List<ElementProtocole>
    private lateinit var enregistreur: EnregistreurProtocole
    private var tache: Job? = null
    private val log: (String) -> Unit = JournalLabo::ecrire

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        dossiers = Dossiers(this)
        protocole = ElementProtocole.lire(assets.open("protocole_v1.jsonl").bufferedReader().readText())
        enregistreur = EnregistreurProtocole(dossiers, protocole)
        demanderPermissions()
        val tacheDemandee = intent?.getStringExtra("tache")
        if (tacheDemandee !in setOf("ecoute", "essai", "afficher", "jouer") && ServiceEcoute.etat.value.actif) {
            ServiceEcoute.arreter(this, voulu = false)
            log("Écoute suspendue pendant le labo (elle reprend au retour à l'écran d'accueil)")
        }
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(Modifier.fillMaxSize(), color = Color.Black) { Ecran() }
            }
        }
        intent?.let { traiterIntention(it) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        traiterIntention(intent)
    }

    private fun demanderPermissions() {
        val manquantes = buildList {
            add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (manquantes.isNotEmpty()) requestPermissions(manquantes.toTypedArray(), 1)
    }

    private fun traiterIntention(i: Intent) {
        val t = i.getStringExtra("tache") ?: return
        val moteurs = i.getStringExtra("moteurs")?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }
        val dossier = i.getStringExtra("dossier")?.let { File(it) }
        when (t) {
            "vitesse" -> vitesse(dossier, moteurs)
            "synthese" -> synthese()
            "speechrecognizer" -> speechRecognizer(dossier)
            "disponibilite" -> lancer("disponibilité") { log(ReconnaissanceAndroid(this, dossiers, log).disponibilite()) }
            "telecharger-fr" -> lancer("téléchargement du français") { ReconnaissanceAndroid(this, dossiers, log).telechargerFrancais() }
            "empreinte" -> empreinte(dossier)
            "ecoute" -> ServiceEcoute.demarrer(this, relancer = true)
            "ecoute-arret" -> ServiceEcoute.arreter(this, voulu = true)
            "jouer" -> {
                // Essai du vrai micro sans parler : un WAV joué sur le haut-parleur pendant l'écoute.
                val f = dossier ?: error("--es dossier <fichier WAV> manquant")
                log("Lecture sur le haut-parleur : ${f.name}")
                android.media.MediaPlayer().apply {
                    setAudioAttributes(android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_MEDIA).build())
                    setDataSource(f.path)
                    setOnCompletionListener { it.release() }
                    prepare()
                    start()
                }
            }
            "afficher" -> {
                // Contrôle de l'écran d'accueil : le mot (--es mot …) y est montré 20 s.
                ServiceEcoute.montrerPourEssai(i.getStringExtra("mot"))
                startActivity(Intent(this, io.github.thibautmn.anomie.app.accueil.AccueilActivity::class.java))
                window.decorView.postDelayed({ ServiceEcoute.montrerPourEssai(null) }, 20_000)
            }
            "essai" -> {
                val chemin = dossier?.path ?: dossiers.essais.path
                log("Essai de bout en bout sur $chemin")
                ServiceEcoute.demarrer(this, essai = chemin, pauseMs = i.getLongExtra("pause_ms", 20_000))
            }
            else -> log("Tâche inconnue : $t")
        }
    }

    // ------------------------------------------------------------------ tâches

    private fun lancer(nom: String, bloc: suspend () -> Unit) {
        if (tache?.isActive == true) {
            log("Une tâche tourne déjà")
            return
        }
        tache = lifecycleScope.launch {
            log("— $nom")
            try {
                bloc()
                log("— $nom : terminé")
            } catch (e: Throwable) {
                log("— $nom : échec, $e")
            }
        }
    }

    /** Les WAV d'un dossier (par défaut `essais/`, poussé par adb), avec leurs références. */
    private fun enregistrements(dossier: File?): Pair<List<File>, Map<String, String>> {
        val d = dossier ?: dossiers.essais
        val wavs = d.listFiles().orEmpty().filter { it.extension == "wav" }.sorted()
        val references = protocole.filter { it.reference.isNotBlank() }.associate { it.id to it.reference }.toMutableMap()
        File(d, "references.tsv").takeIf { it.isFile }?.readLines()?.forEach { l ->
            l.split('\t').takeIf { it.size >= 2 }?.let { references[it[0]] = it[1] }
        }
        return wavs to references
    }

    private fun vitesse(dossier: File?, moteurs: List<String>?) = lancer("vitesse des moteurs") {
        val (wavs, references) = enregistrements(dossier)
        require(wavs.isNotEmpty()) { "aucun WAV dans ${dossier ?: "essais/"}" }
        val liste = moteurs ?: CatalogueMoteurs.disponibles(dossiers.modeles)
        withContext(Dispatchers.Default) { BancVitesse(dossiers, log).executer(wavs, liste, references) }
    }

    private fun synthese() = lancer("synthèse vocale") {
        val debuts = EssaiSynthese.lireDebuts(File(dossiers.racine, "debuts.tsv"))
        EssaiSynthese(this, dossiers, log).executer(debuts)
    }

    private fun speechRecognizer(dossier: File?) = lancer("SpeechRecognizer") {
        val r = ReconnaissanceAndroid(this, dossiers, log)
        log(r.disponibilite())
        val (wavs, references) = enregistrements(dossier)
        require(wavs.isNotEmpty()) { "aucun WAV dans ${dossier ?: "essais/"}" }
        r.transcrire(wavs, references)
    }

    private fun empreinte(dossier: File?) = lancer("création de l'empreinte") {
        val seance = dossier ?: dossiers.enregistrements.listFiles().orEmpty().filter { it.isDirectory }.maxByOrNull { it.lastModified() }
            ?: throw IllegalStateException("aucune séance enregistrée")
        val micro = if ("-jack-" in seance.name) io.github.thibautmn.anomie.core.audio.IdMicro.JACK else io.github.thibautmn.anomie.core.audio.IdMicro.TELEPHONE
        withContext(Dispatchers.Default) { CreationEmpreinte(dossiers, log).creer(seance, micro) }
    }

    // ------------------------------------------------------------------ écran

    @Composable
    private fun Ecran() {
        var onglet by remember { mutableIntStateOf(0) }
        Column(Modifier.fillMaxSize().padding(8.dp)) {
            PrimaryTabRow(selectedTabIndex = onglet, containerColor = Color.Black) {
                listOf("Enregistrer", "Essais", "Écoute").forEachIndexed { i, t ->
                    Tab(selected = onglet == i, onClick = { onglet = i }, text = { Text(t, fontSize = 18.sp) })
                }
            }
            Box(Modifier.weight(1f).fillMaxWidth().padding(top = 8.dp)) {
                when (onglet) {
                    0 -> OngletEnregistrer()
                    1 -> OngletEssais()
                    else -> OngletEcoute()
                }
            }
            Journal(Modifier.height(220.dp).fillMaxWidth())
        }
    }

    @Composable
    private fun Journal(modifier: Modifier) {
        val lignes by JournalLabo.lignes.collectAsStateWithLifecycle()
        val etat = rememberLazyListState()
        LaunchedEffect(lignes.size) { if (lignes.isNotEmpty()) etat.scrollToItem(lignes.lastIndex) }
        LazyColumn(modifier.background(Color(0xFF111111)).padding(4.dp), state = etat) {
            items(lignes) { Text(it, fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = Color(0xFFBBBBBB)) }
        }
    }

    @Composable
    private fun OngletEnregistrer() {
        val etat by enregistreur.etat.collectAsStateWithLifecycle()
        val micros = remember { Micros.entrees(this) }
        var micro by remember { mutableStateOf<AudioDeviceInfo?>(micros.firstOrNull { it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET } ?: micros.firstOrNull()) }
        var source by remember { mutableStateOf(SourceMicro.RECONNAISSANCE) }
        val e = protocole[etat.index]
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                micros.forEach { d -> FilterChip(selected = micro?.id == d.id, onClick = { micro = d }, label = { Text(Micros.libelle(d)) }, enabled = !etat.enCours) }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                SourceMicro.entries.forEach { s -> FilterChip(selected = source == s, onClick = { source = s }, label = { Text(s.libelle) }, enabled = !etat.enCours) }
            }
            if (!Micros.brutPrisEnCharge(this@LaboActivity)) Text("UNPROCESSED non garanti sur ce téléphone", color = Color.Gray, fontSize = 12.sp)
            OutlinedButton(onClick = { enregistreur.ouvrirSeance(micro, source) }, enabled = !etat.enCours) { Text("Ouvrir la séance de ce micro") }
            if (etat.dossier.isNotEmpty()) Text(etat.dossier.substringAfterLast('/'), color = Color.Gray, fontSize = 12.sp)
            Text("${etat.index + 1}/${protocole.size} · ${e.id} · ${e.conditions}" + if (e.id in etat.faits) " · déjà fait" else "", fontSize = 16.sp, color = Color(0xFF80CBC4))
            Text(e.consigne, fontSize = 18.sp, color = Color.White)
            if (e.texte.isNotBlank()) Text(e.texte, fontSize = 24.sp, fontWeight = FontWeight.Bold, color = Color(0xFFFFF59D))
            if (etat.enCours) {
                val couleur = when (etat.parlez) {
                    true -> Color(0xFF2E7D32)
                    false -> Color(0xFF424242)
                    null -> Color(0xFFB71C1C)
                }
                Box(Modifier.fillMaxWidth().height(90.dp).background(couleur).padding(8.dp)) {
                    Text(
                        when (etat.parlez) {
                            true -> "PARLEZ"
                            false -> "SILENCE"
                            null -> "● ENREGISTREMENT"
                        } + "   ${etat.ecouleMs / 1000} s" + if (e.dureeS > 0) " / ${e.dureeS} s" else "",
                        fontSize = 30.sp, color = Color.White, fontWeight = FontWeight.Bold,
                    )
                }
                Text("Niveau ${etat.niveauDb.toInt()} dB" + if (etat.saturation) " — SATURATION" else "", color = if (etat.saturation) Color.Red else Color.White)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { enregistreur.aller(etat.index - 1) }, enabled = !etat.enCours) { Text("◀") }
                if (etat.enCours) {
                    Button(onClick = { enregistreur.arreter() }) { Text("Fin", fontSize = 22.sp) }
                } else {
                    Button(onClick = { enregistreur.demarrer(micro, source) }) { Text(if (e.id in etat.faits) "Refaire" else "Enregistrer", fontSize = 22.sp) }
                }
                OutlinedButton(onClick = { enregistreur.aller(etat.index + 1) }, enabled = !etat.enCours) { Text("▶") }
            }
            Text("${etat.faits.size}/${protocole.size} enregistrés", color = Color.Gray)
        }
    }

    @Composable
    private fun OngletEssais() {
        val moteurs = remember { CatalogueMoteurs.disponibles(dossiers.modeles) }
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Modèles trouvés : ${moteurs.joinToString().ifEmpty { "aucun (adb push dans files/modeles/)" }}", color = Color.Gray, fontSize = 12.sp)
            Button(onClick = { vitesse(null, null) }) { Text("Vitesse des moteurs (dossier essais/)") }
            Button(onClick = { vitesse(dossiers.enregistrements.listFiles().orEmpty().filter { it.isDirectory }.maxByOrNull { it.lastModified() }, listOf("vosk", "kroko")) }) { Text("Vitesse sur la dernière séance (vosk, kroko)") }
            Button(onClick = { synthese() }) { Text("Synthèse vocale : latence et débuts") }
            Button(onClick = { speechRecognizer(null) }) { Text("SpeechRecognizer sur essais/") }
            OutlinedButton(onClick = { lancer("disponibilité") { log(ReconnaissanceAndroid(this@LaboActivity, dossiers, log).disponibilite()) } }) { Text("SpeechRecognizer : langues installées") }
            OutlinedButton(onClick = { lancer("téléchargement du français") { ReconnaissanceAndroid(this@LaboActivity, dossiers, log).telechargerFrancais() } }) { Text("Télécharger le français hors ligne") }
            Button(onClick = { empreinte(null) }) { Text("Créer mon empreinte (dernière séance)") }
            OutlinedButton(onClick = { JournalLabo.vider() }) { Text("Vider le journal") }
        }
    }

    @Composable
    private fun OngletEcoute() {
        val etat by ServiceEcoute.etat.collectAsStateWithLifecycle()
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Moteur et réglages : files/appli.json et files/reglages.json", color = Color.Gray, fontSize = 12.sp)
            if (etat.actif) {
                Button(onClick = { ServiceEcoute.arreter(this@LaboActivity, voulu = true) }) { Text("Arrêter l'écoute", fontSize = 20.sp) }
            } else {
                Button(onClick = { ServiceEcoute.demarrer(this@LaboActivity, relancer = true) }) { Text("Démarrer l'écoute", fontSize = 20.sp) }
            }
            Button(onClick = { ServiceEcoute.demarrer(this@LaboActivity, essai = dossiers.essais.path) }) { Text("Essai de bout en bout (WAV de essais/)") }
            if (etat.actif || etat.morceaux > 0) {
                Text("Moteur ${etat.moteur} · micro ${etat.micro} · ${etat.morceaux} morceaux · ${etat.blocages} blocages", color = Color.White)
                Text("Dernier délai blocage → indice : ${etat.derniereLatenceMs?.let { "$it ms" } ?: "—"}", color = Color.White)
                Text("Calcul : ${"%.1f".format(etat.cpuPourcent)} % d'un cœur · batterie ${etat.batterie}", color = Color.White)
                Text("Voix : ${etat.derniereVoix}", color = Color(0xFF80CBC4), fontSize = 18.sp)
                Text(etat.dernierTexte, color = Color(0xFFFFF59D), fontSize = 22.sp)
            }
            etat.erreur?.let { Text(it, color = Color.Red) }
        }
    }
}
