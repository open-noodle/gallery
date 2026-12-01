package de.opennoodle.gallery.core.db

import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.api.TileFlags

/** Reads the index of one timeline. */
interface IndexQuery {
  /** What the snapshot depends on, for [CoreDatabase.observe]. */
  val statements: List<String>

  /** Whether a row keeps its place, and stays at all, when only its flags or its color change. */
  val isPatchable: Boolean

  /** Whether everything it shows is in the timeline, so that a row which leaves that leaves this, and nothing comes for it. */
  val showsTimelineOnly: Boolean get() = false

  suspend fun snapshot(sql: Sql, version: Long): IndexSnapshot

  /**
   * [snapshot] with new flags and colors for [rows], which are known to show exactly where they did ([Changes.retiled]). Null
   * when one of them does not any more and the index has to be read again.
   */
  fun retiled(sql: Sql, snapshot: IndexSnapshot, rows: Set<Long>, version: Long): IndexSnapshot? {
    val colors = snapshot.colors.copyOf()
    val flags = snapshot.flags.copyOf()
    val wanted = RowSet()
    rows.forEach(wanted::add)
    for (position in 0 until snapshot.size) {
      val key = snapshot.keyLow(position)
      if (key !in wanted) continue
      val table = if (flags[position] and TileFlags.ON_SERVER != 0) "remote_asset" else "device_asset"
      val tile = sql.single("SELECT tile FROM $table WHERE row_key = ?1", key) { it.long(0) } ?: return null
      colors[position] = tile.color()
      // Whether a device file matches is not the row's own: it is kept.
      flags[position] = tile.flags() or (flags[position] and TileFlags.ON_DEVICE)
    }
    return snapshot.with(version, colors, flags)
  }
}
