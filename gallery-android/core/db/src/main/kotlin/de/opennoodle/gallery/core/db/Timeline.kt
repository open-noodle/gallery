package de.opennoodle.gallery.core.db

import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.api.LibraryView
import de.opennoodle.gallery.core.api.TileFlags
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.RemoteId
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext

/**
 * The main timeline: `spaceMergedAsset` of mobile/lib/data/db/main/query/shared_space_timeline.drift, whose notes on the
 * partner trap, the library view and the #1041 hide apply. [account] is null before anyone signed in, when only the device
 * shows.
 *
 * The Drift query asks, per asset and in time order, which of its space paths show: several lookups per asset at random
 * places of indexes on 16-byte ids. Here each leg is a query of its own in the order of those ids, which walks two indexes
 * side by side, and leaves a set of row keys; then the assets are read once, in time order, from one index. The same legs, on
 * 200,000 assets less than half the time. OracleTest holds the two to the same answer.
 */
class MainTimeline(private val account: AccountKey?, private val view: LibraryView = LibraryView.Both) {
  /** What the snapshot depends on, for [CoreDatabase.observe]. */
  val statements: List<String> get() = listOf(REMOTE, DEVICE, COPIES, DIRECT_PATHS, ALBUM_PATHS, LIBRARY_PATHS)

  /** Both halves come in order, so they are merged as the larger one is read: nothing is sorted, no object is made per row. */
  suspend fun snapshot(sql: Sql, version: Long): IndexSnapshot {
    val viewer = (account?.userId ?: NOBODY).toBytes()
    val paths = SpacePaths(sql, viewer, view)
    coroutineContext.ensureActive()
    val device = DeviceFiles(sql, viewer, account, view)
    val out = IndexBuilder(version, sql.long("SELECT count(*) FROM remote_asset").toInt() + device.size)
    var next = 0
    sql.use(REMOTE, arrayOf(viewer)) {
      var row = 0
      while (step()) {
        if (row++ and 0xfff == 0) coroutineContext.ensureActive()
        val key = getLong(KEY)
        if (!paths.shows(key, getLong(OWNER))) continue
        val tile = getLong(TILE)
        // The instant is only looked at where a device file could come in between.
        while (next < device.size && device.isBefore(next, key, tile) { getLong(CREATED) }) out.add(device.keys[next], device.tiles[next++])
        out.add(key, if (key in device.copied) tile or TileFlags.ON_DEVICE.toLong() else tile)
      }
    }
    while (next < device.size) out.add(device.keys[next], device.tiles[next++])
    return out.build()
  }

