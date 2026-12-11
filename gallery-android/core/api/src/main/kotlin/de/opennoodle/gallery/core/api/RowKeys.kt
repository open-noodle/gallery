package de.opennoodle.gallery.core.api

import de.opennoodle.gallery.core.model.RowKey

/** A set of rows that is asked for every tile of every frame: [contains] makes no object. Keys of the database have no high half. */
internal class RowKeys {
  private var slots = LongArray(16)
  private var used = BooleanArray(16)
  private var small = 0
  private val others = HashSet<RowKey>()

  val size: Int get() = small + others.size

  fun contains(high: Long, low: Long): Boolean = if (high == 0L) used[slot(low)] else others.isNotEmpty() && RowKey(high, low) in others

  operator fun contains(key: RowKey): Boolean = contains(key.high, key.low)

  fun add(key: RowKey): Boolean {
    if (key.high != 0L) return others.add(key)
    var slot = slot(key.low)
    if (used[slot]) return false
    if (small * 2 >= slots.size) {
      grow()
      slot = slot(key.low)
    }
    slots[slot] = key.low
    used[slot] = true
    small++
    return true
  }

  fun remove(key: RowKey): Boolean {
    if (key.high != 0L) return others.remove(key)
    var hole = slot(key.low)
    if (!used[hole]) return false
    small--
    // Whatever was pushed along by the removed one moves up, so that no search ends early.
    var next = hole
    while (true) {
      next = (next + 1) and (slots.size - 1)
      if (!used[next]) break
      val home = home(slots[next])
      val between = if (hole <= next) home in (hole + 1)..next else home > hole || home <= next
      if (!between) {
        slots[hole] = slots[next]
        hole = next
      }
    }
    used[hole] = false
    return true
  }

  fun clear() {
    slots = LongArray(16)
    used = BooleanArray(16)
    small = 0
    others.clear()
  }

  private fun home(low: Long): Int {
    val mixed = low * -7046029254386353131L
    return (mixed ushr 32).toInt() and (slots.size - 1)
  }

  private fun slot(low: Long): Int {
    var slot = home(low)
    while (used[slot] && slots[slot] != low) slot = (slot + 1) and (slots.size - 1)
    return slot
  }

  private fun grow() {
    val before = slots
    val was = used
    slots = LongArray(before.size * 2)
    used = BooleanArray(slots.size)
    for (i in before.indices) if (was[i]) slot(before[i]).let {
      slots[it] = before[i]
      used[it] = true
    }
  }
}
