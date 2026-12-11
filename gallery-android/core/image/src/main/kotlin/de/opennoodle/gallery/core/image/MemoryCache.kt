package de.opennoodle.gallery.core.image

/**
 * Values in memory, at most [budget] bytes of them, those not used for longest let go first through [dispose]. Any thread;
 * [dispose] runs on the one that made the room, outside the lock.
 *
 * A value taken with [use] is not disposed of while it is used: it goes when the use ends.
 */
internal class MemoryCache<K : Any, V : Any>(budget: Long, private val bytes: (V) -> Long, private val dispose: (V) -> Unit) {
  private class Entry<V>(val value: V, val bytes: Long) {
    var uses = 0
    var dropped = false
  }

  private val entries = LinkedHashMap<K, Entry<V>>(256, .75f, true)

  var budget: Long = budget
    set(value) {
      field = value
      trim(value)
    }

  var used = 0L
    private set

  val size: Int get() = synchronized(entries) { entries.size }

  operator fun contains(key: K): Boolean = synchronized(entries) { entries.containsKey(key) }

  /** For a value nobody disposes of while it is drawn, such as one drawn under the same lock or a plain copy. */
  operator fun get(key: K): V? = synchronized(entries) { entries[key]?.value }

  fun <T> use(key: K, block: (V) -> T): T? {
    val entry = synchronized(entries) { entries[key]?.also { it.uses++ } } ?: return null
    try {
      return block(entry.value)
    } finally {
      val done = synchronized(entries) { --entry.uses == 0 && entry.dropped }
      if (done) dispose(entry.value)
    }
  }

  /** False, and the value is not taken, when there is one already or it is larger than everything may be. */
  fun put(key: K, value: V): Boolean {
    val size = bytes(value)
    if (size > budget) return false
    synchronized(entries) {
      if (entries.containsKey(key)) return false
      entries[key] = Entry(value, size)
      used += size
    }
    trim(budget)
    return true
  }

  fun remove(key: K) {
    val gone = synchronized(entries) { entries.remove(key)?.also { drop(it) } }
    if (gone != null && gone.uses == 0) dispose(gone.value)
  }

  fun clear() = trim(0)

  /** Down to [to] bytes, for now. */
  fun trim(to: Long) {
    val gone = ArrayList<Entry<V>>()
    synchronized(entries) {
      val oldest = entries.values.iterator()
      while (used > to && oldest.hasNext()) {
        val entry = oldest.next()
        oldest.remove()
        drop(entry)
        if (entry.uses == 0) gone += entry
      }
    }
    gone.forEach { dispose(it.value) }
  }

  private fun drop(entry: Entry<V>) {
    entry.dropped = true
    used -= entry.bytes
  }
}

/** A map from longs that makes no object per key, because a frame asks it for every tile. One thread. */
internal class LongMap<V : Any> {
  private var keys = LongArray(64)
  private var values = arrayOfNulls<Any>(64)

  var size = 0
    private set

  operator fun get(key: Long): V? {
    var slot = slot(key)
    while (true) {
      val value = values[slot] ?: return null
      @Suppress("UNCHECKED_CAST")
      if (keys[slot] == key) return value as V
      slot = (slot + 1) and (keys.size - 1)
    }
  }

  operator fun set(key: Long, value: V) {
    if (size * 2 >= keys.size) grow()
    var slot = slot(key)
    while (values[slot] != null && keys[slot] != key) slot = (slot + 1) and (keys.size - 1)
    if (values[slot] == null) size++
    keys[slot] = key
    values[slot] = value
  }

  fun clear() {
    values.fill(null)
    size = 0
  }

  inline fun forEach(block: (Long, V) -> Unit) {
    @Suppress("UNCHECKED_CAST")
    for (i in values.indices) values[i]?.let { block(keys[i], it as V) }
  }

  fun remove(key: Long): V? {
    val found = get(key) ?: return null
    // Rebuilding what follows keeps every probe unbroken.
    var slot = slot(key)
    while (keys[slot] != key || values[slot] == null) slot = (slot + 1) and (keys.size - 1)
    values[slot] = null
    size--
    var next = (slot + 1) and (keys.size - 1)
    while (true) {
      @Suppress("UNCHECKED_CAST")
      val value = values[next] as V? ?: return found
      values[next] = null
      size--
      set(keys[next], value)
      next = (next + 1) and (keys.size - 1)
    }
  }

  private fun slot(key: Long): Int {
    val mixed = key * -0x61c8864680b583ebL
    return (mixed ushr 32).toInt() and (keys.size - 1)
  }

  private fun grow() {
    val oldKeys = keys
    val oldValues = values
    keys = LongArray(oldKeys.size * 2)
    values = arrayOfNulls(keys.size)
    size = 0
    @Suppress("UNCHECKED_CAST")
    for (i in oldKeys.indices) oldValues[i]?.let { set(oldKeys[i], it as V) }
  }
}
