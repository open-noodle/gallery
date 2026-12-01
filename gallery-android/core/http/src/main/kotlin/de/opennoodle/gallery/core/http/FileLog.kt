package de.opennoodle.gallery.core.http

import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.time.Clock

enum class LogLevel { Debug, Info, Warning, Error }

/**
 * The app's own log: two files of at most [maxBytes] each, readable and exportable before sign-in. Every line is redacted
 * when it is written, and again when it is exported, because a secret may only have become known in between.
 */
class FileLog(
  private val folder: File,
  private val redactor: Redactor,
  private val clock: Clock = Clock.systemUTC(),
  private val maxBytes: Long = 1_000_000,
) {
  private val current = File(folder, "gallery.log")
  private val previous = File(folder, "gallery.1.log")

  @Synchronized
  fun write(level: LogLevel, tag: String, message: String, error: Throwable? = null) {
    val text = redactor.redact(if (error == null) message else "$message\n${error.stackTraceToString().trimEnd()}")
    try {
      folder.mkdirs()
      if (current.length() > maxBytes) {
        previous.delete()
        current.renameTo(previous)
      }
      current.appendText("${clock.instant()} ${level.name[0]} $tag: $text\n")
    } catch (_: IOException) {
      // A full disk must not take the app down with it.
    }
  }

  /** [about] goes first: app version, device, exit reasons. */
  @Synchronized
  fun export(out: OutputStream, about: List<String> = emptyList()) {
    val writer = out.writer()
    about.forEach { writer.write(redactor.redact(it) + "\n") }
    for (file in listOf(previous, current)) {
      if (file.exists()) file.forEachLine { writer.write(redactor.redact(it) + "\n") }
    }
    writer.flush()
  }

  @Synchronized
  fun clear() {
    previous.delete()
    current.delete()
  }
}
