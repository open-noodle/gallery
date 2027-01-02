package de.opennoodle.gallery.core.db

import de.opennoodle.gallery.core.api.Album
import de.opennoodle.gallery.core.api.AlbumDetails
import de.opennoodle.gallery.core.api.AlbumMember
import de.opennoodle.gallery.core.api.AlbumOrder
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.CollectionUser
import de.opennoodle.gallery.core.api.KnownPhotos
import de.opennoodle.gallery.core.api.MapFilter
import de.opennoodle.gallery.core.api.MapMarkers
import de.opennoodle.gallery.core.api.Partner
import de.opennoodle.gallery.core.api.Partners
import de.opennoodle.gallery.core.api.Person
import de.opennoodle.gallery.core.api.PersonRef
import de.opennoodle.gallery.core.api.PhotoExif
import de.opennoodle.gallery.core.api.PhotoInfo
import de.opennoodle.gallery.core.api.PhotoText
import de.opennoodle.gallery.core.api.Place
import de.opennoodle.gallery.core.api.RemovableSpace
import de.opennoodle.gallery.core.api.Space
import de.opennoodle.gallery.core.api.SpaceAlbum
import de.opennoodle.gallery.core.api.SpaceAlbums
import de.opennoodle.gallery.core.api.SpaceFolder
import de.opennoodle.gallery.core.api.SpaceMember
import de.opennoodle.gallery.core.api.SyncedMemory
import de.opennoodle.gallery.core.api.spaceRole
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.AlbumRole
import de.opennoodle.gallery.core.model.GeoBounds
import de.opennoodle.gallery.core.model.GeoPoint
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.model.ServerText
import de.opennoodle.gallery.core.model.SpaceRole
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withTimeoutOrNull
import java.time.LocalDate
import kotlin.coroutines.coroutineContext
import kotlin.time.Duration
import kotlin.time.TimeMark

/**
 * Albums, spaces, people and memories as they were synced. Every read is one snapshot, and is done again when something it reads changed: at once
 * for what the user did, and otherwise no sooner than [Pace] says, so that a sync cannot keep a core busy with it.
 *
 * A photo counts, and stands for a collection, where that collection's page shows it: never a locked one or one in the trash.
 */
class DatabaseCollections internal constructor(private val db: CoreDatabase, private val pace: Pace) {
  constructor(db: CoreDatabase) : this(db, Pace())

  /** The lists as they were read last: a page that is opened again shows them before they are read anew. */
  private val lastAlbums = Last<List<Album>>()
  private val lastSpaces = Last<List<Space>>()
  private val lastPartners = Last<Partners>()

  fun albums(account: AccountKey): Flow<List<Album>> = lastAlbums.before(ALBUM_STATEMENTS, account) { albums(account, null) }

  fun album(account: AccountKey, id: RemoteId): Flow<AlbumDetails?> = observe(ALBUM_STATEMENTS + ALBUM_MEMBERS) {
    albums(account, id).singleOrNull()?.let { album -> AlbumDetails(album, albumMembers(id)) }
  }

  suspend fun rowsOfAlbum(id: RemoteId): Set<RowKey> =
    db.read { query(ALBUM_ROWS, id) { RowKey(0, it.long(0)) }.toSet() }

  suspend fun albumsWith(account: AccountKey, asset: RemoteId): List<Album> = db.read {
    query("SELECT album_id FROM remote_album_asset WHERE asset_id = ?1", asset) { it.id(0) }.flatMap { albums(account, it) }
  }

  /** For a photo that is shown already: its facts, its owner's name, and where the viewer finds it besides. */
  fun photoInfo(account: AccountKey, asset: RemoteId): Flow<PhotoInfo?> = observe(PHOTO_INFO_STATEMENTS) {
    if (!holds(account)) return@observe null
    single(PHOTO, asset) { row ->
      val exif = if (row.value(2) == null) null else PhotoExif(
        row.longOrNull(3), row.textOrNull(4)?.let(ServerText::line)?.ifEmpty { null }, ServerText.page(row.textOrNull(5)).trim(), row.longOrNull(6)?.toInt(),
        row.clean(7), row.clean(8), row.clean(9), row.value(10) as? Double, row.value(11) as? Double, row.longOrNull(12)?.toInt(), row.clean(13),
        row.longOrNull(14), row.point(15), row.clean(17), row.clean(18), row.clean(19),
      )
      Triple(row.id(0), row.textOrNull(1)?.let(ServerText::line), exif)
    }?.let { (owner, name, exif) ->
      val albums = query(ALBUMS_WITH, asset) { it.id(0) }.flatMap { albums(account, it) }.sortedBy { it.name.lowercase() }
      val spaces = query(SPACES_WITH, account.userId, asset) { it.id(0) }.flatMap { spaces(account, it) }.sortedBy { it.name.lowercase() }
      PhotoInfo(asset, owner, name, exif, albums, spaces)
    }
  }

  /**
   * The lines the server read in [asset] and shows, in the order they came, as the Flutter app reads them (`OcrRepository.get`).
   * Nothing of a locked photo. Rows of the last generation stay until a reset completes, so the boxes neither go nor double meanwhile.
   */
  fun photoText(account: AccountKey, asset: RemoteId): Flow<List<PhotoText>> = observe(listOf(PHOTO_TEXT, HOLDS)) {
    if (!holds(account)) return@observe emptyList()
    query(PHOTO_TEXT, asset) { row ->
      fun at(column: Int) = row.double(column).toFloat()
      PhotoText(row.text(0), at(1), at(2), at(3), at(4), at(5), at(6), at(7), at(8))
    }
  }

