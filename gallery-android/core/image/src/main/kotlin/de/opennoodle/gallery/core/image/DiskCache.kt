package de.opennoodle.gallery.core.image

import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * Files in [folder], at most [limit] bytes of them, those not used for longest removed first. One process. Blocking.
 *
 * The folder is the index: a name is the hash of its key, and its time is when it was last used. So the system may clear it any
 * time, which is a miss and nothing else, and nothing has to be kept in step. A file is written beside and renamed, and one cut
 * short by a crash never gets a name. Evicting makes room for what has arrived: offline nothing arrives, so nothing goes.
 */
class DiskCache(
  private val folder: File,
  limit: Long,
  private val list: (File) -> Array<File>? = { it.listFiles() },
  private val now: () -> Long = System::currentTimeMillis,
) {
  private class Entry(val size: Long, var used: Long)

  /** Least recently used first; null until the folder is read, which is needed to make room and not to read a file. */
  @Volatile private var entries: LinkedHashMap<String, Entry>? = null
  private var total = 0L

  /** Read before the folder was. */
  private val early = ConcurrentHashMap<String, Long>()

  /** May be changed at any time; a smaller one holds from the next write on. */
  @Volatile var limit: Long = limit

  val size: Long get() = synchronized(this) { load(); total }

  /** Reads the folder, so that nobody has to wait for that later. */
  fun prepare() = synchronized(this) { load(); Unit }

  fun get(key: String): ByteArray? {
    val name = name(key)
    if (entries == null) return unlisted(name)
    synchronized(this) { if (load()[name] == null) return null }
    val bytes = try {
      file(name).readBytes()
    } catch (_: IOException) {
      null
    }
    synchronized(this) {
      val entries = load()
      val entry = entries.remove(name) ?: return null
      if (bytes == null || bytes.size.toLong() != entry.size) {
        total -= entry.size
        file(name).delete()
        return null
      }
      entries[name] = entry
      // Once an hour is enough to tell what was used lately, and a write per photo drawn is not.
      if (now() - entry.used > TOUCH) {
        entry.used = now()
        file(name).setLastModified(entry.used)
      }
    }
    return bytes
  }

  operator fun contains(key: String): Boolean {
    val name = name(key)
    if (entries == null) return file(name).exists()
    return synchronized(this) { name in load() }
  }

  /** The first photos of a start do not wait for a list of a hundred thousand files. A file is whole: it is renamed when it is. */
  private fun unlisted(name: String): ByteArray? = try {
    file(name).readBytes().takeIf { it.isNotEmpty() }?.also { early[name] = now() }
  } catch (_: IOException) {
    null
  }

  /** A cache that cannot be written to is an empty one. */
  fun put(key: String, bytes: ByteArray) {
    if (bytes.size > limit) return
    val name = name(key)
    val file = file(name)
    synchronized(this) {
      val entries = load()
      val part = File(folder, "$name$PART")
      try {
        file.parentFile!!.mkdirs()
        part.writeBytes(bytes)
        if (!part.renameTo(file)) throw IOException("rename")
      } catch (_: IOException) {
        part.delete()
        return
      }
      entries.remove(name)?.let { total -= it.size }
      entries[name] = Entry(bytes.size.toLong(), now())
      total += bytes.size
      file.setLastModified(now())
      trim(entries)
    }
  }

  fun remove(key: String) = synchronized(this) {
    val name = name(key)
    load().remove(name)?.let {
      total -= it.size
      file(name).delete()
    }
    Unit
  }

  fun clear() = synchronized(this) {
    folder.deleteRecursively()
    entries = LinkedHashMap()
    total = 0
  }

  private fun trim(entries: LinkedHashMap<String, Entry>) {
    val oldest = entries.entries.iterator()
    while (total > limit && oldest.hasNext()) {
      val (name, entry) = oldest.next()
      oldest.remove()
      total -= entry.size
      file(name).delete()
    }
  }

  private fun load(): LinkedHashMap<String, Entry> {
    entries?.let { return it }
    val files = list(folder).orEmpty().flatMap { if (it.isDirectory) list(it).orEmpty().asList() else listOf(it) }
    val read = LinkedHashMap<String, Entry>(files.size * 2, .75f, true)
    // Access order is what remove and insert make of it; here it starts as the files' own.
    for (file in files.sortedBy { it.lastModified() }) {
      if (file.name.endsWith(PART)) file.delete() else read[file.name] = Entry(file.length(), file.lastModified()).also { total += it.size }
    }
    // Nobody saw these being used.
    for ((name, used) in early) read.remove(name)?.let { entry ->
      entry.used = used
      read[name] = entry
    }
    early.clear()
    entries = read
    trim(read)
    return read
  }

  // 256 folders: a file system lists a hundred thousand files in one folder slowly.
  private fun file(name: String) = File(File(folder, name.take(2)), name)

  private fun name(key: String): String {
    val hash = MessageDigest.getInstance("SHA-256").digest(key.toByteArray())
    val out = CharArray(32)
    for (i in 0 until 16) {
      out[i * 2] = HEX[(hash[i].toInt() shr 4) and 15]
      out[i * 2 + 1] = HEX[hash[i].toInt() and 15]
    }
    return String(out)
  }

  private companion object {
    const val PART = ".part"
    const val TOUCH = 3_600_000L
    const val HEX = "0123456789abcdef"
  }
}
