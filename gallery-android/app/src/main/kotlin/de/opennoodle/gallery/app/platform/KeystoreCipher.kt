package de.opennoodle.gallery.app.platform

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import de.opennoodle.gallery.core.http.SecretCipher
import java.security.KeyStore
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * AES-GCM with a key that never leaves the Keystore and does not need the user to be present: backup runs while the screen
 * is locked.
 */
class KeystoreCipher(private val alias: String) : SecretCipher {
  override fun seal(plain: ByteArray): ByteArray = retrying {
    val cipher = Cipher.getInstance(TRANSFORMATION)
    cipher.init(Cipher.ENCRYPT_MODE, key() ?: create())
    cipher.iv + cipher.doFinal(plain)
  }

  override fun open(sealed: ByteArray): ByteArray = retrying {
    val cipher = Cipher.getInstance(TRANSFORMATION)
    cipher.init(Cipher.DECRYPT_MODE, key() ?: error("no key"), GCMParameterSpec(TAG_BITS, sealed, 0, IV_BYTES))
    cipher.doFinal(sealed, IV_BYTES, sealed.size - IV_BYTES)
  }

  private fun key(): SecretKey? = KeyStore.getInstance(STORE).apply { load(null) }.getKey(alias, null) as SecretKey?

  private fun create(): SecretKey = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, STORE).apply {
    init(
      KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
        .setKeySize(256)
        .build(),
    )
  }.generateKey()

  /** The Keystore is a service of its own and is sometimes busy or restarting. A wrong tag is final. */
  private fun <T> retrying(block: () -> T): T {
    repeat(ATTEMPTS - 1) { attempt ->
      try {
        return block()
      } catch (e: AEADBadTagException) {
        throw e
      } catch (_: Exception) {
        Thread.sleep(PAUSE_MILLIS shl attempt)
      }
    }
    return block()
  }

  private companion object {
    const val STORE = "AndroidKeyStore"
    const val TRANSFORMATION = "AES/GCM/NoPadding"
    const val IV_BYTES = 12
    const val TAG_BITS = 128
    const val ATTEMPTS = 3
    const val PAUSE_MILLIS = 50L
  }
}