  private fun Row.clean(column: Int): String? = textOrNull(column)?.let(ServerText::line)?.trim()?.ifEmpty { null }

  fun spaces(account: AccountKey): Flow<List<Space>> = lastSpaces.before(SPACE_STATEMENTS, account) { spaces(account, null) }

  fun space(account: AccountKey, id: RemoteId): Flow<Space?> = observe(SPACE_STATEMENTS) { spaces(account, id).singleOrNull() }

  fun spaceAlbums(account: AccountKey, space: RemoteId): Flow<SpaceAlbums> = observe(listOf(SPACE_ALBUMS, FOLDERS, HOLDS)) { spaceAlbums(account, space) }

  fun partners(account: AccountKey): Flow<Partners> = lastPartners.before(listOf(PARTNERS, HOLDS), account) { partners(account) }

  private val lastPlaces = Last<List<Place>>()

  /** The cities of the viewer's own photos (`getPlaces`), in no order. */
  fun places(account: AccountKey): Flow<List<Place>> = lastPlaces.before(listOf(PLACES, CITY_PHOTOS, HOLDS), account) {
    if (!holds(account)) return@before emptyList()
    class Found(val row: RowKey, val at: GeoPoint?, val country: String?)
    val photos = HashMap<String, Int>()
    query(CITY_PHOTOS, account.userId) { photos[it.text(0)] = it.int(1) }
    val cities = LinkedHashMap<String, Found>()
    query(PLACES, account.userId) { cities[it.text(0)] = Found(RowKey(0, it.long(1)), it.point(3), it.textOrNull(5)?.let(ServerText::line)?.trim()?.ifEmpty { null }) }
    val covers = cities.values.map { it.row }.chunked(COVERS).flatMap { assetDetails(it, account) }.associateBy { it.ref.row }
    cities.mapNotNull { (city, found) -> covers[found.row]?.let { Place(city, photos[city] ?: 0, it, found.at, found.country) } }
  }

  fun markers(account: AccountKey, filter: MapFilter, now: () -> Long): Flow<MapMarkers> = observe(listOf(MARKERS_BY_PLACE, HOLDS)) {
    if (!holds(account)) return@observe MapMarkers.None
    val out = MarkerBuilder()
    use(if (isMapFull(filter, GeoBounds.World)) MARKERS_BY_PHOTO else MARKERS_BY_PLACE, mapArguments(account, filter, now()).toTypedArray()) {
      while (step()) {
        if (out.size and 0xfff == 0) coroutineContext.ensureActive()
        out.add(getLong(0), getDouble(1), getDouble(2), getLong(3) != 0L, if (isNull(4)) null else getText(4), if (isNull(5)) null else getText(5))
      }
    }
    out.build()
  }

  suspend fun details(account: AccountKey, rows: Collection<RowKey>): List<AssetDetails> = db.read { if (holds(account)) assetDetails(rows, account) else emptyList() }

  suspend fun locationOf(account: AccountKey, asset: RemoteId): GeoPoint? = db.read {
    if (holds(account)) single("SELECT latitude, longitude FROM remote_exif WHERE asset_id = ?1", asset) { it.point(0) } else null
  }

  private fun Row.point(column: Int): GeoPoint? {
    val latitude = value(column) as? Double ?: return null
    val longitude = value(column + 1) as? Double ?: return null
    return GeoPoint(latitude, longitude).takeIf { it.isValid }
  }

  suspend fun removableSpaces(account: AccountKey, assets: Collection<RemoteId>): List<RemovableSpace> {
    if (assets.isEmpty()) return emptyList()
    val found = LinkedHashMap<RemoteId, RemovableSpace>()
    db.read {
      query(REMOVABLE, account.userId, idList(assets)) { row ->
        val id = row.id(0)
        val before = found[id]
        found[id] = RemovableSpace(id, row.text(1), row.textOrNull(2), before?.assets.orEmpty() + row.id(3))
      }
    }
    return found.values.sortedWith(compareByDescending<RemovableSpace> { it.assets.size }.thenBy { it.name.lowercase() }.thenBy { it.id.toString() })
  }

  suspend fun spaceOf(account: AccountKey, asset: RemoteId): RemoteId? = db.read { single(SPACE_OF, account.userId, asset) { it.id(0) } }

  /** Whether [album] is an album of the viewer's, of a space, or both: what changes in it changes there. */
  suspend fun spacesOf(album: RemoteId): List<RemoteId> =
    db.read { query("SELECT space_id FROM shared_space_album_link WHERE album_id = ?1", album) { it.id(0) } }

  // People

  /**
   * The viewer's own, without the hidden ones: those with a name, and those on [minimumFaces] faces. Only faces on photos of the
   * timeline count.
   */
  fun people(account: AccountKey, minimumFaces: Int): Flow<List<Person>> = observe(listOf(PEOPLE, HOLDS)) {
    if (!holds(account)) emptyList() else query(PEOPLE, account.userId, minimumFaces) { it.person(photos = it.int(5)) }
  }