  /**
   * [snapshot] with new flags and colors for [rows], which are known to show exactly where they did ([Changes.retiled]). Null
   * when one of them does not any more and the index has to be read again.
   */
  fun retiled(sql: Sql, snapshot: IndexSnapshot, rows: Set<Long>, version: Long): IndexSnapshot? {
    val colors = snapshot.colors.copyOf()
    val flags = snapshot.flags.copyOf()
    val wanted = LongSet(rows.size)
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

  internal companion object {
    private const val KEY = 0
    private const val TILE = 1
    private const val CREATED = 2
    private const val OWNER = 3
    internal const val MINE = 0L
    internal const val PARTNERS = 1L

    /** No user has the zero id. */
    private val NOBODY = RemoteId(0, 0)

    /** Partners of the viewer (?1) who share into the timeline. */
    private const val OWNERS = "(SELECT shared_by_id FROM partner WHERE shared_with_id = ?1 AND in_timeline = 1)"

    /** Nothing but the timeline is displayed: not locked, archived, hidden or trashed assets, on whatever path. */
    internal val REMOTE = """
      SELECT r.row_key, r.tile, r.created_at, CASE WHEN r.owner_id = ?1 THEN 0 WHEN r.owner_id IN $OWNERS THEN 1 ELSE 2 END
      FROM remote_asset r
      LEFT JOIN stack s ON s.id = r.stack_id
      WHERE r.deleted_at IS NULL AND r.visibility = 'timeline'
      AND (
        r.stack_id IS NULL
        OR r.id = s.primary_asset_id
        -- a cover that is not here shows its stack flat instead of hiding it
        OR NOT EXISTS (SELECT 1 FROM remote_asset cover WHERE cover.id = s.primary_asset_id)
      )
      ORDER BY r.group_day DESC, r.created_at DESC, r.row_key DESC
    """.trimIndent()

    // The paths from an asset into the viewer's spaces, and whether the viewer lets each into the timeline. CROSS JOIN and
    // INDEXED BY keep them in the order of the asset's id: without statistics the planner would start from the spaces.

    internal val DIRECT_PATHS = """
      SELECT r.row_key, m.show_in_timeline
      FROM shared_space_asset sa INDEXED BY shared_space_asset_asset
      CROSS JOIN shared_space_member m ON m.space_id = sa.space_id AND m.user_id = ?1
      CROSS JOIN remote_asset r ON r.id = sa.asset_id
    """.trimIndent()

    /** Hidden with its space or, by this viewer, on its own. The link's own flag is only about the space's page. */
    internal val ALBUM_PATHS = """
      SELECT r.row_key, m.show_in_timeline = 1 AND NOT EXISTS (
        SELECT 1 FROM shared_space_album_hidden h
        WHERE h.space_id = l.space_id AND h.album_id = l.album_id AND h.user_id = ?1
      )
      FROM shared_space_album_asset aa INDEXED BY shared_space_album_asset_asset
      CROSS JOIN shared_space_album_link l ON l.album_id = aa.album_id
      CROSS JOIN shared_space_member m ON m.space_id = l.space_id AND m.user_id = ?1
      CROSS JOIN remote_asset r ON r.id = aa.asset_id
    """.trimIndent()

    internal val LIBRARY_PATHS = """
      SELECT r.row_key, m.show_in_timeline
      FROM shared_space_library sl
      CROSS JOIN shared_space_member m ON m.space_id = sl.space_id AND m.user_id = ?1
      CROSS JOIN remote_asset r ON r.library_id = sl.library_id
    """.trimIndent()

    /** Any path at all, into anyone's space: what the personal view leaves out. */
    internal val ANY_PATHS = """
      SELECT r.row_key FROM shared_space_asset sa INDEXED BY shared_space_asset_asset CROSS JOIN remote_asset r ON r.id = sa.asset_id
      UNION ALL
      SELECT r.row_key FROM shared_space_album_asset aa INDEXED BY shared_space_album_asset_asset
      CROSS JOIN remote_asset r ON r.id = aa.asset_id
      UNION ALL
      SELECT r.row_key FROM shared_space_library sl CROSS JOIN remote_asset r ON r.library_id = sl.library_id
    """.trimIndent()

    /** Selected for backup by the account (?2), or the camera folder unless the account excluded it (D14). */
    private const val SHOWN_ALBUMS = """(
        SELECT a.album_key FROM device_album a
        LEFT JOIN device_album_choice c ON c.account = ?2 AND c.volume = a.volume AND c.bucket_id = a.bucket_id
        WHERE c.selection = 'selected' OR (a.is_camera = 1 AND c.selection IS NOT 'excluded')
      )"""

    /**
     * Device files with the bytes of a server row, with that row, and the second of two files with the same bytes, in the
     * order of the checksum. The last column: the file does not show. A server row of the viewer or a partner stands for it
     * whatever its visibility, or the device copy of a locked photo would show; of two files the first stored one shows.
     */
    internal val COPIES = """
      SELECT d.row_key, r.row_key, r.owner_id = ?1 OR r.owner_id IN $OWNERS OR EXISTS (
        SELECT 1 FROM device_asset e
        WHERE e.checksum = d.checksum AND e.row_key < d.row_key AND e.album_key IN $SHOWN_ALBUMS
      )
      FROM device_asset d INDEXED BY device_asset_checksum
      LEFT JOIN remote_asset r ON r.checksum = d.checksum
      WHERE d.checksum IS NOT NULL
    """.trimIndent()

    internal val DEVICE = """
      SELECT d.row_key, d.tile, d.created_at FROM device_asset d
      WHERE +d.album_key IN $SHOWN_ALBUMS
      ORDER BY d.group_day DESC, d.created_at DESC, d.row_key DESC
    """.trimIndent()
  }

  /** Which server rows show, as sets of row keys. */
  private class SpacePaths(sql: Sql, viewer: ByteArray, private val view: LibraryView) {
    private val shown = LongSet(1024)
    private val hidden = LongSet(1024)
    private val any = LongSet(1024)

    init {
      for (paths in listOf(DIRECT_PATHS, ALBUM_PATHS, LIBRARY_PATHS)) {
        sql.use(paths, arrayOf(viewer)) { while (step()) (if (getLong(1) != 0L) shown else hidden).add(getLong(0)) }
      }
      if (view == LibraryView.Personal) sql.use(ANY_PATHS, emptyArray()) { while (step()) any.add(getLong(0)) }
    }

    /**
     * The viewer's own photo disappears only when every path it has is hidden. A partner's is never taken away by the
     * viewer's hides. Anyone's shows through a path that shows.
     */
    fun shows(row: Long, owner: Long): Boolean = when (view) {
      LibraryView.Both -> owner == PARTNERS || owner == MINE && row !in hidden || row in shown
      LibraryView.Personal -> owner == MINE && row !in hidden && row !in any
      LibraryView.Spaces -> row in shown
    }
  }

  /** The device files that show, in order, and the server rows that some file is a copy of. */
  private class DeviceFiles(sql: Sql, viewer: ByteArray, account: AccountKey?, view: LibraryView) {
    val copied = LongSet(1024)
    var size = 0
      private set
    var keys = LongArray(1024)
      private set
    var tiles = LongArray(1024)
      private set
    private var created = LongArray(1024)

    init {
      val id = account?.let { key ->
        sql.single("SELECT id FROM account WHERE user_id = ?1 AND local = ?2", key.userId, key.local) { it.long(0) }
      }
      val covered = LongSet(1024)
      sql.use(COPIES, arrayOf(viewer, id)) {
        while (step()) {
          if (!isNull(1)) copied.add(getLong(1))
          if (getLong(2) != 0L) covered.add(getLong(0))
        }
      }
      if (view != LibraryView.Spaces) sql.use(DEVICE, arrayOf(viewer, id)) {
        while (step()) {
          val key = getLong(KEY)
          if (key !in covered) add(key, getLong(TILE), getLong(CREATED))
        }
      }
    }

    private fun add(key: Long, tile: Long, at: Long) {
      if (size == keys.size) {
        keys = keys.copyOf(size * 2)
        tiles = tiles.copyOf(size * 2)
        created = created.copyOf(size * 2)
      }
      keys[size] = key
      tiles[size] = tile
      created[size++] = at
    }

    inline fun isBefore(position: Int, key: Long, tile: Long, createdAt: () -> Long): Boolean {
      val days = tiles[position].day() - tile.day()
      if (days != 0) return days > 0
      val instants = created[position].compareTo(createdAt())
      return if (instants != 0) instants > 0 else keys[position] > key
    }
  }
}

private fun Long.day() = (this shr 32).toInt()
private fun Long.flags() = toInt() and 0x7f
private fun Long.color() = if (toInt() and 0x80 == 0) 0 else (toInt() ushr 8) or (0xff shl 24)

private class IndexBuilder(private val version: Long, expected: Int) {
  var size = 0
    private set
  private var keys = LongArray(expected + 16)
  private var tiles = LongArray(keys.size)
  private var sections = IntArray(1024)
  private var sectionCount = 0

