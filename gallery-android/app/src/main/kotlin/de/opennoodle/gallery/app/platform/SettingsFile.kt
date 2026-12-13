package de.opennoodle.gallery.app.platform

import de.opennoodle.gallery.core.api.AppSettings
import de.opennoodle.gallery.core.api.AppSettingsPort
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.Executor

/** [AppSettings] as one JSON file. What cannot be read is the default; a value of a later version is, too. */
class SettingsFile(private val file: File, private val disk: Executor, private val onProblem: (Exception) -> Unit) : AppSettingsPort {
  private val current = MutableStateFlow(read())
  override val state: StateFlow<AppSettings> = current.asStateFlow()

  override fun change(edit: (AppSettings) -> AppSettings) {
    current.update(edit)
    // Whatever is newest by then, so the order of two changes does not matter.
    disk.execute {
      try {
        write(current.value)
      } catch (e: IOException) {
        onProblem(e)
      }
    }
  }

  private fun read(): AppSettings = try {
    if (file.exists()) json.decodeFromString(file.readText()) else AppSettings()
  } catch (e: IOException) {
    AppSettings().also { onProblem(e) }
  } catch (e: SerializationException) {
    AppSettings().also { onProblem(e) }
  }

  /** The old file or the new one, never a part. */
  private fun write(settings: AppSettings) {
    file.parentFile?.mkdirs()
    val next = File(file.parentFile, "${file.name}.new")
    RandomAccessFile(next, "rw").use {
      it.setLength(0)
      it.write(json.encodeToString(settings).encodeToByteArray())
      it.fd.sync()
    }
    Files.move(next.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
  }

  private companion object {
    val json = Json {
      ignoreUnknownKeys = true
      coerceInputValues = true
      encodeDefaults = true
    }
  }
}
