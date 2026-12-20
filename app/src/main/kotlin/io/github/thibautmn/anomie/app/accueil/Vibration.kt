package io.github.thibautmn.anomie.app.accueil

import android.content.Context
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

/**
 * Vibration courte à chaque appui sur un gros bouton : la preuve que l'appui est reçu, sans
 * regarder l'écran. Usage « accessibilité » (Android 13+), pour ne pas dépendre du réglage
 * « vibration au toucher » du téléphone.
 */
object Vibration {
    private const val DUREE_MS = 70L

    fun courte(context: Context) {
        val vibreur = vibreur(context) ?: return
        if (!vibreur.hasVibrator()) return
        val effet = VibrationEffect.createOneShot(DUREE_MS, VibrationEffect.DEFAULT_AMPLITUDE)
        if (Build.VERSION.SDK_INT >= 33) {
            vibreur.vibrate(effet, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ACCESSIBILITY))
        } else {
            vibreur.vibrate(effet)
        }
    }

    private fun vibreur(context: Context): Vibrator? =
        if (Build.VERSION.SDK_INT >= 31) {
            context.getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            context.getSystemService(Vibrator::class.java)
        }
}