  fun add(key: Long, tile: Long) {
    if (size == keys.size) {
      keys = keys.copyOf(size * 2)
      tiles = tiles.copyOf(size * 2)
    }
    if (size == 0 || tiles[size - 1].day() != tile.day()) {
      if (sectionCount == sections.size) sections = sections.copyOf(sectionCount * 2)
      sections[sectionCount++] = size
    }
    keys[size] = key
    tiles[size++] = tile
  }

  fun build() = IndexSnapshot(
    version, size, null, keys.copyOf(size), IntArray(size) { tiles[it].day() }, IntArray(size) { tiles[it].color() },
    IntArray(size) { tiles[it].flags() }, sections.copyOf(sectionCount),
  )
}

/** Open addressing over positive keys. Row keys start at 1. */
internal class LongSet(expected: Int) {
  private var table = LongArray(Integer.highestOneBit((expected + 8) * 2) * 2)
  private var size = 0

  fun add(value: Long) {
    if (size * 2 >= table.size) {
      val old = table
      table = LongArray(old.size * 2)
      for (kept in old) if (kept != 0L) table[slot(kept)] = kept
    }
    val slot = slot(value)
    if (table[slot] == 0L) size++
    table[slot] = value
  }

  operator fun contains(value: Long): Boolean = table[slot(value)] != 0L

  /** Where [value] is, or the empty place it belongs in. */
  private fun slot(value: Long): Int {
    val mask = table.size - 1
    var i = (value * -0x61c8864680b583ebL ushr 32).toInt() and mask
    while (table[i] != 0L && table[i] != value) i = (i + 1) and mask
    return i
  }
}