  /** Hidden or not. Null for one that is not the viewer's, or not here. */
  fun person(account: AccountKey, id: RemoteId): Flow<Person?> = observe(listOf(PERSON, HOLDS)) {
    if (!holds(account)) null else single(PERSON, account.userId, id) { it.person(photos = null) }
  }

  /** Once each, however many of their faces are on it. */
  suspend fun peopleOn(account: AccountKey, asset: RemoteId): List<Person> =
    db.read { if (!holds(account)) emptyList() else query(PEOPLE_ON, account.userId, asset) { it.person(photos = null) } }

  /**
   * The people of [space] as its list on the server has them (`getPersonsBySpaceId`, `getSpacePeople`), from what the space
   * people streams synced: not hidden, pets where the space has them, on a shown face of a photo that is in the space as its
   * timeline has it, and named or on [minimumFaces] photos by the server's stored count. Named as the viewer named them. Null
   * where the last stream did not bring the people of spaces in full: an older server, or one that could not be read.
   */
  fun spacePeople(account: AccountKey, space: RemoteId, minimumFaces: Int): Flow<List<Person>?> = observe(listOf(SPACE_PEOPLE, SPACE_PEOPLE_SYNCED, HOLDS)) {
    if (!holds(account) || long(SPACE_PEOPLE_SYNCED) != 1L) null
    else query(SPACE_PEOPLE, account.userId, space, minimumFaces) {
      Person(
        PersonRef(it.id(0), space), ServerText.line(it.text(1)), it.longOrNull(2)?.let { day -> LocalDate.ofEpochDay(Math.floorDiv(day, DAY)) },
        it.long(3), it.int(5), it.boolean(4), it.boolean(6),
      )
    }
  }

  /** The last commit, and whether what came after [version] may have changed a list of people. */
  fun peopleChangedSince(version: Long?): Pair<Long, Boolean> =
    db.version.value.let { now -> now to (version == null || db.changesSince(version).touch(PEOPLE_TABLES)) }

  // Memories

  /** Those to be shown on the day that begins [at], midnight in UTC. */
  fun lane(account: AccountKey, at: Long): Flow<List<SyncedMemory>> = observe(MEMORY_STATEMENTS + HOLDS) {
    if (!holds(account)) emptyList() else memories(account, at, lasting = true, saved = false)
  }

  /** All that were shown by then. */
  fun memories(account: AccountKey, at: Long, saved: Boolean): Flow<List<SyncedMemory>> = observe(MEMORY_STATEMENTS + HOLDS) {
    if (!holds(account)) emptyList() else memories(account, at, lasting = false, saved)
  }

  /** Whatever its day. */
  suspend fun memory(account: AccountKey, id: RemoteId): SyncedMemory? = db.read { if (holds(account)) memory(account, id) else null }

  fun memoryPhotos(account: AccountKey, ids: Collection<RemoteId>): Flow<KnownPhotos> = observe(MEMORY_PHOTO_STATEMENTS + HOLDS) { memoryPhotosOf(account, ids) }

  suspend fun memoryPhotosNow(account: AccountKey, ids: Collection<RemoteId>): KnownPhotos = db.read { memoryPhotosOf(account, ids) }

  private fun Sql.memoryPhotosOf(account: AccountKey, ids: Collection<RemoteId>) =
    if (holds(account)) memoryPhotos(account, ids) else KnownPhotos(emptyMap(), emptySet())

  /** The last commit, and whether what came after [version] changed a memory. */
  fun memoriesChangedSince(version: Long?): Pair<Long, Boolean> =
    db.version.value.let { now -> now to (version == null || db.changesSince(version).touch(MEMORY_TABLES)) }

  private fun Row.person(photos: Int?) = Person(
    PersonRef(id(0)), ServerText.line(text(1)), longOrNull(2)?.let { LocalDate.ofEpochDay(Math.floorDiv(it, DAY)) }, long(3), photos, boolean(4),
  )

  private fun <T> observe(statements: List<String>, query: suspend Sql.() -> T): Flow<T> = reading(statements, query).map { it.second }

  /** With the commit it has at least. */
  private fun <T> reading(statements: List<String>, query: suspend Sql.() -> T): Flow<Pair<Long, T>> = flow {
    val tables = db.tablesOf(statements)
    var seen: Long? = null
    var next: TimeMark? = null
    while (true) {
      val now = db.version.value
      val before = seen
      val changes = before?.let(db::changesSince)
      if (changes == null || changes.touch(tables)) {
        val rest = -(next?.elapsedNow() ?: Duration.ZERO)
        if (changes != null && !changes.urgent && rest.isPositive()) {
          // More may have come meanwhile, and some of it may be the user's doing.
          withTimeoutOrNull(rest) { db.version.first { db.changesSince(before).urgent } }
          continue
        }
        val start = pace.time.markNow()
        val read = db.version.value
        emit(read to db.read(query))
        seen = read
        next = pace.time.markNow() + maxOf(start.elapsedNow() * pace.rest, pace.least)
      } else {
        seen = now
        db.version.first { it != now }
      }
    }
  }

