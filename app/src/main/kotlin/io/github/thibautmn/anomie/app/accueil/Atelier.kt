package io.github.thibautmn.anomie.app.accueil

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.thibautmn.anomie.app.ecoute.ServiceEcoute
import io.github.thibautmn.anomie.app.labo.LaboActivity

/**
 * L'atelier du développeur, derrière la porte (coin + code) : état de l'écoute, réglages
 * d'Android utiles à l'installation, accès aux autres applications puisque l'application est
 * l'écran d'accueil. Du texte, permis ici : ce n'est pas son interface à elle.
 * Les réglages de l'application eux-mêmes restent des fichiers en Phase 3 (écran en Phase 5).
 */
@Composable
fun Atelier(fermer: () -> Unit) {
    val context = LocalContext.current
    val etat by ServiceEcoute.etat.collectAsStateWithLifecycle()
    var applications by remember { mutableStateOf(false) }
    Column(
        Modifier.fillMaxSize().background(Color.Black).systemBarsPadding().padding(12.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("Atelier", color = Color.White, fontSize = 28.sp)
        val lignes = listOf(
            "Écoute" to if (etat.actif) (if (etat.pret) "active" else "démarrage…") + if (etat.essai) " (essai sur fichiers)" else "" else "arrêtée",
            "Moteur" to etat.moteur,
            "Micro" to etat.micro,
            "Empreinte" to etat.empreinte,
            "LLM" to etat.llm,
            "Morceaux / blocages" to "${etat.morceaux} / ${etat.blocages}",
            "Dernier délai blocage → indice" to (etat.derniereLatenceMs?.let { "$it ms" } ?: "—"),
            "Dernière voix" to etat.derniereVoix,
            "Calcul / batterie" to "%.1f %% d'un cœur · %s".format(etat.cpuPourcent, etat.batterie),
            "Journal" to etat.journal,
            "Écran d'accueil par défaut" to oui(estAccueilParDefaut(context)),
            "Afficher par-dessus (reprise)" to oui(Settings.canDrawOverlays(context)),
            "Batterie sans restriction" to oui(context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)),
        )
        lignes.forEach { (nom, valeur) -> Text("$nom : $valeur", color = Color(0xFFCFD8DC), fontSize = 15.sp) }
        etat.erreur?.let { Text("Erreur : $it", color = Color(0xFFFF8A80), fontSize = 15.sp) }

        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { ServiceEcoute.demarrer(context, relancer = true) }) { Text("Relancer l'écoute") }
            OutlinedButton(onClick = { ServiceEcoute.arreter(context, voulu = true) }) { Text("Arrêter l'écoute") }
            Button(onClick = { context.startActivity(Intent(context, LaboActivity::class.java)) }) { Text("Labo") }
            Button(onClick = { applications = !applications }) { Text("Applications") }
            OutlinedButton(onClick = { ouvrir(context, Intent(Settings.ACTION_SETTINGS)) }) { Text("Paramètres Android") }
            OutlinedButton(onClick = { ouvrir(context, Intent(Settings.ACTION_HOME_SETTINGS)) }) { Text("Écran d'accueil") }
            OutlinedButton(onClick = { ouvrir(context, Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))) }) { Text("Afficher par-dessus") }
            OutlinedButton(onClick = { demanderBatterie(context) }) { Text("Batterie sans restriction") }
            OutlinedButton(onClick = { ouvrir(context, Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))) }) { Text("Infos de l'application") }
            Button(onClick = fermer) { Text("Fermer", fontSize = 18.sp) }
        }
        if (applications) {
            val liste = remember { applicationsLancables(context) }
            liste.forEach { (nom, intention) ->
                OutlinedButton(onClick = { ouvrir(context, intention) }, modifier = Modifier.fillMaxWidth()) { Text(nom) }
            }
        }
    }
}

private fun oui(b: Boolean) = if (b) "oui" else "NON"

private fun ouvrir(context: Context, i: Intent) {
    try {
        context.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: Exception) {
        // écran absent sur ce téléphone
    }
}

/** Exemption de l'optimisation de la batterie (sur Samsung, régler aussi « Jamais mise en veille »). */
@SuppressLint("BatteryLife") // application d'une seule personne, hors Play Store : l'exemption est voulue
private fun demanderBatterie(context: Context) {
    ouvrir(context, Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}")))
}

private fun estAccueilParDefaut(context: Context): Boolean {
    val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
    return context.packageManager.resolveActivity(i, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName == context.packageName
}

private fun applicationsLancables(context: Context): List<Pair<String, Intent>> {
    val pm = context.packageManager
    val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    return pm.queryIntentActivities(i, 0)
        .filter { it.activityInfo.packageName != context.packageName }
        .map { r -> r.loadLabel(pm).toString() to Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setClassName(r.activityInfo.packageName, r.activityInfo.name) }
        .sortedBy { it.first.lowercase() }
}
