package de.opennoodle.gallery.core.image

import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.ClosedChannelException
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import java.util.zip.CRC32

/** Which picture a small copy is of: the photo, wherever it lies, and the version of its content. */
data class SquareId(val high: Long, val low: Long) {
  companion object {
    /** Null for what is kept nowhere. */
    fun of(photo: ImageSubject.Photo): SquareId? {
      if (photo.isLocked) return null
      val remote = photo.ref.remote
      val device = photo.ref.device
      val high = remote?.high ?: (device!!.volume.hashCode().toLong() shl 32 or (device.storeVersion.hashCode().toLong() and 0xffffffffL))
      val low = remote?.low ?: device!!.id
      return SquareId(high, low * 31 + photo.version * VERSION + if (remote == null) 1 else 0)
    }

    private const val VERSION = -0x61c8864680b583ebL
  }
}

/**
 * Small copies of pictures as they are in memory, so that a screen of a thousand photos is there without decoding one. A fixed
 * number of [slots] of [bytes] each in one file; a second one says whose each is. One process, any thread, blocking.
 *
 * The files are a cache the system may remove at any time. Each slot has a checksum over its owner and its bytes, so one cut short
 * by a crash, or overwritten while it was read, is a miss. What was not used since it was last passed by goes first.
 */
class SquareStore(private val folder: File, private val bytes: Int, private val slots: Int) {
  private val known = HashMap<SquareId, Int>()
  private val owners = arrayOfNulls<SquareId>(slots)
  private val wasUsed = BooleanArray(slots)
  private var next = 0
  private var isOpen = false
  private var data: FileChannel? = null
  private var index: FileChannel? = null
  private val lock = Any()
  private val buffers = object : ThreadLocal<ByteBuffer>() {
    override fun initialValue(): ByteBuffer = ByteBuffer.allocateDirect(bytes)
  }

  /** Reads what there is. Otherwise the first question does. */
  fun open() = synchronized(lock) { opened() }

  operator fun contains(id: SquareId): Boolean = synchronized(lock) {
    opened()
    id in known
  }

  /** False when it is not here. */
  fun get(id: SquareId, into: ByteArray): Boolean {
    require(into.size == bytes)
    val slot: Int
    val channel: FileChannel
    synchronized(lock) {
      opened()
      slot = known[id] ?: return false
      channel = data ?: return false
      wasUsed[slot] = true
    }
    val buffer = buffers.get()!!
    buffer.clear()
    val sum = try {
      if (!readFully(channel, buffer, slot.toLong() * bytes)) return lose(id, slot)
      buffer.flip()
      buffer.get(into)
      readSum(slot) ?: return lose(id, slot)
    } catch (_: IOException) {
      return lose(id, slot)
    }
    return if (sum == checksum(id, into)) true else lose(id, slot)
  }

  fun put(id: SquareId, square: ByteArray) {
    require(square.size == bytes)
    synchronized(lock) {
      opened()
      if (id in known) return
      val channel = data ?: return
      val slot = free()
      owners[slot]?.let { known.remove(it) }
      owners[slot] = null
      try {
        // Nobody finds it before it is whole.
        val entry = ByteBuffer.allocate(ENTRY)
        index!!.write(entry, slot.toLong() * ENTRY)
        channel.write(ByteBuffer.wrap(square), slot.toLong() * bytes)
        entry.clear()
        entry.putLong(id.high).putLong(id.low).putInt(checksum(id, square)).putInt(MAGIC).flip()
        index!!.write(entry, slot.toLong() * ENTRY)
      } catch (_: IOException) {
        // The disk is full, or the files are gone: without them it is an empty cache.
        close()
        return
      }
      owners[slot] = id
      known[id] = slot
    }
  }

  /** Gone from the disk, not only from the list: the slot's owner is wiped. */
  fun remove(id: SquareId) = synchronized(lock) {
    opened()
    val slot = known.remove(id) ?: return@synchronized
    owners[slot] = null
    try {
      index?.write(ByteBuffer.allocate(ENTRY), slot.toLong() * ENTRY)
      data?.write(ByteBuffer.allocate(bytes), slot.toLong() * bytes)
    } catch (_: IOException) {
      close()
    }
    Unit
  }

  fun clear() = synchronized(lock) {
    close()
    File(folder, DATA).delete()
    File(folder, INDEX).delete()
    isOpen = false
  }

  /** On the disk. */
  val size: Long get() = File(folder, DATA).length() + File(folder, INDEX).length()

  private fun lose(id: SquareId, slot: Int): Boolean {
    synchronized(lock) { if (known[id] == slot && owners[slot] == id) known.remove(id)?.let { owners[slot] = null } }
    return false
  }

  /** A slot nobody has, or the next one that was not used since it was passed. */
  private fun free(): Int {
    repeat(slots * 2) {
      val slot = next
      next = (next + 1) % slots
      if (owners[slot] == null) return slot
      if (!wasUsed[slot]) return slot
      wasUsed[slot] = false
    }
    return next
  }

  private fun opened() {
    if (isOpen) return
    isOpen = true
    try {
      folder.mkdirs()
      data = FileChannel.open(File(folder, DATA).toPath(), OPEN)
      index = FileChannel.open(File(folder, INDEX).toPath(), OPEN)
      val entries = ByteBuffer.allocate(slots * ENTRY)
      var at = 0L
      while (entries.hasRemaining()) {
        val n = index!!.read(entries, at)
        if (n < 0) break
        at += n
      }
      entries.flip()
      var last = -1
      var slot = 0
      while (entries.remaining() >= ENTRY) {
        val id = SquareId(entries.getLong(), entries.getLong())
        entries.getInt()
        if (entries.getInt() == MAGIC && known.put(id, slot) == null) {
          owners[slot] = id
          last = slot
        }
        slot++
      }
      next = (last + 1) % slots
    } catch (_: IOException) {
      close()
      isOpen = true
    }
  }

  private fun close() {
    known.clear()
    owners.fill(null)
    wasUsed.fill(false)
    next = 0
    for (channel in listOf(data, index)) try {
      channel?.close()
    } catch (_: IOException) {
      // It is gone either way.
    }
    data = null
    index = null
  }

  private fun readFully(channel: FileChannel, into: ByteBuffer, from: Long): Boolean {
    var at = from
    while (into.hasRemaining()) {
      val n = channel.read(into, at)
      if (n < 0) return false
      at += n
    }
    return true
  }

  private fun readSum(slot: Int): Int? {
    val channel = synchronized(lock) { index } ?: throw ClosedChannelException()
    val entry = ByteBuffer.allocate(ENTRY)
    if (!readFully(channel, entry, slot.toLong() * ENTRY)) return null
    entry.flip()
    return if (entry.getInt(ENTRY - 4) == MAGIC) entry.getInt(16) else null
  }

  private fun checksum(id: SquareId, square: ByteArray): Int {
    val crc = CRC32()
    crc.update(ByteBuffer.allocate(16).putLong(id.high).putLong(id.low).array())
    crc.update(square)
    return crc.value.toInt()
  }

  private companion object {
    const val DATA = "squares"
    const val INDEX = "squares.index"
    const val ENTRY = 24

    /** Its end is the version. Squares of version 1 may hold the detail of a much smaller picture. */
    const val MAGIC = 0x51750002
    val OPEN = setOf(StandardOpenOption.READ, StandardOpenOption.WRITE, StandardOpenOption.CREATE)
  }
}
