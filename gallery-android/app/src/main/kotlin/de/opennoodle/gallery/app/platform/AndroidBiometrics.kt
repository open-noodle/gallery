package de.opennoodle.gallery.app.platform

import android.content.Context
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_STRONG
import android.hardware.biometrics.BiometricPrompt
import android.os.CancellationSignal
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import de.opennoodle.gallery.feature.locked.Biometrics
import de.opennoodle.gallery.feature.locked.BiometricsState
import de.opennoodle.gallery.feature.locked.ReadPin
import de.opennoodle.gallery.feature.locked.SavedPin
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.Strings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.UnrecoverableKeyException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlin.coroutines.resume

/**
 * The PIN in a file, under a key of the Keystore's that a finger or face of the strongest class has to release each time, and that is
 * gone for good when another is enrolled. The phone's own code does not release it: whoever knows that could enroll a finger. One per process.
 */
class AndroidBiometrics(
  private val context: Context,
  private val folder: File,
  /** Whose PIN it is. Null while nobody is signed in. */
  private val account: () -> String?,
  private val strings: () -> Strings,
  private val problem: (Throwable) -> Unit,
) : Biometrics {
  private val current = MutableStateFlow(BiometricsState.None)
  override val state: StateFlow<BiometricsState> = current.asStateFlow()

  private val file: File? get() = account()?.let { File(folder, "$it.pin") }

  override fun refresh() {
    val manager = context.getSystemService(BiometricManager::class.java)
    current.value = when {
      manager?.canAuthenticate(BIOMETRIC_STRONG) != BiometricManager.BIOMETRIC_SUCCESS -> BiometricsState.None
      file?.exists() == true -> BiometricsState.On
      else -> BiometricsState.Off
    }
  }

  override suspend fun save(pin: String): SavedPin {
    val file = file ?: return SavedPin.Failed
    val cipher = try {
      withContext(Dispatchers.IO) {
        wipe()
        Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, create()) }
      }
    } catch (e: GeneralSecurityException) {
      // Nothing is enrolled, or no longer.
      problem(e)
      refresh()
      return SavedPin.Unavailable
    }
    return when (val answer = ask(cipher)) {
      is Answer.Released -> try {
        withContext(Dispatchers.IO) {
          folder.mkdirs()
          val next = File(folder, "new")
          next.writeBytes(answer.cipher.iv + answer.cipher.doFinal(pin.toByteArray()))
          if (!next.renameTo(file)) throw IOException("a file could not be kept")
        }
        refresh()
        SavedPin.Done
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        problem(e)
        SavedPin.Failed
      }
      Answer.Cancelled -> SavedPin.Cancelled
      Answer.LockedOut -> SavedPin.LockedOut
      Answer.Unavailable -> SavedPin.Unavailable
      Answer.Failed -> SavedPin.Failed
    }
  }

  override suspend fun read(): ReadPin {
    val file = file ?: return ReadPin.Failed
    val (cipher, sealed) = try {
      withContext(Dispatchers.IO) {
        val sealed = file.readBytes()
        val key = key() ?: throw UnrecoverableKeyException("no key")
        Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, sealed, 0, IV_BYTES)) } to sealed
      }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      val isGone = e is KeyPermanentlyInvalidatedException || e is UnrecoverableKeyException
      if (!isGone) problem(e)
      forget()
      return if (isGone) ReadPin.Changed else ReadPin.Failed
    }
    return when (val answer = ask(cipher)) {
      is Answer.Released -> try {
        ReadPin.Pin(withContext(Dispatchers.IO) { answer.cipher.doFinal(sealed, IV_BYTES, sealed.size - IV_BYTES) }.decodeToString())
      } catch (e: GeneralSecurityException) {
        problem(e)
        forget()
        ReadPin.Failed
      }
      Answer.Cancelled -> ReadPin.Cancelled
      Answer.LockedOut -> ReadPin.LockedOut
      Answer.Unavailable, Answer.Failed -> ReadPin.Failed
    }
  }

  override suspend fun forget() {
    withContext(Dispatchers.IO) { wipe() }
    refresh()
  }

  /** Also when the session ends. Blocking. */
  fun wipe() {
    folder.listFiles()?.forEach { it.delete() }
    try {
      KeyStore.getInstance(STORE).apply { load(null) }.deleteEntry(ALIAS)
    } catch (e: Exception) {
      // Without the file it opens nothing.
      problem(e)
    }
  }

  private fun key(): SecretKey? = KeyStore.getInstance(STORE).apply { load(null) }.getKey(ALIAS, null) as SecretKey?

  private fun create(): SecretKey = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, STORE).apply { init(spec()) }.generateKey()

  private sealed interface Answer {
    class Released(val cipher: Cipher) : Answer
    data object Cancelled : Answer
    data object LockedOut : Answer
    data object Unavailable : Answer
    data object Failed : Answer
  }

  private suspend fun ask(cipher: Cipher): Answer = withContext(Dispatchers.Main) {
    suspendCancellableCoroutine { waiting ->
      val cancel = CancellationSignal()
      waiting.invokeOnCancellation { cancel.cancel() }
      fun answer(answer: Answer) {
        if (waiting.isActive) waiting.resume(answer)
      }
      val words = strings()
      BiometricPrompt.Builder(context)
        .setTitle(words.get(S.locked_folder))
        .setDescription(words.get(S.please_auth_to_access))
        .setAllowedAuthenticators(BIOMETRIC_STRONG)
        .setConfirmationRequired(false)
        .setNegativeButton(words.get(S.enter_your_pin_code), context.mainExecutor) { _, _ -> answer(Answer.Cancelled) }
        .build()
        .authenticate(
          BiometricPrompt.CryptoObject(cipher), cancel, context.mainExecutor,
          object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
              val released = result.cryptoObject?.cipher
              answer(if (released == null) Answer.Failed else Answer.Released(released))
            }

            override fun onAuthenticationError(code: Int, text: CharSequence?) = answer(
              when (code) {
                BiometricPrompt.BIOMETRIC_ERROR_LOCKOUT, BiometricPrompt.BIOMETRIC_ERROR_LOCKOUT_PERMANENT -> Answer.LockedOut
                BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED, BiometricPrompt.BIOMETRIC_ERROR_CANCELED, BiometricPrompt.BIOMETRIC_ERROR_TIMEOUT -> Answer.Cancelled
                BiometricPrompt.BIOMETRIC_ERROR_NO_BIOMETRICS, BiometricPrompt.BIOMETRIC_ERROR_HW_NOT_PRESENT, BiometricPrompt.BIOMETRIC_ERROR_HW_UNAVAILABLE -> Answer.Unavailable
                else -> Answer.Failed
              },
            )
          },
        )
    }
  }

  companion object {
    private const val STORE = "AndroidKeyStore"
    private const val ALIAS = "gallery.locked.pin"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val IV_BYTES = 12
    private const val TAG_BITS = 128

    internal fun spec(): KeyGenParameterSpec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
      .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
      .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
      .setKeySize(256)
      .setUserAuthenticationRequired(true)
      // For one use, and by nothing but a finger or a face.
      .setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
      .setInvalidatedByBiometricEnrollment(true)
      .setUnlockedDeviceRequired(true)
      .build()
  }
}