  private inner class Last<T> {
    private inner class Kept(val account: AccountKey, val generation: Long?, val version: Long, val value: T)

    @Volatile private var kept: Kept? = null

    /**
     * What was read last, where it is of the same sign-in and the user has changed nothing since: another one's rows are not these,
     * even of the same account, and what was just renamed has its new name.
     */
    fun before(statements: List<String>, account: AccountKey, query: suspend Sql.() -> T): Flow<T> = flow {
      val generation = db.read { if (holds(account)) single("SELECT generation FROM sync_state") { it.longOrNull(0) } else null }
      val tables = db.tablesOf(statements)
      kept?.takeIf { generation != null && it.account == account && it.generation == generation }?.let { last ->
        val changes = db.changesSince(last.version)
        if (!(changes.urgent && changes.touch(tables))) emit(last.value)
      }
      reading(statements, query).collect { (version, value) ->
        kept = Kept(account, generation, version, value)
        emit(value)
      }
    }
  }

  // Albums

  private fun Sql.albums(account: AccountKey, only: RemoteId?): List<Album> {
    if (!holds(account)) return emptyList()
    class Row(
      val id: RemoteId, val name: String, val description: String, val createdAt: Long, val updatedAt: Long, val activity: Boolean, val order: String,
      val owner: CollectionUser?, val ownerId: RemoteId?, val role: String?, val others: Boolean, val photos: Int, val first: Long?, val last: Long?, val cover: RowKey?,
      val pinned: Boolean,
    )
    val rows = query(ALBUMS, account.userId, only) { row ->
      Row(
        row.id(0), row.text(1), row.text(2), row.long(3), row.long(4), row.boolean(5), row.text(6),
        row.idOrNull(7)?.let { row.user(7) }, row.idOrNull(13), row.textOrNull(14), row.boolean(15), row.int(16), row.longOrNull(17), row.longOrNull(18),
        row.longOrNull(19)?.let { RowKey(0, it) }, row.boolean(20),
      )
    }
    val covers = covers(account, rows.mapNotNull { it.cover })
    return rows.map { row ->
      Album(
        row.id, row.name, row.description, row.createdAt, row.updatedAt, row.cover?.let(covers::get), row.activity, albumOrder(row.order), row.photos,
        row.first, row.last, row.owner, if (row.ownerId == account.userId) AlbumRole.Owner else AlbumRole.of(row.role), row.others, row.pinned,
      )
    }
  }

  private fun Sql.albumMembers(album: RemoteId): List<AlbumMember> = query(ALBUM_MEMBERS, album) { AlbumMember(it.user(0), AlbumRole.of(it.text(6))) }
    .sortedWith(compareBy({ it.role != AlbumRole.Owner }, { it.user.name.lowercase() }, { it.user.id.toString() }))

  // Spaces

  private fun Sql.spaces(account: AccountKey, only: RemoteId?): List<Space> {
    if (!holds(account)) return emptyList()
    val members = HashMap<RemoteId, ArrayList<SpaceMember>>()
    query(SPACE_MEMBERS, only) { row ->
      members.getOrPut(row.id(0)) { ArrayList() } += SpaceMember(
        row.user(1), SpaceRole.of(row.text(7)), row.long(8), row.boolean(9),
      )
    }
    class Row(
      val id: RemoteId, val name: String, val description: String?, val color: String?, val createdBy: RemoteId, val cropY: Int?, val people: Boolean,
      val pets: Boolean, val activity: Long?, val createdAt: Long, val updatedAt: Long, val albums: Int, val cover: RowKey?, val role: String?, val shown: Boolean,
    )
    val rows = query(SPACES, account.userId, only) { row ->
      Row(
        row.id(0), row.text(1), row.textOrNull(2), row.textOrNull(3), row.id(4), row.longOrNull(5)?.toInt(), row.boolean(6), row.boolean(7),
        row.longOrNull(8), row.long(9), row.long(10), row.int(11), row.longOrNull(12)?.let { RowKey(0, it) },
        row.textOrNull(13), row.boolean(14),
      )
    }
    class Photos(val count: Int, val recent: List<RowKey>)
    val photos = rows.associate { row ->
      row.id to single(SPACE_PHOTOS, account.userId, row.id) { shown ->
        Photos(shown.int(0), shown.textOrNull(1)?.split(',').orEmpty().map { RowKey(0, it.toLong()) })
      }!!
    }
    val covers = covers(account, rows.mapNotNull { it.cover } + photos.values.flatMap { it.recent })
    return rows.map { row ->
      val all = members[row.id].orEmpty()
        .sortedWith(compareBy({ it.role != SpaceRole.Owner }, { it.user.name.lowercase() }, { it.user.id.toString() }))
      val there = photos.getValue(row.id)
      Space(
        row.id, row.name, row.description, row.color, row.createdBy, row.cover?.let(covers::get), row.cropY, row.people, row.pets, row.activity, row.createdAt,
        row.updatedAt, all, there.count, row.albums, there.recent.mapNotNull(covers::get), spaceRole(row.createdBy, SpaceRole.of(row.role), account.userId),
        row.shown,
      )
    }
  }

