package kontor.android

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import kontor.core.DEFAULT_BANK_DOMAIN
import kontor.core.ImapConfig
import kontor.core.normalizeBankDomain
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** The Mailbox credentials and bank DKIM domain stored on this device. [toString] hides the password. */
data class StoredMailboxConfig(
    val user: String,
    val password: String,
    val host: String = "imap.gmail.com",
    val port: Int = 993,
    val ssl: Boolean = true,
    val bankDomain: String = DEFAULT_BANK_DOMAIN,
) {
    override fun toString() = "StoredMailboxConfig(host=$host, port=$port, user=$user, ssl=$ssl, bankDomain=$bankDomain, password=***)"

    fun toImapConfig(): ImapConfig = ImapConfig.normalized(
        user = user,
        password = password,
        host = host,
        port = port,
        ssl = ssl,
    )
}

/**
 * Persists the owner's IMAP credentials locally, encrypting the app password with an AES-256-GCM key held in
 * Android Keystore.
 */
class MailboxConfigStore(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(): StoredMailboxConfig? {
        val user = prefs.getString(KEY_USER, null)?.takeIf { it.isNotBlank() } ?: return null
        val encrypted = prefs.getString(KEY_PASSWORD, null) ?: return null
        val password = decrypt(encrypted) ?: return null
        return StoredMailboxConfig(
            user = user,
            password = password,
            host = prefs.getString(KEY_HOST, null)?.takeIf { it.isNotBlank() } ?: "imap.gmail.com",
            port = prefs.getInt(KEY_PORT, 993),
            ssl = prefs.getBoolean(KEY_SSL, true),
            bankDomain = normalizeBankDomain(prefs.getString(KEY_BANK_DOMAIN, null)),
        )
    }

    fun save(config: StoredMailboxConfig) {
        val normalized = config.toImapConfig()
        val domain = normalizeBankDomain(config.bankDomain)
        val encrypted = encrypt(normalized.password)
        prefs.edit()
            .putString(KEY_USER, normalized.user)
            .putString(KEY_PASSWORD, encrypted)
            .putString(KEY_HOST, normalized.host)
            .putInt(KEY_PORT, normalized.port)
            .putBoolean(KEY_SSL, normalized.ssl)
            .putString(KEY_BANK_DOMAIN, domain)
            .apply()
    }

    fun clear() {
        prefs.edit().clear().apply()
    }

    private fun secretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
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

    private fun encrypt(plaintext: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        val combined = ByteArray(1 + iv.size + ciphertext.size)
        combined[0] = iv.size.toByte()
        iv.copyInto(combined, destinationOffset = 1)
        ciphertext.copyInto(combined, destinationOffset = 1 + iv.size)
        return Base64.encodeToString(combined, Base64.NO_WRAP)
    }

    private fun decrypt(encoded: String): String? = runCatching {
        val combined = Base64.decode(encoded, Base64.NO_WRAP)
        val ivLen = combined[0].toInt() and 0xFF
        val iv = combined.copyOfRange(1, 1 + ivLen)
        val ciphertext = combined.copyOfRange(1 + ivLen, combined.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
        cipher.doFinal(ciphertext).toString(Charsets.UTF_8)
    }.getOrNull()

    private companion object {
        const val PREFS_NAME = "kontor_mailbox"
        const val KEY_USER = "user"
        const val KEY_PASSWORD = "password_enc"
        const val KEY_HOST = "host"
        const val KEY_PORT = "port"
        const val KEY_SSL = "ssl"
        const val KEY_BANK_DOMAIN = "bank_domain"
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val KEY_ALIAS = "kontor_mailbox_aes_key"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val GCM_TAG_BITS = 128
    }
}
