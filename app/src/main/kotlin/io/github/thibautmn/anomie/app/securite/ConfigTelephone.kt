package io.github.thibautmn.anomie.app.securite

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import io.github.thibautmn.anomie.llm.ConfigLlm
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.StringReader
import java.security.KeyStore
import java.util.Properties
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Configuration du LLM sur le téléphone : URL, modèle, modèle de repli et clé. Jamais en dur.
 *
 * Phase 3 : la configuration arrive du PC par `./gradlew :app:configurerTelephone`, qui l'écrit
 * dans le stockage privé de l'application (`run-as`, sans fichier sur la mémoire partagée).
 * Au démarrage, l'application la lit, chiffre la clé avec une clé AES de l'Android Keystore
 * (qui ne quitte jamais le téléphone), puis efface le fichier en clair.
 */
class ConfigTelephone(
    val llm: ConfigLlm,
    /** Modèle utilisé au réessai d'une recherche, si le premier appel a échoué (décision de la Phase 2). */
    val modeleRepli: String?,
    /** Code de la porte des réglages (coin de l'écran puis code). */
    val codePorte: String,
) {
    fun modelePour(essai: Int): String = if (essai > 1 && !modeleRepli.isNullOrBlank()) modeleRepli else llm.modele

    override fun toString() = "ConfigTelephone($llm, repli=$modeleRepli)"

    companion object {
        /** Code par défaut si aucun n'a été fourni (pas de chiffre répété, ni de ligne sur le pavé). */
        const val CODE_PAR_DEFAUT = "3141"

        private const val ALIAS = "anomie-cle-llm"
        private const val IMPORT = "import/config.properties"
        private const val STOCKAGE = "secret/llm.json"
        private val json = Json { ignoreUnknownKeys = true }

        @Serializable
        private data class Stockee(
            val baseUrl: String,
            val modele: String,
            val repli: String? = null,
            /** Absent : « none » ; vide : non envoyé (voir ConfigLlm.depuisProprietes). */
            val raisonnement: String? = "none",
            val iv: String,
            val cle: String,
            val codePorte: String? = null,
        )

        /**
         * Importe la configuration déposée par le PC, s'il y en a une. Le fichier en clair est
         * effacé dans tous les cas, même illisible. Rend un message pour le journal, ou null.
         */
        fun importer(context: Context): String? {
            val fichier = File(context.filesDir, IMPORT)
            if (!fichier.isFile) return null
            return try {
                val p = Properties().apply { load(StringReader(fichier.readText())) }
                fun valeur(nom: String) = p.getProperty(nom)?.trim()?.takeIf { it.isNotEmpty() }
                val config = ConfigLlm.depuisProprietes(p) // vérifie URL, modèle et clé
                val (iv, chiffree) = chiffrer(config.cle)
                val stockee = Stockee(
                    baseUrl = config.baseUrl,
                    modele = config.modele,
                    repli = valeur("mammouth.repli"),
                    raisonnement = config.effortRaisonnement ?: "",
                    iv = iv,
                    cle = chiffree,
                    codePorte = valeur("porte.code"),
                )
                File(context.filesDir, STOCKAGE).apply { parentFile?.mkdirs() }
                    .writeText(json.encodeToString(Stockee.serializer(), stockee))
                "configuration importée : ${config.baseUrl}, modèle ${config.modele}, repli ${stockee.repli ?: "aucun"}"
            } catch (e: Exception) {
                "configuration illisible, ignorée : ${e.javaClass.simpleName}"
            } finally {
                fichier.delete()
                fichier.parentFile?.delete() // le dossier d'import, vide : recréé à chaque envoi
            }
        }

        /** La configuration chiffrée, ou null si elle n'a jamais été importée (le LLM est alors coupé). */
        fun charger(context: Context): ConfigTelephone? {
            val f = File(context.filesDir, STOCKAGE)
            if (!f.isFile) return null
            val s = json.decodeFromString(Stockee.serializer(), f.readText())
            val raisonnement = s.raisonnement?.ifEmpty { null }
            return ConfigTelephone(
                ConfigLlm(s.baseUrl, s.modele, dechiffrer(s.iv, s.cle), effortRaisonnement = raisonnement),
                s.repli,
                s.codePorte ?: CODE_PAR_DEFAUT,
            )
        }

        /** Le code de la porte, même sans configuration du LLM. */
        fun codePorte(context: Context): String {
            val f = File(context.filesDir, STOCKAGE)
            if (!f.isFile) return CODE_PAR_DEFAUT
            return runCatching { json.decodeFromString(Stockee.serializer(), f.readText()).codePorte }.getOrNull() ?: CODE_PAR_DEFAUT
        }

        private fun cleAes(): SecretKey {
            val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
            val generateur = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            generateur.init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
            return generateur.generateKey()
        }

        private fun chiffrer(texte: String): Pair<String, String> {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.ENCRYPT_MODE, cleAes())
            val donnees = c.doFinal(texte.toByteArray(Charsets.UTF_8))
            return Base64.encodeToString(c.iv, Base64.NO_WRAP) to Base64.encodeToString(donnees, Base64.NO_WRAP)
        }

        private fun dechiffrer(iv: String, donnees: String): String {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, cleAes(), GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)))
            return c.doFinal(Base64.decode(donnees, Base64.NO_WRAP)).toString(Charsets.UTF_8)
        }
    }
}