  private fun Sql.spaceAlbums(account: AccountKey, space: RemoteId): SpaceAlbums {
    if (!holds(account)) return SpaceAlbums.None
    val albums = ArrayList<(Map<RowKey, AssetDetails>) -> SpaceAlbum>()
    val wanted = ArrayList<RowKey>()
    query(SPACE_ALBUMS, account.userId, space) { row ->
      val cover = row.longOrNull(12)?.let { RowKey(0, it) }?.also { wanted += it }
      val id = row.id(0)
      val name = row.text(1)
      val description = row.textOrNull(2)
      val shown = row.boolean(3)
      val hidden = row.boolean(4)
      val folder = row.idOrNull(5)
      val photos = row.int(6)
      val first = row.longOrNull(7)?.let(::utcDay)
      val last = row.longOrNull(8)?.let(::utcDay)
      val linked = row.long(9)
      val updated = row.long(10)
      val created = row.long(11)
      val order = albumOrder(row.text(13))
      val role = AlbumRole.of(row.textOrNull(14))
      albums += { covers -> SpaceAlbum(id, space, name, description, cover?.let(covers::get), shown, hidden, folder, photos, linked, updated, created, first, last, order, role) }
    }
    val covers = covers(account, wanted)
    return SpaceAlbums(albums.map { it(covers) }, query(FOLDERS, space) { SpaceFolder(it.id(0), it.idOrNull(1), it.text(2)) })
  }

  // Partners

  private fun Sql.partners(account: AccountKey): Partners {
    if (!holds(account)) return Partners.None
    val all = query(PARTNERS, account.userId) { row -> row.boolean(0) to Partner(row.user(2), row.boolean(1)) }
      .sortedWith(compareBy({ it.second.user.name.lowercase() }, { it.second.user.id.toString() }))
    return Partners(all.filter { it.first }.map { it.second }, all.filter { !it.first }.map { it.second })
  }

  private fun utcDay(at: Long) = Math.floorDiv(clampTime(at), DAY) * DAY

  private fun Sql.covers(account: AccountKey, rows: List<RowKey>): Map<RowKey, AssetDetails> =
    assetDetails(rows.distinct(), account).associateBy { it.ref.row }

  private fun Sql.holds(account: AccountKey) = long(HOLDS, account.userId, account.local) == 1L

  private fun Row.user(from: Int) = CollectionUser(id(from), text(from + 1), text(from + 2), text(from + 3), boolean(from + 4), long(from + 5))

  internal companion object {
    private const val DAY = 86_400_000L
    private const val COVERS = 500

    /** [RemoteId]s as one parameter, which is not bound by SQLite's number of them. Read with `unhex(value)` of `json_each`. */
    fun idList(ids: Collection<RemoteId>): String = ids.joinToString("\",\"", "[\"", "\"]") { it.toString().replace("-", "") }

    fun albumOrder(wire: String) = if (wire == "asc") AlbumOrder.OldestFirst else AlbumOrder.NewestFirst
  }
}

private const val HOLDS = "SELECT count(*) FROM sync_state s JOIN account a ON a.id = s.account WHERE a.user_id = ?1 AND a.local = ?2"

private const val USER = "u.id, u.name, u.email, u.avatar_color, u.has_profile_image, u.profile_changed_at"

/** The chosen cover where it may be shown, or else the newest of the album's photos. */
private fun cover(chosen: String, members: String, album: String) = """coalesce(
    (SELECT r.row_key FROM remote_asset r WHERE r.id = $chosen AND $SHOWN),
    (
      SELECT r.row_key FROM $members m CROSS JOIN remote_asset r ON r.id = m.asset_id WHERE m.album_id = $album AND $SHOWN
      ORDER BY r.group_day DESC, r.created_at DESC, r.row_key DESC LIMIT 1
    )
  )"""

// One that nobody is known to own is shown all the same: its rows have just not all arrived.
private val ALBUMS = """
SELECT a.id, a.name, a.description, a.created_at, a.updated_at, a.is_activity_enabled, a.asset_order, $USER, o.user_id, me.role,
  EXISTS (SELECT 1 FROM remote_album_user other WHERE other.album_id = a.id AND other.role <> 'owner'),
  coalesce(p.n, 0), p.first, p.last, ${cover("a.thumbnail_asset_id", "remote_album_asset", "a.id")}, a.is_pinned
FROM remote_album a
LEFT JOIN remote_album_user o ON o.album_id = a.id AND o.user_id = (
  SELECT user_id FROM remote_album_user one WHERE one.album_id = a.id AND one.role = 'owner' ORDER BY user_id = ?1 DESC, user_id LIMIT 1
)
LEFT JOIN user u ON u.id = o.user_id
LEFT JOIN remote_album_user me ON me.album_id = a.id AND me.user_id = ?1
LEFT JOIN (
  SELECT l.album_id, count(*) AS n, min(r.local_date_time) AS first, max(r.local_date_time) AS last
  FROM remote_album_asset l CROSS JOIN remote_asset r ON r.id = l.asset_id WHERE $SHOWN AND (?2 IS NULL OR l.album_id = ?2) GROUP BY l.album_id
) p ON p.album_id = a.id
WHERE ?2 IS NULL OR a.id = ?2
ORDER BY a.updated_at DESC, a.id"""

private const val ALBUM_MEMBERS = "SELECT $USER, m.role FROM remote_album_user m JOIN user u ON u.id = m.user_id WHERE m.album_id = ?1"

private const val ALBUM_ROWS = """
SELECT r.row_key FROM remote_album_asset a CROSS JOIN remote_asset r ON r.id = a.asset_id WHERE a.album_id = ?1
UNION
SELECT r.row_key FROM shared_space_album_asset a CROSS JOIN remote_asset r ON r.id = a.asset_id WHERE a.album_id = ?1"""

