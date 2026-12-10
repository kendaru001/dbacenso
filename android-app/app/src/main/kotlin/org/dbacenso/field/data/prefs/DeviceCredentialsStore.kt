package org.dbacenso.field.data.prefs

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import org.dbacenso.field.BuildConfig
import org.dbacenso.field.domain.model.ServerUrlValidator

class DeviceCredentialsStore(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun isRegistered(): Boolean = !getDeviceToken().isNullOrBlank()

    fun saveCredentials(
        deviceId: String,
        deviceToken: String,
        brigadistaName: String,
        campaignName: String,
        groupName: String,
    ) {
        prefs.edit()
            .putString(KEY_DEVICE_ID, deviceId)
            .putString(KEY_ENCRYPTED_TOKEN, encrypt(deviceToken))
            .putString(KEY_BRIGADISTA_NAME, brigadistaName)
            .putString(KEY_CAMPAIGN_NAME, campaignName)
            .putString(KEY_GROUP_NAME, groupName)
            .commit()
    }

    fun getDeviceToken(): String? {
        val raw = prefs.getString(KEY_ENCRYPTED_TOKEN, null) ?: return null
        return try {
            decrypt(raw)
        } catch (_: GeneralSecurityException) {
            prefs.edit().remove(KEY_ENCRYPTED_TOKEN).commit()
            null
        } catch (_: IllegalArgumentException) {
            prefs.edit().remove(KEY_ENCRYPTED_TOKEN).commit()
            null
        }
    }

    fun getDeviceId(): String? = prefs.getString(KEY_DEVICE_ID, null)
    fun getBrigadistaName(): String? = prefs.getString(KEY_BRIGADISTA_NAME, null)
    fun getCampaignName(): String? = prefs.getString(KEY_CAMPAIGN_NAME, null)
    fun getGroupName(): String? = prefs.getString(KEY_GROUP_NAME, null)

    fun getBaseUrl(): String =
        prefs.getString(KEY_BASE_URL, DEFAULT_BASE_URL) ?: DEFAULT_BASE_URL

    fun isNightOledMode(): Boolean =
        prefs.getBoolean(KEY_NIGHT_OLED_MODE, false)

    fun setNightOledMode(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_NIGHT_OLED_MODE, enabled).apply()
    }

    fun setBaseUrl(url: String) {
        val cleaned = url.trim().trimEnd('/')
        if (cleaned.isNotBlank() && ServerUrlValidator.validate(cleaned, BuildConfig.DEBUG) == null) {
            prefs.edit().putString(KEY_BASE_URL, cleaned).commit()
        }
    }

    fun clearCredentials() {
        prefs.edit()
            .remove(KEY_DEVICE_ID)
            .remove(KEY_ENCRYPTED_TOKEN)
            .remove(KEY_BRIGADISTA_NAME)
            .remove(KEY_CAMPAIGN_NAME)
            .remove(KEY_GROUP_NAME)
            .commit()
    }

    private fun getOrCreateKey(forceRecreate: Boolean = false): SecretKey {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        if (forceRecreate) {
            runCatching { ks.deleteEntry(KEY_ALIAS) }
        } else {
            val existing = runCatching { ks.getKey(KEY_ALIAS, null) as? SecretKey }.getOrNull()
            if (existing != null) return existing
        }

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    private fun encrypt(plainText: String): String {
        val cipher = try {
            Cipher.getInstance(TRANSFORMATION).apply {
                init(Cipher.ENCRYPT_MODE, getOrCreateKey())
            }
        } catch (_: KeyPermanentlyInvalidatedException) {
            Cipher.getInstance(TRANSFORMATION).apply {
                init(Cipher.ENCRYPT_MODE, getOrCreateKey(forceRecreate = true))
            }
        } catch (_: GeneralSecurityException) {
            Cipher.getInstance(TRANSFORMATION).apply {
                init(Cipher.ENCRYPT_MODE, getOrCreateKey(forceRecreate = true))
            }
        }
        val iv = cipher.iv
        val encrypted = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
        val combined = ByteArray(1 + iv.size + encrypted.size)
        combined[0] = iv.size.toByte()
        System.arraycopy(iv, 0, combined, 1, iv.size)
        System.arraycopy(encrypted, 0, combined, 1 + iv.size, encrypted.size)
        return Base64.encodeToString(combined, Base64.NO_WRAP)
    }

    private fun decrypt(encoded: String): String {
        val combined = Base64.decode(encoded, Base64.NO_WRAP)
        require(combined.size > 13) { "Ciphertext corrupto" }
        val ivLen = combined[0].toInt() and 0xFF
        require(ivLen in 12..16 && combined.size > 1 + ivLen + 16) { "Longitud de IV AES-GCM inválida" }
        val iv = combined.copyOfRange(1, 1 + ivLen)
        val cipherText = combined.copyOfRange(1 + ivLen, combined.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
        return String(cipher.doFinal(cipherText), Charsets.UTF_8)
    }

    companion object {
        private const val PREFS_NAME = "dbacenso_secure_prefs"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "dbacenso_device_creds_key"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"

        private const val KEY_DEVICE_ID = "device_id"
        private const val KEY_ENCRYPTED_TOKEN = "encrypted_device_token"
        private const val KEY_BRIGADISTA_NAME = "brigadista_name"
        private const val KEY_CAMPAIGN_NAME = "campaign_name"
        private const val KEY_GROUP_NAME = "group_name"
        private const val KEY_BASE_URL = "base_url"
        private const val KEY_NIGHT_OLED_MODE = "night_oled_mode"

        const val DEFAULT_BASE_URL = BuildConfig.DEFAULT_API_URL
    }
}
