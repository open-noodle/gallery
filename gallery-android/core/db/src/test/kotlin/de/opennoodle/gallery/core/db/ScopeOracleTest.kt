package de.opennoodle.gallery.core.db

import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.api.MapFilter
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.model.GeoBounds
import de.opennoodle.gallery.core.model.GeoPoint
import de.opennoodle.gallery.core.model.RemoteId
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The rules of `shared_space_timeline.repository.dart` and `viewer_visibility.dart` said once more, over plain lists instead of
 * SQL, on many small random worlds. Where this app differs on purpose (trash and albums take timeline and archive only) the
 * model says so.
 */
class ScopeOracleTest {
  private data class Asset(
    val name: String, val id: RemoteId, val owner: RemoteId, val type: String, val visibility: String, val deleted: Boolean, val favorite: Boolean,
    val stack: RemoteId?, val library: RemoteId?, val day: Long, val created: Long, val row: Long,
  )

  private class Model(
    val viewer: RemoteId,
    val assets: List<Asset>,
    val partners: Map<RemoteId, Boolean>,
    /** Space to whether the viewer shows it. */
    val memberships: Map<RemoteId, Boolean>,
    val spaceAssets: Set<Pair<RemoteId, RemoteId>>,
    val spaceLibraries: Set<Pair<RemoteId, RemoteId>>,
    /** Space and album to the link's flag. */
    val links: Map<Pair<RemoteId, RemoteId>, Boolean>,
    val linkedAssets: Set<Pair<RemoteId, RemoteId>>,
    val hidden: Set<Pair<RemoteId, RemoteId>>,
    val albumAssets: Set<Pair<RemoteId, RemoteId>>,
    val stacks: Map<RemoteId, Pair<RemoteId, RemoteId>>,
    val people: Set<Pair<RemoteId, RemoteId>>,
    val cities: Map<RemoteId, String>,
    val taken: Map<RemoteId, GeoPoint>,
  ) {
    private val byId = assets.associateBy { it.id }
    private fun shown(a: Asset) = !a.deleted && a.visibility in setOf("timeline", "archive")
    private fun inTimeline(a: Asset) = !a.deleted && a.visibility == "timeline"
    private fun mine(a: Asset) = a.owner == viewer

    private fun visible(a: Asset) = mine(a) || partners[a.owner] == true || throughSpace(a)

    private fun throughSpace(a: Asset) =
      memberships.any { (space, shows) ->
        shows && ((space to a.id) in spaceAssets || a.library != null && (space to a.library) in spaceLibraries ||
          links.any { (link, flag) -> flag && link.first == space && (link.second to a.id) in linkedAssets })
      }

    private fun onMap(a: Asset, filter: MapFilter) = taken[a.id] != null && !a.deleted && (a.visibility == "timeline" || filter.archived && a.visibility == "archive") &&
      (!filter.onlyFavorites || a.favorite) && (mine(a) || filter.partners && partners[a.owner] == true || throughSpace(a)) &&
      (filter.from == null || a.created >= filter.from!!) && (filter.to == null || a.created <= filter.to!!)

    fun markers(filter: MapFilter) = assets.filter { onMap(it, filter) }.sortedWith(compareByDescending<Asset> { it.created }.thenByDescending { it.row }).map { it.name }

    private fun inAnySpace(a: Asset) = memberships.keys.any { space ->
      (space to a.id) in spaceAssets || a.library != null && (space to a.library) in spaceLibraries ||
        links.keys.any { it.first == space && it !in hidden && (it.second to a.id) in linkedAssets }
    }

    private fun collapsed(members: List<Asset>) = members.filter { a ->
      val stack = a.stack?.let { stacks[it] }
      stack == null || stack.first != viewer || members.filter { it.stack == a.stack }.sortedWith(
        compareByDescending<Asset> { it.id == stack.second }.thenBy { it.created }.thenBy { "${it.id}" },
      ).first() == a
    }

    private fun space(space: RemoteId) = assets.filter { a ->
      shown(a) && ((space to a.id) in spaceAssets || a.library != null && (space to a.library) in spaceLibraries ||
        links.any { (link, flag) -> flag && link.first == space && (link.second to a.id) in linkedAssets })
    }.filter { a ->
      val cover = a.stack?.let { stacks[it]?.second }
      a.stack == null || cover == null || cover !in byId || cover == a.id
    }

    fun of(scope: TimelineScope): List<String> = when (scope) {
      TimelineScope.Favorites -> assets.filter { shown(it) && it.favorite && (mine(it) || it.visibility == "timeline" && partners[it.owner] == true || inAnySpace(it)) }
      TimelineScope.Archive -> assets.filter { mine(it) && !it.deleted && it.visibility == "archive" }
      TimelineScope.Trash -> assets.filter { mine(it) && it.deleted && it.visibility in setOf("timeline", "archive") }
      TimelineScope.Videos -> assets.filter { inTimeline(it) && it.type == "video" && visible(it) }
      TimelineScope.RecentlyTaken -> assets.filter { inTimeline(it) && mine(it) }
      is TimelineScope.Partner -> assets.filter { inTimeline(it) && it.owner == scope.user }
      is TimelineScope.Album -> collapsed(assets.filter { shown(it) && (scope.album to it.id) in albumAssets })
      is TimelineScope.SpaceAlbum -> collapsed(assets.filter { shown(it) && (scope.album to it.id) in linkedAssets })
      is TimelineScope.Space -> space(scope.space)
      is TimelineScope.Person -> assets.filter { inTimeline(it) && (scope.person to it.id) in people && (mine(it) || it.owner in partners) }
      is TimelineScope.Place -> assets.filter { inTimeline(it) && cities[it.id] == scope.city && visible(it) }
      is TimelineScope.Map -> assets.filter { onMap(it, scope.filter) && taken.getValue(it.id) in scope.bounds }
      is TimelineScope.RemoteAssets -> assets.filter { shown(it) && it.id in scope.assets }
      else -> error("$scope")
    }.sortedWith(compareByDescending<Asset> { it.day }.thenByDescending { it.created }.thenByDescending { it.row }).map { it.name }
  }

