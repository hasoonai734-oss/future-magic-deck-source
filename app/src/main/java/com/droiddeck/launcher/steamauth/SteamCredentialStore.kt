package com.droiddeck.launcher.steamauth

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.first
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Future Magic Deck: optional at-rest storage for Steam's own refresh token, so a signed-in
 * player need not type the password again. It is encrypted with an AES-GCM key held in the
 * Android Keystore (hardware-backed where available); the key never leaves the Keystore and the
 * password is never stored at all. Storing the token is opt-in; by default we keep nothing and
 * rely on the Steam client's own cached login.
 */
object SteamCredentialStore {
    private const val KEY_ALIAS = "fmd_steam_refresh_key"
    private const val TRANSFORM = "AES/GCM/NoPadding"
    private const val IV_LEN = 12
    private const val TAG_BITS = 128

    private val ACCOUNT = stringPreferencesKey("account")
    private val TOKEN = stringPreferencesKey("token_gcm")

    private val Context.store: DataStore<Preferences> by preferencesDataStore(name = "steam_credentials")

    private fun secretKey(): SecretKey {
        val keystore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keystore.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build(),
        )
        return generator.generateKey()
    }

    suspend fun save(context: Context, accountName: String, refreshToken: String) {
        val cipher = Cipher.getInstance(TRANSFORM)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val iv = cipher.iv
        val ct = cipher.doFinal(refreshToken.toByteArray(Charsets.UTF_8))
        val packed = Base64.encodeToString(iv + ct, Base64.NO_WRAP)
        context.applicationContext.store.edit {
            it[ACCOUNT] = accountName
            it[TOKEN] = packed
        }
    }

    suspend fun load(context: Context): Pair<String, String>? {
        val prefs = context.applicationContext.store.data.first()
        val account = prefs[ACCOUNT] ?: return null
        val packed = prefs[TOKEN] ?: return null
        return try {
            val blob = Base64.decode(packed, Base64.NO_WRAP)
            val cipher = Cipher.getInstance(TRANSFORM)
            cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(TAG_BITS, blob, 0, IV_LEN))
            val plain = cipher.doFinal(blob, IV_LEN, blob.size - IV_LEN)
            account to String(plain, Charsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }

    suspend fun clear(context: Context) {
        context.applicationContext.store.edit { it.clear() }
    }
}
