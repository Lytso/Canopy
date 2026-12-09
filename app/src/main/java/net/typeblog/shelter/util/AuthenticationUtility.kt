package net.typeblog.shelter.util

import android.content.Intent
import java.nio.ByteBuffer
import java.security.SecureRandom
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Authenticates cross-profile intents via HMAC-SHA256 to prevent untrusted apps
 * from abusing IntentForwarderActivity, plus manages the local Automation API token.
 */
object AuthenticationUtility {
    private val hexArray = "0123456789ABCDEF".toCharArray()

    fun signIntent(intent: Intent) {
        val storage = LocalStorageManager.getInstance()
        var key = storage.getString(LocalStorageManager.PREF_AUTH_KEY)
        if (key == null) {
            val keyGen = KeyGenerator.getInstance("HmacSHA256")
            keyGen.init(256)
            key = bytesToHex(keyGen.generateKey().encoded)
            storage.setString(LocalStorageManager.PREF_AUTH_KEY, key)
            intent.putExtra("auth_key", key)
        } else {
            val timestamp = System.currentTimeMillis()
            intent.putExtra("timestamp", timestamp)
            intent.putExtra("signature", sign(key, timestamp))
        }
    }

    fun checkIntent(intent: Intent): Boolean {
        val storage = LocalStorageManager.getInstance()
        val key = storage.getString(LocalStorageManager.PREF_AUTH_KEY)
        if (key == null) {
            return if (intent.hasExtra("auth_key")) {
                val received = intent.getStringExtra("auth_key")
                if (!received.isNullOrBlank()) {
                    storage.setString(LocalStorageManager.PREF_AUTH_KEY, received)
                    true
                } else {
                    false
                }
            } else {
                false
            }
        }
        val now = System.currentTimeMillis()
        val intentTimestamp = intent.getLongExtra("timestamp", 0L)
        val expected = sign(key, intentTimestamp)
        val actual = intent.getStringExtra("signature")
        return kotlin.math.abs(now - intentTimestamp) < 30_000L && expected == actual
    }

    fun reset() {
        LocalStorageManager.getInstance().remove(LocalStorageManager.PREF_AUTH_KEY)
    }

    fun getOrCreateAutomationToken(): String {
        val storage = LocalStorageManager.getInstance()
        var token = storage.getString(LocalStorageManager.PREF_AUTOMATION_TOKEN)
        if (token.isNullOrBlank()) {
            token = regenerateAutomationToken()
        }
        return token
    }

    fun regenerateAutomationToken(): String {
        val bytes = ByteArray(16)
        SecureRandom().nextBytes(bytes)
        val token = "lytso_" + bytesToHex(bytes).lowercase()
        LocalStorageManager.getInstance().setString(LocalStorageManager.PREF_AUTOMATION_TOKEN, token)
        return token
    }

    fun verifyAutomationToken(candidate: String?): Boolean {
        if (candidate.isNullOrBlank()) return false
        val expected = LocalStorageManager.getInstance().getString(LocalStorageManager.PREF_AUTOMATION_TOKEN)
        return !expected.isNullOrBlank() && expected == candidate
    }

    private fun sign(hexKey: String, timestamp: Long): String {
        val keyBytes = hexStringToByteArray(hexKey) ?: return ""
        val keySpec = SecretKeySpec(keyBytes, "HmacSHA256")
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(keySpec)
        return bytesToHex(mac.doFinal(longToBytes(timestamp)))
    }

    private fun bytesToHex(bytes: ByteArray): String {
        val hexChars = CharArray(bytes.size * 2)
        for (j in bytes.indices) {
            val v = bytes[j].toInt() and 0xFF
            hexChars[j * 2] = hexArray[v ushr 4]
            hexChars[j * 2 + 1] = hexArray[v and 0x0F]
        }
        return String(hexChars)
    }

    private fun hexStringToByteArray(s: String): ByteArray? {
        val len = s.length
        if (len <= 1 || len % 2 != 0) return null
        val data = ByteArray(len / 2)
        var i = 0
        while (i < len) {
            data[i / 2] = ((Character.digit(s[i], 16) shl 4) + Character.digit(s[i + 1], 16)).toByte()
            i += 2
        }
        return data
    }

    private fun longToBytes(x: Long): ByteArray =
        ByteBuffer.allocate(java.lang.Long.BYTES).putLong(x).array()
}
