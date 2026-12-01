package de.opennoodle.gallery.core.db

import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.api.LibraryView
import de.opennoodle.gallery.core.api.TileFlags
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.RemoteId
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext

/** Whose timeline: null before anyone signed in, when only the device shows. */
class MainTimeline(private val account: AccountKey?, private val view: LibraryView = LibraryView.Both) {
  /** What the snapshot depends on, for [CoreDatabase.observe]. */
  val statements: List<String> get() = listOf(REMOTE, DEVICE)

  /** Both arms come in order, so they are merged as the larger one is read: nothing is sorted, no object is made per row. */
  suspend fun snapshot(sql: Sql, version: Long): IndexSnapshot {
    val args = args(sql)
    val device = DeviceArm(sql, args)
    val out = IndexBuilder(version, sql.long("SELECT count(*) FROM remote_asset").toInt() + device.size)
    var next = 0
    sql.use(REMOTE, args.copyOf(2)) {
      while (step()) {
        if (out.size and 0xfff == 0) coroutineContext.ensureActive()
        val key = getLong(KEY)
        val tile = getLong(TILE)
        // The instant is only looked at where a device file could come in between.
        while (next < device.size && device.isBefore(next, key, tile) { getLong(CREATED) }) out.add(device.keys[next], device.tiles[next++])
        out.add(key, if (key in device.matched) tile or TileFlags.ON_DEVICE.toLong() else tile)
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

  private fun args(sql: Sql): Array<Any?> = arrayOf(
    (account?.userId ?: NOBODY).toBytes(),
    when (view) {
      LibraryView.Both -> null
      LibraryView.Personal -> "personal"
      LibraryView.Spaces -> "spaces"
    },
    account?.let { key ->
      sql.single("SELECT id FROM account WHERE user_id = ?1 AND local = ?2", key.userId, key.local) { it.long(0) }
    },
  )

  internal companion object {
    private const val KEY = 0
    private const val TILE = 1
    private const val CREATED = 2

    /** No user has the zero id. */
    private val NOBODY = RemoteId(0, 0)

    /** Partners of the viewer (?1) who share into the timeline. */
    private const val OWNERS = "(SELECT shared_by_id FROM partner WHERE shared_with_id = ?1 AND in_timeline = 1)"

    /**
     * Assets with a path into a space of the viewer that the viewer hid: the space, or a linked album in it (#1041). Driven
     * from the viewer's few memberships, because most people hide nothing and this is asked about every asset they own.
     */
    private const val HIDDEN_PATHS = """(
            SELECT sa.asset_id FROM shared_space_member m CROSS JOIN shared_space_asset sa ON sa.space_id = m.space_id
            WHERE m.user_id = ?1 AND m.show_in_timeline = 0
            UNION ALL
            SELECT aa.asset_id FROM shared_space_member m
            CROSS JOIN shared_space_album_link l ON l.space_id = m.space_id
            CROSS JOIN shared_space_album_asset aa ON aa.album_id = l.album_id
            WHERE m.user_id = ?1 AND (
              m.show_in_timeline = 0 OR EXISTS (
                SELECT 1 FROM shared_space_album_hidden h
                WHERE h.space_id = l.space_id AND h.album_id = l.album_id AND h.user_id = ?1
              )
            )
          )"""

    private const val HIDDEN_LIBRARIES = """(
            SELECT sl.library_id FROM shared_space_member m CROSS JOIN shared_space_library sl ON sl.space_id = m.space_id
            WHERE m.user_id = ?1 AND m.show_in_timeline = 0
          )"""

    /**
     * `spaceMergedAsset` of mobile/lib/data/db/main/query/shared_space_timeline.drift, remote half: the notes there on the
     * partner trap, the library view (?2) and the #1041 hide apply. Two things differ, for speed only. The hide is a set
     * looked up per asset instead of three subqueries run per asset. CROSS JOIN fixes the order, asset first: without
     * statistics the planner starts from the viewer's memberships, which is a lookup per space per asset.
     */
    internal val REMOTE = """
      SELECT r.row_key, r.tile, r.created_at
      FROM remote_asset r
      LEFT JOIN stack s ON s.id = r.stack_id
      WHERE r.deleted_at IS NULL AND r.visibility = 'timeline'
      AND (
        (
          r.owner_id = ?1
          AND ?2 IS NOT 'spaces'
          AND r.id NOT IN $HIDDEN_PATHS
          AND (r.library_id IS NULL OR r.library_id NOT IN $HIDDEN_LIBRARIES)
          AND (
            ?2 IS NULL OR (
              NOT EXISTS (SELECT 1 FROM shared_space_asset sa WHERE sa.asset_id = r.id)
              AND NOT EXISTS (SELECT 1 FROM shared_space_library sl WHERE sl.library_id = r.library_id)
              AND NOT EXISTS (SELECT 1 FROM shared_space_album_asset aa WHERE aa.asset_id = r.id)
            )
          )
        )
        OR (?2 IS NULL AND r.owner_id <> ?1 AND r.owner_id IN $OWNERS)
        OR (?2 IS NOT 'personal' AND (
          EXISTS (
            SELECT 1 FROM shared_space_asset sa CROSS JOIN shared_space_member m ON m.space_id = sa.space_id
            WHERE sa.asset_id = r.id AND m.user_id = ?1 AND m.show_in_timeline = 1
          )
          OR EXISTS (
            SELECT 1 FROM shared_space_library sl CROSS JOIN shared_space_member m ON m.space_id = sl.space_id
            WHERE sl.library_id = r.library_id AND m.user_id = ?1 AND m.show_in_timeline = 1
          )
          OR EXISTS (
            SELECT 1 FROM shared_space_album_asset aa
            CROSS JOIN shared_space_album_link l ON l.album_id = aa.album_id
            CROSS JOIN shared_space_member m ON m.space_id = l.space_id
            WHERE aa.asset_id = r.id AND m.user_id = ?1 AND m.show_in_timeline = 1 AND NOT EXISTS (
              SELECT 1 FROM shared_space_album_hidden h
              WHERE h.space_id = l.space_id AND h.album_id = l.album_id AND h.user_id = ?1
            )
          )
        ))
      )
      AND (
        r.stack_id IS NULL
        OR r.id = s.primary_asset_id
        -- a cover that is not here shows its stack flat instead of hiding it
        OR NOT EXISTS (SELECT 1 FROM remote_asset cover WHERE cover.id = s.primary_asset_id)
      )
      ORDER BY r.group_day DESC, r.created_at DESC, r.row_key DESC
    """.trimIndent()

    /** Selected for backup by the account (?3), or the camera folder unless the account excluded it (D14). */
    private const val SHOWN_ALBUMS = """(
        SELECT a.album_key FROM device_album a
        LEFT JOIN device_album_choice c ON c.account = ?3 AND c.volume = a.volume AND c.bucket_id = a.bucket_id
        WHERE c.selection = 'selected' OR (a.is_camera = 1 AND c.selection IS NOT 'excluded')
      )"""

    /**
     * The device half: every file, whether its album shows, and the server rows with its bytes. A file of which the viewer or
     * a partner has a server row is that row, whatever its visibility: filtering here would show the device copy of a locked
     * photo. Of two files with the same bytes the first stored one shows. One pass serves the files that show and the flag on
     * the server rows that are on the device.
     */
    internal val DEVICE = """
      SELECT d.row_key, d.tile, d.created_at, r.row_key,
        (r.owner_id = ?1 OR r.owner_id IN $OWNERS) IS NOT TRUE
        AND ?2 IS NOT 'spaces' AND d.album_key IN $SHOWN_ALBUMS
        AND NOT EXISTS (
          SELECT 1 FROM device_asset e
          WHERE e.checksum = d.checksum AND e.row_key < d.row_key AND e.album_key IN $SHOWN_ALBUMS
        )
      FROM device_asset d LEFT JOIN remote_asset r ON r.checksum = d.checksum
      ORDER BY d.group_day DESC, d.created_at DESC, d.row_key DESC
    """.trimIndent()
  }

  /** The device files that show, in order, and the server rows that some file is a copy of. */
  private class DeviceArm(sql: Sql, args: Array<Any?>) {
    val matched = LongSet(1024)
    var size = 0
      private set
    var keys = LongArray(1024)
      private set
    var tiles = LongArray(1024)
      private set
    private var created = LongArray(1024)

    init {
      sql.use(DEVICE, args) {
        var more = step()
        while (more) {
          val key = getLong(KEY)
          val tile = getLong(TILE)
          val created = getLong(CREATED)
          var shown = true
          // One row per server row with these bytes; mostly none or one.
          do {
            if (!isNull(MATCH)) matched.add(getLong(MATCH))
            if (getLong(SHOWN) == 0L) shown = false
            more = step()
          } while (more && getLong(KEY) == key)
          if (shown) add(key, tile, created)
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

    private companion object {
      const val MATCH = 3
      const val SHOWN = 4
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