private const val SPACE_MEMBERS =
  "SELECT m.space_id, $USER, m.role, m.joined_at, m.show_in_timeline FROM shared_space_member m JOIN user u ON u.id = m.user_id WHERE ?1 IS NULL OR m.space_id = ?1"

private const val SPACES = """
SELECT s.id, s.name, s.description, s.color, s.created_by_id, s.thumbnail_crop_y, s.face_recognition_enabled, s.pets_enabled, s.last_activity_at,
  s.created_at, s.updated_at,
  (SELECT count(*) FROM shared_space_album_link l JOIN shared_space_album a ON a.id = l.album_id WHERE l.space_id = s.id),
  (SELECT r.row_key FROM remote_asset r WHERE r.id = s.thumbnail_asset_id AND $SHOWN), me.role, coalesce(me.show_in_timeline, 1)
FROM shared_space s
LEFT JOIN shared_space_member me ON me.space_id = s.id AND me.user_id = ?1
WHERE (?2 IS NULL OR s.id = ?2) AND (s.created_by_id = ?1 OR me.user_id IS NOT NULL)
ORDER BY s.name COLLATE NOCASE, s.id"""

/** How many the space's page shows, and the newest four pictures of them. */
private const val SPACE_PHOTOS = """
WITH $SPACE_PATH,
shown AS MATERIALIZED (SELECT r.row_key, r.group_day, r.created_at, r.type = 'image' AND r.thumb_hash IS NOT NULL AS is_picture $SPACE_SHOWN)
SELECT (SELECT count(*) FROM shown), (SELECT group_concat(row_key) FROM (
  SELECT row_key FROM shown WHERE is_picture ORDER BY group_day DESC, created_at DESC, row_key DESC LIMIT 4
))"""

private val SPACE_ALBUMS = """
SELECT a.id, a.name, a.description, l.show_in_timeline,
  EXISTS (SELECT 1 FROM shared_space_album_hidden h WHERE h.space_id = l.space_id AND h.album_id = l.album_id AND h.user_id = ?1),
  l.folder_id, count(r.row_key), min(r.local_date_time), max(r.local_date_time), l.created_at, a.updated_at, a.created_at,
  ${cover("a.thumbnail_asset_id", "shared_space_album_asset", "a.id")}, a.asset_order,
  (SELECT me.role FROM remote_album_user me WHERE me.album_id = a.id AND me.user_id = ?1)
FROM shared_space_album_link l
JOIN shared_space_album a ON a.id = l.album_id
LEFT JOIN shared_space_album_asset m ON m.album_id = l.album_id
LEFT JOIN remote_asset r ON r.id = m.asset_id AND $SHOWN
WHERE l.space_id = ?2
GROUP BY a.id
ORDER BY a.name COLLATE NOCASE, a.id"""

// Whether the viewer is the one who shares, and the other one.
private const val PARTNERS = """
SELECT p.shared_by_id = ?1, p.in_timeline, $USER FROM partner p
JOIN user u ON u.id = CASE WHEN p.shared_by_id = ?1 THEN p.shared_with_id ELSE p.shared_by_id END
WHERE ?1 IN (p.shared_by_id, p.shared_with_id) AND u.id <> ?1"""

// The columns beside max() are of the row that has it.
private const val PLACES = """
SELECT e.city, r.row_key, max(r.created_at), e.latitude, e.longitude, e.country FROM remote_exif e CROSS JOIN remote_asset r ON r.id = e.asset_id
WHERE e.city IS NOT NULL AND r.owner_id = ?1 AND $IN_TIMELINE
GROUP BY e.city"""

// As many as the page of the place shows.
private const val CITY_PHOTOS = """
SELECT e.city, count(*) FROM remote_exif e CROSS JOIN remote_asset r ON r.id = e.asset_id
WHERE e.city IS NOT NULL AND $IN_TIMELINE AND $VISIBLE_TO_VIEWER
GROUP BY e.city"""

private const val MARKER = "r.row_key, e.latitude, e.longitude, r.owner_id = ?1, e.city, e.country"

// A server may say anything.
private const val MARKED = """
WHERE e.latitude BETWEEN -90 AND 90 AND e.longitude BETWEEN -180 AND 180 AND $ON_MAP
ORDER BY r.created_at DESC, r.row_key DESC"""

internal const val MARKERS_BY_PLACE = "SELECT $MARKER $PHOTOS_BY_PLACE $MARKED"
internal const val MARKERS_BY_PHOTO = "SELECT $MARKER $PLACES_BY_PHOTO $MARKED"

/** Growing arrays: there may be as many as photos. */
private class MarkerBuilder {
  var size = 0
    private set
  private var rows = LongArray(1024)
  private var latitudes = DoubleArray(rows.size)
  private var longitudes = DoubleArray(rows.size)
  private var own = BooleanArray(rows.size)
  private var cities = arrayOfNulls<String>(rows.size)
  private var countries = arrayOfNulls<String>(rows.size)

  /** Each name once, however many photos were taken there. */
  private val names = HashMap<String, String>()

