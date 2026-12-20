package io.github.thibautmn.anomie.app.labo

import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * Les lignes affichées par le labo, recopiées dans logcat (étiquette « anomie ») pour suivre
 * les essais depuis le PC : `adb logcat -s anomie`.
 */
object JournalLabo {
    private val _lignes = MutableStateFlow<List<String>>(emptyList())
    val lignes: StateFlow<List<String>> = _lignes

    fun ecrire(ligne: String) {
        Log.i("anomie", ligne)
        _lignes.update { (it + ligne).takeLast(400) }
    }

    fun vider() = _lignes.update { emptyList() }
}

fun horodatage(): String = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH-mm-ss"))
