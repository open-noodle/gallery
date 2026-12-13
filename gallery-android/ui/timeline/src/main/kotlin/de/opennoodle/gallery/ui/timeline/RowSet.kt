package de.opennoodle.gallery.ui.timeline

/** A set of row keys, as two longs each, that makes no object to be asked. One thread. */
class RowSet {
  private var high = LongArray(64)
  private var low = LongArray(64)
  private var used = BooleanArray(64)

  var size = 0
    private set

  fun contains(high: Long, low: Long): Boolean {
    if (size == 0) return false
    var i = slot(high, low)
    while (used[i]) {
      if (this.low[i] == low && this.high[i] == high) return true
      i = (i + 1) and (used.size - 1)
    }
    return false
  }

  fun add(high: Long, low: Long): Boolean {
    if (size * 2 >= used.size) grow()
    var i = slot(high, low)
    while (used[i]) {
      if (this.low[i] == low && this.high[i] == high) return false
      i = (i + 1) and (used.size - 1)
    }
    used[i] = true
    this.high[i] = high
    this.low[i] = low
    size++
    return true
  }

  fun remove(high: Long, low: Long): Boolean {
    var i = slot(high, low)
    while (used[i]) {
      if (this.low[i] == low && this.high[i] == high) {
        used[i] = false
        size--
        // What follows may have been pushed on by it.
        var next = (i + 1) and (used.size - 1)
        while (used[next]) {
          used[next] = false
          size--
          add(this.high[next], this.low[next])
          next = (next + 1) and (used.size - 1)
        }
        return true
      }
      i = (i + 1) and (used.size - 1)
    }
    return false
  }

  fun clear() {
    used.fill(false)
    size = 0
  }

  inline fun forEach(block: (high: Long, low: Long) -> Unit) {
    for (i in 0 until capacity) if (isUsed(i)) block(highAt(i), lowAt(i))
  }

  @PublishedApi internal val capacity: Int get() = used.size
  @PublishedApi internal fun isUsed(i: Int) = used[i]
  @PublishedApi internal fun highAt(i: Int) = high[i]
  @PublishedApi internal fun lowAt(i: Int) = low[i]

  private fun slot(high: Long, low: Long): Int = (((low xor (high * -0x3d4d51c2d82b14b1L)) * -0x61c8864680b583ebL) ushr 32).toInt() and (used.size - 1)

  private fun grow() {
    val oldHigh = high
    val oldLow = low
    val oldUsed = used
    high = LongArray(oldHigh.size * 2)
    low = LongArray(high.size)
    used = BooleanArray(high.size)
    size = 0
    for (i in oldUsed.indices) if (oldUsed[i]) add(oldHigh[i], oldLow[i])
  }
}

/** A float per row: where a fade is, when one began. The same bargain as [RowSet]. */
class RowTimes {
  private var high = LongArray(32)
  private var low = LongArray(32)
  private var at = LongArray(32)
  var size = 0
    private set

  /** -1 when there is none. */
  fun get(high: Long, low: Long): Long {
    for (i in 0 until size) if (this.low[i] == low && this.high[i] == high) return at[i]
    return -1
  }

  fun put(high: Long, low: Long, time: Long) {
    for (i in 0 until size) if (this.low[i] == low && this.high[i] == high) {
      at[i] = time
      return
    }
    if (size == at.size) {
      // More than anyone watches: the first ones are done by now.
      remove(0)
    }
    this.high[size] = high
    this.low[size] = low
    at[size++] = time
  }

  fun dropBefore(time: Long) {
    for (i in size - 1 downTo 0) if (at[i] < time) remove(i)
  }

  private fun remove(i: Int) {
    size--
    high[i] = high[size]
    low[i] = low[size]
    at[i] = at[size]
  }

  fun clear() {
    size = 0
  }
}
