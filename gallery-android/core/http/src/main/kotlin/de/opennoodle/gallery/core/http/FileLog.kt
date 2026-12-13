package de.opennoodle.gallery.core.http

import de.opennoodle.gallery.core.api.LogLevel
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.time.Clock
import java.time.Instant
import java.util.concurrent.Executor

/**
 * The app's own log: two files of at most [maxBytes] each, readable and exportable before sign-in. Every line is redacted
 * when it is written, and again when it is exported, because a secret may only have become known in between.
 */
class FileLog(
  folder: () -> File,
  private val redactor: Redactor,
  private val clock: Clock = Clock.systemUTC(),
  private val maxBytes: Long = 1_000_000,
  /** Where lines are written; the app's main thread must not touch the disk. */
  private val executor: Executor = Executor { it.run() },
  /** Lines below it are not written. */
  @Volatile var level: LogLevel = LogLevel.Debug,
) {
  private val folder by lazy(folder)
  private val current get() = File(folder, "gallery.log")
  private val previous get() = File(folder, "gallery.1.log")

  fun write(level: LogLevel, tag: String, message: String, error: Throwable? = null) {
    if (level < this.level) return
    val time = clock.instant()
    executor.execute { append(time, level, tag, if (error == null) message else "$message\n${error.stackTraceToString().trimEnd()}") }
  }

  @Synchronized
  private fun append(time: Instant, level: LogLevel, tag: String, message: String) {
    try {
      folder.mkdirs()
      if (current.length() > maxBytes) {
        previous.delete()
        current.renameTo(previous)
      }
      current.appendText("$time ${level.name[0]} $tag: ${oneEntry(redactor.redact(message.take(LONGEST)))}\n")
    } catch (_: IOException) {
      // A full disk must not take the app down with it.
    }
  }

  /** Whatever its text is, it does not look like another entry, nor turn the direction of text. */
  private fun oneEntry(text: String): String = text.lineSequence().flatMap { it.split('\u2028', '\u2029', '\u0085', '\u000B', '\u000C') }
    .joinToString("\n") { line -> line.filter { it == '\t' || !(it.isISOControl() || it.category == CharCategory.FORMAT) } }
    .replace(Regex("\n(?=\\d)"), "\n  ")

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

  /** The newest [limit] lines, oldest first. */
  @Synchronized
  fun tail(limit: Int): List<String> {
    val lines = ArrayDeque<String>()
    for (file in listOf(previous, current)) {
      if (file.exists()) {
        file.forEachLine {
          lines += redactor.redact(it)
          if (lines.size > limit) lines.removeFirst()
        }
      }
    }
    return lines
  }

  @Synchronized
  fun clear() {
    previous.delete()
    current.delete()
  }

  private companion object {
    const val LONGEST = 30_000
  }
}