  private suspend fun World.model() = db.read {
    fun pairs(sql: String) = query(sql) { it.id(0) to it.id(1) }.toSet()
    Model(
      id(viewer),
      query("SELECT id, owner_id, type, visibility, deleted_at, is_favorite, stack_id, library_id, group_day, created_at, row_key FROM remote_asset") {
        Asset(
          nameOf(it.id(0)), it.id(0), it.id(1), it.text(2), it.text(3), it.longOrNull(4) != null, it.boolean(5), it.idOrNull(6), it.idOrNull(7),
          it.long(8), it.long(9), it.long(10),
        )
      },
      query("SELECT shared_by_id, in_timeline FROM partner WHERE shared_with_id = ?1", id(viewer)) { it.id(0) to it.boolean(1) }.toMap(),
      query("SELECT space_id, show_in_timeline FROM shared_space_member WHERE user_id = ?1", id(viewer)) { it.id(0) to it.boolean(1) }.toMap(),
      pairs("SELECT space_id, asset_id FROM shared_space_asset"),
      pairs("SELECT space_id, library_id FROM shared_space_library"),
      query("SELECT space_id, album_id, show_in_timeline FROM shared_space_album_link") { (it.id(0) to it.id(1)) to it.boolean(2) }.toMap(),
      pairs("SELECT album_id, asset_id FROM shared_space_album_asset"),
      pairs("SELECT space_id, album_id FROM shared_space_album_hidden"),
      pairs("SELECT album_id, asset_id FROM remote_album_asset"),
      query("SELECT id, owner_id, primary_asset_id FROM stack") { it.id(0) to (it.id(1) to it.id(2)) }.toMap(),
      pairs("SELECT person_id, asset_id FROM asset_face"),
      query("SELECT asset_id, city FROM remote_exif") { it.id(0) to it.text(1) }.toMap(),
      query("SELECT asset_id, latitude, longitude FROM remote_exif WHERE latitude IS NOT NULL") { it.id(0) to GeoPoint(it.value(1) as Double, it.value(2) as Double) }.toMap(),
    )
  }

