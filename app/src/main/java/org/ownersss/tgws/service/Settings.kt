package org.ownersss.tgws.service

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.ownersss.tgws.Palette
import org.ownersss.tgws.ProxyMode
import org.ownersss.tgws.freshSecret
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private val Context.settings by preferencesDataStore("proxy")
private val portKey = intPreferencesKey("port")
private val secretKey = stringPreferencesKey("secret_v1")
private val darkKey = booleanPreferencesKey("dark")
private val modeKey = stringPreferencesKey("proxy_mode")
private val paletteKey = stringPreferencesKey("palette")
private val motionKey = booleanPreferencesKey("button_motion")

internal class Settings(private val context: Context) {
    class Saved(
        val port: Int, val secret: String, val dark: Boolean, val mode: ProxyMode,
        val palette: Palette, val motion: Boolean
    )

    private val key: SecretKey by lazy {
        val alias = "tgws.local.v1"
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        store.getKey(alias, null) as? SecretKey ?: run {
            val spec = KeyGenParameterSpec.Builder(
                alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build()
            KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
                .apply { init(spec) }.generateKey()
        }
    }

    suspend fun load(): Saved = withContext(Dispatchers.IO) {
        val prefs = context.settings.data.first()
        val port = prefs[portKey] ?: 1443
        val encoded = prefs[secretKey]
        val secret = if (encoded == null) {
            val generated = freshSecret()
            save(port, generated)
            generated
        } else {
            val bytes = Base64.decode(encoded, Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes, 0, 12))
            cipher.doFinal(bytes, 12, bytes.size - 12).decodeToString()
        }
        val mode = ProxyMode.entries.firstOrNull { it.name == prefs[modeKey] } ?: ProxyMode.DD
        val palette = Palette.entries.firstOrNull { it.name == prefs[paletteKey] } ?: Palette.MINT
        Saved(port, secret, prefs[darkKey] ?: true, mode, palette, prefs[motionKey] ?: true)
    }

    suspend fun save(port: Int, secret: String) = withContext(Dispatchers.IO) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val encoded = Base64.encodeToString(cipher.iv + cipher.doFinal(secret.toByteArray()), Base64.NO_WRAP)
        context.settings.edit {
            it[portKey] = port
            it[secretKey] = encoded
        }
    }

    suspend fun setDark(dark: Boolean) {
        context.settings.edit { it[darkKey] = dark }
    }

    suspend fun setMode(mode: ProxyMode) {
        context.settings.edit { it[modeKey] = mode.name }
    }

    suspend fun setPalette(palette: Palette) {
        context.settings.edit { it[paletteKey] = palette.name }
    }

    suspend fun setMotion(enabled: Boolean) {
        context.settings.edit { it[motionKey] = enabled }
    }
}
