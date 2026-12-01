package de.opennoodle.gallery.core.api

import de.opennoodle.gallery.core.model.RowKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.util.UUID

/** Selections too large for the state a screen may keep. One that cannot be read is none. */
class SelectionFiles(private val folder: File) {
  fun newName(): String = "${UUID.randomUUID()}"

  suspend fun write(name: String, rows: List<RowKey>) = withContext(Dispatchers.IO) {
    folder.mkdirs()
    val file = File(folder, name)
    val next = File(folder, "$name.new")
    DataOutputStream(next.outputStream().buffered()).use { out ->
      out.writeInt(rows.size)
      for (row in rows) {
        out.writeLong(row.high)
        out.writeLong(row.low)
      }
    }
    if (!next.renameTo(file)) throw IOException("a selection could not be kept")
  }

  suspend fun read(name: String): List<RowKey>? = withContext(Dispatchers.IO) {
    try {
      DataInputStream(File(folder, name).inputStream().buffered()).use { from ->
        List(from.readInt()) { RowKey(from.readLong(), from.readLong()) }
      }
    } catch (_: IOException) {
      null
    }
  }

  suspend fun delete(name: String) = withContext(Dispatchers.IO) {
    File(folder, name).delete()
    Unit
  }

  /** Those of screens that will not come back. */
  suspend fun keepOnly(names: Set<String>) = withContext(Dispatchers.IO) {
    folder.listFiles().orEmpty().forEach { if (it.name !in names) it.delete() }
  }
}
