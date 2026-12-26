package de.opennoodle.gallery.core.db

import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.api.LibraryView
import de.opennoodle.gallery.core.api.RowSuccessors
import de.opennoodle.gallery.core.api.TileFlags
import de.opennoodle.gallery.core.api.TimelineOrder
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
class MainTimeline(private val account: AccountKey?, private val view: LibraryView = LibraryView.Both) : IndexQuery {
  override val statements: List<String> get() = listOf(REMOTE, DEVICE, COPIES, DIRECT_PATHS, ALBUM_PATHS, LIBRARY_PATHS)

  override val isPatchable get() = true

  // A trashed cover still hides its stack, and a server row of the viewer or a partner its device copies, whatever its visibility.
  override val showsTimelineOnly get() = true

  // Anyone else's row stands for a device file only while it shows.
  override fun uncovers(sql: Sql, before: IndexSnapshot, left: Set<Long>): Boolean {
    val viewer = account?.userId ?: return false
    val gone = RowSet().also { left.forEach(it::add) }
    return (0 until before.size).any { i ->
      before.flags[i] and COPIED == COPIED && before.keyLow(i) in gone && sql.single(STANDS_ALWAYS, viewer, before.keyLow(i)) { it.long(0) } != 1L
    }
  }

  override val readsShapes get() = true

  /** Both halves come in order, so they are merged as the larger one is read: nothing is sorted, no object is made per row. */
  override suspend fun snapshot(sql: Sql, version: Long): IndexSnapshot {
    val viewer = (account?.userId ?: NOBODY).toBytes()
    val paths = SpacePaths(sql, viewer, view)
    coroutineContext.ensureActive()
    val device = DeviceFiles(sql, viewer, account, view, paths)
    val out = IndexBuilder(version, sql.long("SELECT count(*) FROM remote_asset").toInt() + device.size)
    var next = 0
    sql.use(REMOTE, arrayOf(viewer)) {
      var row = 0
      while (step()) {
        if (row++ and 0xfff == 0) coroutineContext.ensureActive()
        val packed = getLong(KEY)
        val key = packed shr OWNER_BITS
        if (!paths.shows(key, packed and OWNER_MASK)) continue
        val tile = getLong(TILE)
        // The instant is only looked at where a device file could come in between.
        while (next < device.size && device.isBefore(next, key, tile) { getLong(CREATED) }) next = device.addTo(out, next)
        out.add(key, if (key in device.copied) tile or TileFlags.ON_DEVICE.toLong() else tile, getLong(SHAPE).toInt())
      }
    }
    while (next < device.size) next = device.addTo(out, next)
    return out.build(successors = device.successors())
  }

