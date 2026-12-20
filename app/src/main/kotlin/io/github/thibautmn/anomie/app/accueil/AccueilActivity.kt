package io.github.thibautmn.anomie.app.accueil

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.graphics.Color
import io.github.thibautmn.anomie.app.ecoute.ServiceEcoute
import io.github.thibautmn.anomie.app.securite.ConfigTelephone

/**
 * L'écran d'accueil du téléphone (catégorie HOME) : après un redémarrage, Android l'affiche,
 * et c'est depuis lui, visible, que le service d'écoute peut ouvrir le micro.
 *
 * Pour elle : fond noir, le mot en très gros avec la photo d'un proche, et trois très gros
 * boutons en bas à gauche (Oui, Non / autre, Stop). Aucun texte indispensable : la voix suffit.
 *
 * En haut à droite, pour les proches et le développeur : Pause / Écouter, qui arrête l'écoute
 * ou la reprend.
 *
 * Pour le développeur : 5 appuis dans le coin en haut à gauche, puis le code, ouvrent l'atelier
 * (état de l'écoute, autres applications, paramètres d'Android, labo).
 */
class AccueilActivity : ComponentActivity() {

    private var permissionsDemandees = false
    private val demandePermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) ServiceEcoute.demarrerSaufArretVoulu(this)
    }
    private var mode by mutableStateOf(Mode.ACCUEIL)

    enum class Mode { ACCUEIL, CODE, ATELIER }

    companion object {
        const val EXTRA_RELANCER = "relancer"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        afficherSurEcranVerrouille()
        // Écran d'accueil : le bouton Retour ne mène nulle part.
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (mode != Mode.ACCUEIL) mode = Mode.ACCUEIL
            }
        })
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(background = Color.Black, surface = Color.Black)) {
                Surface(Modifier.fillMaxSize(), color = Color.Black) {
                    Racine(
                        mode = mode,
                        changerMode = { mode = it },
                        codeAttendu = { ConfigTelephone.codePorte(this) },
                        garderAllume = ::garderAllume,
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            // Visible : le service peut ouvrir le micro (ou le rouvrir s'il était muet), sauf
            // si l'écoute a été arrêtée exprès (bouton Pause).
            // « relancer » : envoyé par ./gradlew :app:configurerTelephone, pour importer la configuration.
            val relancer = intent?.getBooleanExtra(EXTRA_RELANCER, false) == true
            intent?.removeExtra(EXTRA_RELANCER)
            if (relancer) ServiceEcoute.demarrer(this, relancer = true) else ServiceEcoute.demarrerSaufArretVoulu(this)
        } else if (!permissionsDemandees) {
            permissionsDemandees = true
            val demandees = buildList {
                add(Manifest.permission.RECORD_AUDIO)
                if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
            }
            demandePermissions.launch(demandees.toTypedArray())
        }
    }

    override fun onPause() {
        super.onPause()
        if (mode == Mode.CODE) mode = Mode.ACCUEIL
    }

    @Suppress("DEPRECATION") // FLAG_SHOW_WHEN_LOCKED : seul moyen avant Android 8.1
    private fun afficherSurEcranVerrouille() {
        if (Build.VERSION.SDK_INT >= 27) setShowWhenLocked(true) else window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED)
    }

    /** Pendant qu'un mot est affiché, l'écran reste allumé. */
    private fun garderAllume(oui: Boolean) {
        if (oui) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }
}