  fun add(row: Long, latitude: Double, longitude: Double, isOwn: Boolean, city: String?, country: String?) {
    if (size == rows.size) {
      rows = rows.copyOf(size * 2)
      latitudes = latitudes.copyOf(size * 2)
      longitudes = longitudes.copyOf(size * 2)
      own = own.copyOf(size * 2)
      cities = cities.copyOf(size * 2)
      countries = countries.copyOf(size * 2)
    }
    rows[size] = row
    latitudes[size] = latitude
    longitudes[size] = longitude
    cities[size] = city?.let { names.getOrPut(it) { it } }
    countries[size] = country?.let { names.getOrPut(it) { it } }
    own[size++] = isOwn
  }

  fun build() = MapMarkers(
    size, rows.copyOf(size), latitudes.copyOf(size), longitudes.copyOf(size), own.copyOf(size), cities.copyOf(size), countries.copyOf(size),
  )
}

private const val PERSON_COLUMNS = "p.id, p.name, p.birth_date, p.updated_at, p.is_favorite"

private const val PEOPLE = """
SELECT $PERSON_COLUMNS, count(DISTINCT f.asset_id)
FROM person p CROSS JOIN asset_face f ON f.person_id = p.id CROSS JOIN remote_asset r ON r.id = f.asset_id
WHERE p.owner_id = ?1 AND p.is_hidden = 0 AND f.is_visible = 1 AND f.deleted_at IS NULL AND r.deleted_at IS NULL AND r.visibility = 'timeline'
GROUP BY p.id HAVING count(*) >= ?2 OR trim(p.name) <> ''"""

private const val PERSON = "SELECT $PERSON_COLUMNS FROM person p WHERE p.owner_id = ?1 AND p.id = ?2"

/**
 * Who the viewer's person `p` is in the spaces on their timeline, by the identity both are of (`hydrateAccessiblePeople`): nobody
 * hidden there, and nobody without a face that is shown.
 */
private const val SPACE_PROFILES = """
FROM person_identity pi CROSS JOIN shared_space_member m ON m.user_id = p.owner_id AND m.show_in_timeline = 1
CROSS JOIN shared_space_person sp ON sp.space_id = m.space_id AND sp.identity_id = pi.identity_id AND sp.is_hidden = 0
LEFT JOIN shared_space_person_alias a ON a.person_id = sp.id AND a.user_id = m.user_id
WHERE pi.person_id = p.id AND EXISTS (
  SELECT 1 FROM shared_space_person_face l CROSS JOIN asset_face f ON f.id = l.asset_face_id
  WHERE l.person_id = sp.id AND f.is_visible = 1 AND f.deleted_at IS NULL
)"""

// A name or a birthday given in a space stays there, so a person without one of their own takes it from the space, as the server
// answers (#1444). The viewer's own comes first, then their alias, then the space's name.
private const val PEOPLE_ON = """
SELECT id, name, birth_date, updated_at, is_favorite FROM (
  SELECT p.id AS id,
    CASE WHEN trim(p.name) <> '' THEN p.name ELSE coalesce((
      SELECT CASE WHEN trim(a.alias) <> '' THEN a.alias ELSE sp.name END AS given $SPACE_PROFILES AND (trim(a.alias) <> '' OR trim(sp.name) <> '')
      ORDER BY coalesce(trim(a.alias), '') = '', lower(given), sp.updated_at DESC, sp.id LIMIT 1
    ), p.name) END AS name,
    coalesce(p.birth_date, (
      SELECT sp.birth_date $SPACE_PROFILES AND sp.birth_date IS NOT NULL ORDER BY sp.updated_at DESC, sp.id LIMIT 1
    )) AS birth_date,
    p.updated_at AS updated_at, p.is_favorite AS is_favorite
  FROM person p WHERE p.owner_id = ?1 AND p.is_hidden = 0
  AND p.id IN (SELECT f.person_id FROM asset_face f WHERE f.asset_id = ?2 AND f.is_visible = 1 AND f.deleted_at IS NULL)
) ORDER BY name = '', name COLLATE NOCASE, id"""

/** Of the viewer's own people, their faces, which spaces' people they see, and those people as synced. */
private val PEOPLE_TABLES = setOf(
  "person", "asset_face", "shared_space", "shared_space_member", "shared_space_person", "shared_space_person_face",
  "shared_space_person_alias", "face_identity_favorite", "person_identity",
)

private const val SPACE_PEOPLE_SYNCED = "SELECT space_people FROM sync_state"

// The viewer's favorite of an identity: their own person linked to it says so, else a favorite of the identity itself
// (identity-favorite.ts). A photo is in the space by the three ways its timeline has (SPACE_PATH).
private val SPACE_PEOPLE = """
SELECT sp.id, coalesce(a.alias, sp.name), sp.birth_date, sp.updated_at,
  coalesce(
    (SELECT p.is_favorite FROM person_identity pi CROSS JOIN person p ON p.id = pi.person_id WHERE pi.identity_id = sp.identity_id AND p.owner_id = ?1 LIMIT 1),
    EXISTS (SELECT 1 FROM face_identity_favorite fav WHERE fav.identity_id = sp.identity_id)
  ),
  sp.asset_count, sp.type = 'pet'
FROM shared_space_person sp LEFT JOIN shared_space_person_alias a ON a.person_id = sp.id AND a.user_id = ?1
WHERE sp.space_id = ?2 AND sp.is_hidden = 0
AND (sp.type <> 'pet' OR (SELECT s.pets_enabled FROM shared_space s WHERE s.id = ?2) = 1)
AND (sp.name <> '' OR sp.asset_count >= ?3)
AND EXISTS (
  SELECT 1 FROM shared_space_person_face l CROSS JOIN asset_face f ON f.id = l.asset_face_id CROSS JOIN remote_asset r ON r.id = f.asset_id
  WHERE l.person_id = sp.id AND f.is_visible = 1 AND f.deleted_at IS NULL AND $SHOWN AND (
    EXISTS (SELECT 1 FROM shared_space_asset sa WHERE sa.space_id = ?2 AND sa.asset_id = r.id)
    OR EXISTS (SELECT 1 FROM shared_space_library sl WHERE sl.space_id = ?2 AND sl.library_id = r.library_id)
    OR EXISTS (
      SELECT 1 FROM shared_space_album_asset aa CROSS JOIN shared_space_album_link k ON k.album_id = aa.album_id
      WHERE aa.asset_id = r.id AND k.space_id = ?2 AND k.show_in_timeline = 1
    )
  )
)"""