  internal companion object {
    private const val KEY = 0
    private const val TILE = 1
    private const val CREATED = 2
    private const val SHAPE = 3
    private const val OWNER_BITS = 2
    private const val OWNER_MASK = 3L
    internal const val MINE = 0L
    internal const val PARTNERS = 1L
    internal const val OTHERS = 2L
    private const val COPIED = TileFlags.ON_SERVER or TileFlags.ON_DEVICE

    /** No user has the zero id. */
    internal val NOBODY = RemoteId(0, 0)

    /** Partners of the viewer (?1) who share into the timeline. */
    internal const val OWNERS = "(SELECT shared_by_id FROM partner WHERE shared_with_id = ?1 AND in_timeline = 1)"

    /**
     * Nothing but the timeline is displayed: not locked, archived, hidden or trashed assets, on whatever path. A stack shows through
     * its cover, and flat while the cover is not here.
     */
    internal const val DISPLAYED = """r.deleted_at IS NULL AND r.visibility = 'timeline' AND (
        r.stack_id IS NULL OR r.id = s.primary_asset_id
        OR NOT EXISTS (SELECT 1 FROM remote_asset cover WHERE cover.id = s.primary_asset_id)
      )"""

    /** The key and whose it is come as one number: a column costs a call into native code per row. */
    internal val REMOTE = """
      SELECT (r.row_key << 2) | CASE WHEN r.owner_id = ?1 THEN 0 WHEN r.owner_id IN $OWNERS THEN 1 ELSE 2 END, r.tile, r.created_at,
        r.shape
      FROM remote_asset r
      LEFT JOIN stack s ON s.id = r.stack_id
      WHERE $DISPLAYED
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

    /**
     * Whether an asset `r`, with its stack `s`, is somebody else's and shows in the viewer's (?1) timeline: what [SpacePaths.shows]
     * says over the three paths above, asked of one asset. SharedBackupTest holds the two to the same answer.
     */
    internal const val SHOWS_OF_OTHERS = """r.owner_id <> ?1 AND $DISPLAYED AND (
        r.owner_id IN $OWNERS
        OR EXISTS (
          SELECT 1 FROM shared_space_asset sa INDEXED BY shared_space_asset_asset
          CROSS JOIN shared_space_member m ON m.space_id = sa.space_id AND m.user_id = ?1
          WHERE sa.asset_id = r.id AND m.show_in_timeline = 1
        )
        OR EXISTS (
          SELECT 1 FROM shared_space_album_asset aa INDEXED BY shared_space_album_asset_asset
          CROSS JOIN shared_space_album_link l ON l.album_id = aa.album_id
          CROSS JOIN shared_space_member m ON m.space_id = l.space_id AND m.user_id = ?1
          WHERE aa.asset_id = r.id AND m.show_in_timeline = 1 AND NOT EXISTS (
            SELECT 1 FROM shared_space_album_hidden h
            WHERE h.space_id = l.space_id AND h.album_id = l.album_id AND h.user_id = ?1
          )
        )
        OR EXISTS (
          SELECT 1 FROM shared_space_library sl INDEXED BY shared_space_library_library
          CROSS JOIN shared_space_member m ON m.space_id = sl.space_id AND m.user_id = ?1
          WHERE sl.library_id = r.library_id AND m.show_in_timeline = 1
        )
      )"""

    /** Any path at all, into anyone's space: what the personal view leaves out. */
    internal val ANY_PATHS = """
      SELECT r.row_key FROM shared_space_asset sa INDEXED BY shared_space_asset_asset CROSS JOIN remote_asset r ON r.id = sa.asset_id
      UNION ALL
      SELECT r.row_key FROM shared_space_album_asset aa INDEXED BY shared_space_album_asset_asset
      CROSS JOIN remote_asset r ON r.id = aa.asset_id
      UNION ALL
      SELECT r.row_key FROM shared_space_library sl CROSS JOIN remote_asset r ON r.library_id = sl.library_id
    """.trimIndent()

    /** Selected for backup by the account (?2), or the camera folder unless the account excluded it. */
    private const val SHOWN_ALBUMS = """(
        SELECT a.album_key FROM device_album a
        LEFT JOIN device_album_choice c ON c.account = ?2 AND c.volume = a.volume AND c.bucket_id = a.bucket_id
        WHERE c.selection = 'selected' OR (a.is_camera = 1 AND c.selection IS NOT 'excluded')
      )"""

    /**
     * Device files with the bytes of a server row, with that row, and the second of two files with the same bytes, in the
     * order of the checksum. The third column is the row that stands for the file, doubled, plus one when it is the viewer's
     * server row; null when none does. A server row of the viewer or a partner stands for it whatever its visibility, or the
     * device copy of a locked photo would show; of two files the first stored one shows. The last column is the server row of
     * anyone else that could show: it stands for the file only where one of the viewer's spaces shows it (#1455).
     */
    internal val COPIES = """
      SELECT d.row_key, r.row_key, CASE
        WHEN r.owner_id = ?1 THEN r.row_key * 2 + 1
        WHEN r.owner_id IN $OWNERS THEN r.row_key * 2
        ELSE (
          SELECT e.row_key * 2 FROM device_asset e
          WHERE e.checksum = d.checksum AND e.row_key < d.row_key AND e.album_key IN $SHOWN_ALBUMS
          ORDER BY e.row_key LIMIT 1
        )
      END,
      CASE WHEN r.owner_id <> ?1 AND r.owner_id NOT IN $OWNERS AND $DISPLAYED THEN r.row_key END
      FROM device_asset d INDEXED BY device_asset_checksum
      LEFT JOIN remote_asset r ON r.checksum = d.checksum
      LEFT JOIN stack s ON s.id = r.stack_id
      WHERE d.checksum IS NOT NULL
    """.trimIndent()

    /** Whether a server row stands for its device copies whatever its visibility. */
    internal val STANDS_ALWAYS = "SELECT r.owner_id = ?1 OR r.owner_id IN $OWNERS FROM remote_asset r WHERE r.row_key = ?2"

    internal val DEVICE = """
      SELECT d.row_key, d.tile, d.created_at, d.shape FROM device_asset d
      WHERE +d.album_key IN $SHOWN_ALBUMS
      ORDER BY d.group_day DESC, d.created_at DESC, d.row_key DESC
    """.trimIndent()
  }

  /** Which server rows show, as sets of row keys. */
  private class SpacePaths(sql: Sql, viewer: ByteArray, private val view: LibraryView) {
    private val shown = RowSet()
    private val hidden = RowSet()
    private val any = RowSet()

    init {
      if (view == LibraryView.Personal) {
        sql.use(ANY_PATHS, emptyArray()) { while (step()) any.add(getLong(0)) }
      } else for (paths in listOf(DIRECT_PATHS, ALBUM_PATHS, LIBRARY_PATHS)) {
        sql.use(paths, arrayOf(viewer)) { while (step()) (if (getLong(1) != 0L) shown else hidden).add(getLong(0)) }
      }
    }

    /**
     * The viewer's own photo disappears only when every path it has is hidden. A partner's is never taken away by the
     * viewer's hides. Anyone's shows through a path that shows.
     */
    fun shows(row: Long, owner: Long): Boolean = when (view) {
      LibraryView.Both -> owner == PARTNERS || owner == MINE && row !in hidden || row in shown
      LibraryView.Personal -> owner == MINE && row !in any
      LibraryView.Spaces -> row in shown
    }
  }

  /** The device files that show, in order, and the server rows that some file is a copy of. */
  private class DeviceFiles(sql: Sql, viewer: ByteArray, account: AccountKey?, view: LibraryView, paths: SpacePaths) {
    val copied = RowSet()
    private val mine = RowPairs()
    private val others = RowPairs()
    var size = 0
      private set
    var keys = LongArray(1024)
      private set
    var tiles = LongArray(1024)
      private set
    private var created = LongArray(1024)
    private var shapes = ShortArray(1024)

    init {
      val id = account?.let { key ->
        sql.single("SELECT id FROM account WHERE user_id = ?1 AND local = ?2", key.userId, key.local) { it.long(0) }
      }
      val covered = RowSet()
      sql.use(COPIES, arrayOf(viewer, id)) {
        while (step()) {
          if (!isNull(1)) copied.add(getLong(1))
          val isInSpace = !isNull(3) && paths.shows(getLong(3), OTHERS)
          if (isNull(2) && !isInSpace) continue
          val file = getLong(0)
          val standsFor = if (isInSpace) getLong(3) shl 1 else getLong(2)
          covered.add(file)
          // A file that shares its key with the server row is that row.
          if (standsFor shr 1 != file) (if (standsFor and 1 != 0L) mine else others).add(file, standsFor shr 1)
        }
      }
      if (view != LibraryView.Spaces) sql.use(DEVICE, arrayOf(viewer, id)) {
        while (step()) {
          val key = getLong(KEY)
          if (key !in covered) add(key, getLong(TILE), getLong(CREATED), getLong(SHAPE).toInt())
        }
      }
    }

    /** The viewer's own row first, where a partner has the same photo. */
    fun successors(): RowSuccessors = mine.then(others)

    /** The file at [position] into [out]; the next position. */
    fun addTo(out: IndexBuilder, position: Int): Int {
      out.add(keys[position], tiles[position], shapes[position].toInt())
      return position + 1
    }

    private fun add(key: Long, tile: Long, at: Long, shape: Int) {
      if (size == keys.size) {
        keys = keys.copyOf(size * 2)
        tiles = tiles.copyOf(size * 2)
        created = created.copyOf(size * 2)
        shapes = shapes.copyOf(size * 2)
      }
      keys[size] = key
      tiles[size] = tile
      shapes[size] = shape.toShort()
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

/** Two columns of row keys. */
private class RowPairs {
  private var size = 0
  private var from = LongArray(256)
  private var to = LongArray(256)

  fun add(key: Long, other: Long) {
    if (size == from.size) {
      from = from.copyOf(size * 2)
      to = to.copyOf(size * 2)
    }
    from[size] = key
    to[size++] = other
  }

  fun then(more: RowPairs): RowSuccessors = if (size + more.size == 0) RowSuccessors.None else
    RowSuccessors(from.copyOf(size) + more.from.copyOf(more.size), to.copyOf(size) + more.to.copyOf(more.size))
}

private fun Long.day() = (this shr 32).toInt()
internal fun Long.flags() = toInt() and 0x7f
internal fun Long.color() = if (toInt() and 0x80 == 0) 0 else (toInt() ushr 8) or (0xff shl 24)

internal class IndexBuilder(private val version: Long, expected: Int) {
  var size = 0
    private set
  private var keys = LongArray(expected + 16)
  private var tiles = LongArray(keys.size)
  private var sections = IntArray(1024)
  private var sectionCount = 0

  /** Stays null until a shape is known: lists that do not read them keep none. */
  private var shapes: ShortArray? = null

  /** [shape] as the generated `shape` column has it (see [IndexSnapshot.Shape]), 0 where it is not known. */
  fun add(key: Long, tile: Long, shape: Int = 0) {
    if (size == keys.size) {
      keys = keys.copyOf(size * 2)
      tiles = tiles.copyOf(size * 2)
      shapes = shapes?.copyOf(size * 2)
    }
    if (shape != 0) (shapes ?: ShortArray(keys.size).also { shapes = it })[size] = shape.toShort()
    if (size == 0 || tiles[size - 1].day() != tile.day()) {
      if (sectionCount == sections.size) sections = sections.copyOf(sectionCount * 2)
      sections[sectionCount++] = size
    }
    keys[size] = key
    tiles[size++] = tile
  }

  fun build(order: TimelineOrder = TimelineOrder.NewestFirst, successors: RowSuccessors = RowSuccessors.None) = IndexSnapshot(
    version, size, null, keys.copyOf(size), IntArray(size) { tiles[it].day() }, IntArray(size) { tiles[it].color() },
    IntArray(size) { tiles[it].flags() }, sections.copyOf(sectionCount), order, successors, shapes?.copyOf(size),
  )
}

/** Row keys as bits. They come from one small sequence, so this is a few dozen kilobytes and stays in the cache. */
internal class RowSet {
  private var bits = LongArray(4096)

  fun add(row: Long) {
    val word = word(row)
    if (word >= bits.size) bits = bits.copyOf(maxOf(word + 1, bits.size * 2))
    bits[word] = bits[word] or (1L shl row.toInt())
  }

  operator fun contains(row: Long): Boolean {
    val word = word(row)
    return word < bits.size && bits[word] and (1L shl row.toInt()) != 0L
  }

  private fun word(row: Long) = Math.toIntExact(row shr 6)
}