  @Test
  fun `every timeline shows what its rules say, in order, each photo once`() {
    val sizes = HashMap<String, Int>()
    for (seed in 1L..80L) world {
      everyPath(seed)
      val model = model()
      val scopes = listOf(
        TimelineScope.Favorites, TimelineScope.Archive, TimelineScope.Trash, TimelineScope.Videos, TimelineScope.RecentlyTaken,
        TimelineScope.Partner(id("partner")), TimelineScope.Album(id("album 1")), TimelineScope.SpaceAlbum(id("space 0"), id("linked 1")),
        TimelineScope.Space(id("space 0")), TimelineScope.Space(id("space 1")), TimelineScope.Person(id("person 0")),
        TimelineScope.Place("Berlin"), TimelineScope.RemoteAssets(List(15) { id("asset $it") }),
        TimelineScope.Map(GeoBounds.World), TimelineScope.Map(GeoBounds(-40.0, -90.0, 60.0, 90.0), MapFilter(partners = true)),
        TimelineScope.Map(GeoBounds(-90.0, 90.0, 90.0, -90.0), MapFilter(archived = true, from = World.millis("2024-01-02T00:00:00Z"))),
        TimelineScope.Map(GeoBounds.World, MapFilter(onlyFavorites = true, archived = true, partners = true, to = World.millis("2024-01-02T12:00:00Z"))),
      )
      for (scope in scopes) {
        val index = index(scope)
        assertEquals("seed $seed, $scope", model.of(scope), names(index))
        assertEquals("seed $seed, $scope", sections(index), index.sectionStarts.toList())
        sizes.merge(scope::class.simpleName!!, index.size, Int::plus)
      }
    }
    // A timeline that is always empty agrees with anything.
    for ((scope, size) in sizes) assertTrue("$scope $size", size >= 80)
    assertEquals(13, sizes.size)
  }

  @Test
  fun `a map marks what its timeline of the whole world shows, the newest first`() {
    var marked = 0
    for (seed in 100L..160L) world {
      everyPath(seed)
      val model = model()
      val read = DatabaseCollections(db)
      for (filter in listOf(MapFilter(), MapFilter(onlyFavorites = true), MapFilter(archived = true, partners = true), MapFilter(partners = true, to = World.millis("2024-01-02T12:00:00Z")))) {
        val markers = read.markers(session.account, filter) { World.millis(World.NOW) }.first()
        val names = names(List(markers.size) { markers.row(it).low })
        assertEquals("seed $seed, $filter", model.markers(filter), names)
        assertEquals(names.sorted(), model.of(TimelineScope.Map(GeoBounds.World, filter)).sorted())
        for (i in 0 until markers.size) {
          assertEquals(model.taken[id(names[i])], markers.point(i))
          assertEquals(model.assets.single { it.name == names[i] }.owner == model.viewer, markers.isOwn(i))
        }
        marked += markers.size
      }
    }
    assertTrue("$marked", marked > 500)
  }

  /** The two ways to read a map, each on its own, whichever the app would take: the same rows, columns and order. */
  @Test
  fun `a map read by photo is the map read by place`() {
    var rows = 0
    val world = listOf(-90.0, 90.0, -180.0, 180.0, null)
    val areas = listOf(world, listOf(-40.0, 60.0, -90.0, 90.0, null), listOf(-90.0, 90.0, 90.0, -90.0, null), world.dropLast(1) + "[\"Berlin\"]")
    for (seed in 200L..240L) world {
      everyPath(seed)
      for (favorites in listOf(false, true)) for (partners in listOf(false, true)) for (from in listOf(null, "2024-01-02T00:00:00Z")) for (to in listOf(null, "2024-01-02T12:00:00Z")) {
        val filter = MapFilter(favorites, partners = partners, from = from?.let(World::millis), to = to?.let(World::millis))
        val arguments = mapArguments(session.account, filter, World.millis(World.NOW))
        suspend fun read(sql: String, arguments: List<Any?>, columns: Int) = db.read { query(sql, *arguments.toTypedArray()) { row -> List(columns) { row.value(it) } } }
        val markers = read(MARKERS_BY_PLACE, arguments, 6)
        assertEquals("seed $seed, $filter", markers, read(MARKERS_BY_PHOTO, arguments, 6))
        for (area in areas) assertEquals("seed $seed, $filter, $area", read(MAP_BY_PLACE, arguments + area, 2), read(MAP_BY_PHOTO, arguments + area, 2))
        rows += markers.size
      }
    }
    assertTrue("$rows", rows > 1000)
  }

  private fun sections(index: IndexSnapshot) = (0 until index.size).filter { it == 0 || index.days[it] != index.days[it - 1] }
}
