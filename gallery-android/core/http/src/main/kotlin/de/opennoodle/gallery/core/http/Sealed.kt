package de.opennoodle.gallery.core.http

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Encrypts what is kept on the device. On Android with a Keystore key that does not need the user to be present. */
interface SecretCipher {
  fun seal(plain: ByteArray): ByteArray

  /** Fails with any exception when the key is gone or the bytes are not what [seal] returned. */
  fun open(sealed: ByteArray): ByteArray
}

internal val storageJson = Json {
  ignoreUnknownKeys = true
  encodeDefaults = true
}

/** Replaces the file as a whole: after a crash it holds the old content or the new one, never a part. */
internal fun File.replaceWith(bytes: ByteArray) {
  parentFile?.mkdirs()
  val next = File(parentFile, "$name.new")
  RandomAccessFile(next, "rw").use { file ->
    file.setLength(0)
    file.write(bytes)
    file.fd.sync()
  }
  Files.move(next.toPath(), toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
}

/** One encrypted value. What cannot be read counts as not there. */
class SealedFile<T>(
  private val file: File,
  private val cipher: SecretCipher,
  private val serializer: KSerializer<T>,
  private val onProblem: (Throwable) -> Unit,
) {
  fun read(): T? = try {
    if (file.exists()) storageJson.decodeFromString(serializer, cipher.open(file.readBytes()).decodeToString()) else null
  } catch (e: Exception) {
    // The text of a decoding error quotes what it read, so only its kind is passed on.
    onProblem(if (e is SerializationException) IllegalStateException("unreadable ${file.name}") else e)
    null
  }

  fun delete() {
    file.delete()
  }

  @Throws(IOException::class)
  fun write(value: T) = file.replaceWith(cipher.seal(storageJson.encodeToString(serializer, value).encodeToByteArray()))
}