private const val FOLDERS = "SELECT id, parent_id, name FROM shared_space_album_folder WHERE space_id = ?1 ORDER BY name COLLATE NOCASE, id"

// The three ways into a space, hidden ones too, of the spaces the viewer may remove from.
private const val REMOVABLE = """
WITH selected (asset_id) AS (SELECT unhex(value) FROM json_each(?2)),
path (space_id, asset_id) AS (
  SELECT sa.space_id, sa.asset_id FROM selected s CROSS JOIN shared_space_asset sa ON sa.asset_id = s.asset_id
  UNION
  SELECT l.space_id, aa.asset_id FROM selected s CROSS JOIN shared_space_album_asset aa ON aa.asset_id = s.asset_id
  CROSS JOIN shared_space_album_link l ON l.album_id = aa.album_id
  UNION
  SELECT sl.space_id, r.id FROM selected s CROSS JOIN remote_asset r ON r.id = s.asset_id CROSS JOIN shared_space_library sl ON sl.library_id = r.library_id
)
SELECT s.id, s.name, s.color, p.asset_id FROM path p JOIN shared_space s ON s.id = p.space_id
WHERE s.created_by_id = ?1 OR EXISTS (
  SELECT 1 FROM shared_space_member m WHERE m.space_id = s.id AND m.user_id = ?1 AND m.role IN ('owner', 'editor')
)
ORDER BY p.asset_id"""

// As the server's own lookup, which does not look into linked albums.
private const val SPACE_OF = """
SELECT space_id FROM (
  SELECT sa.space_id, 0 AS way FROM shared_space_asset sa JOIN remote_asset r ON r.id = sa.asset_id WHERE r.id = ?2 AND r.deleted_at IS NULL
  UNION ALL
  SELECT sl.space_id, 1 FROM remote_asset r JOIN shared_space_library sl ON sl.library_id = r.library_id WHERE r.id = ?2 AND r.deleted_at IS NULL
) p JOIN shared_space_member m USING (space_id) WHERE m.user_id = ?1 ORDER BY way, space_id LIMIT 1"""

// Of a photo that is shown already: its facts and its owner's name.
private const val PHOTO = """
SELECT r.owner_id, u.name, e.asset_id, e.date_time_original, e.time_zone, e.description, e.rating, e.make, e.model, e.lens, e.f_number, e.focal_length,
  e.iso, e.exposure_time, e.file_size, e.latitude, e.longitude, e.city, e.state, e.country
FROM remote_asset r LEFT JOIN user u ON u.id = r.owner_id LEFT JOIN remote_exif e ON e.asset_id = r.id WHERE r.id = ?1"""

// Shown where the photo may be: never a locked one's, whatever list asks.
private const val PHOTO_TEXT = """
SELECT o.recognized_text, o.x1, o.y1, o.x2, o.y2, o.x3, o.y3, o.x4, o.y4 FROM asset_ocr o CROSS JOIN remote_asset r ON r.id = o.asset_id
WHERE o.asset_id = ?1 AND o.is_visible = 1 AND r.visibility <> 'locked' ORDER BY o.rowid"""

private const val ALBUMS_WITH = "SELECT album_id FROM remote_album_asset WHERE asset_id = ?1"

// The three ways into the viewer's spaces, as the space badge counts them.
private const val SPACES_WITH = """
SELECT s.id FROM shared_space s JOIN shared_space_member m ON m.space_id = s.id AND m.user_id = ?1
WHERE s.id IN (
  SELECT sa.space_id FROM shared_space_asset sa WHERE sa.asset_id = ?2
  UNION
  SELECT l.space_id FROM shared_space_album_asset aa JOIN shared_space_album_link l ON l.album_id = aa.album_id WHERE aa.asset_id = ?2
  UNION
  SELECT sl.space_id FROM remote_asset r JOIN shared_space_library sl ON sl.library_id = r.library_id WHERE r.id = ?2
)"""

private val ALBUM_STATEMENTS = listOf(ALBUMS, HOLDS)
private val SPACE_STATEMENTS = listOf(SPACES, SPACE_MEMBERS, SPACE_PHOTOS, HOLDS)
private val PHOTO_INFO_STATEMENTS = listOf(PHOTO, ALBUMS_WITH, SPACES_WITH) + ALBUM_STATEMENTS + SPACE_STATEMENTS
