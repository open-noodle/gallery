package de.opennoodle.gallery.app.platform

import de.opennoodle.gallery.core.rest.account.PictureStore
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/** One profile picture in [folder], named after its version. */
class PictureFile(private val folder: File) : PictureStore {
  override fun read(version: String): ByteArray? = file(version).read()

  override fun newest(): ByteArray? = folder.listFiles()?.filter { it.extension == "picture" }?.maxByOrNull(File::lastModified)?.read()

  override fun write(version: String, bytes: ByteArray) {
    try {
      folder.mkdirs()
      val file = file(version)
      val next = File(folder, "new")
      next.writeBytes(bytes)
      Files.move(next.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
      folder.listFiles()?.forEach { if (it != file) it.delete() }
    } catch (_: IOException) {
      // Fetched again at the next start.
    }
  }

  override fun clear() {
    folder.deleteRecursively()
  }

  private fun file(version: String): File =
    File(folder, MessageDigest.getInstance("SHA-256").digest(version.encodeToByteArray()).take(12).joinToString("") { "%02x".format(it) } + ".picture")

  private fun File.read(): ByteArray? = try {
    if (exists()) readBytes() else null
  } catch (_: IOException) {
    null
  }
}
