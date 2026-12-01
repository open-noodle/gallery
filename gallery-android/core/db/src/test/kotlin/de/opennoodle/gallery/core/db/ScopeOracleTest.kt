package de.opennoodle.gallery.core.db

import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.model.RemoteId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.SplittableRandom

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
  ) {
    private val byId = assets.associateBy { it.id }
    private fun shown(a: Asset) = !a.deleted && a.visibility in setOf("timeline", "archive")
    private fun inTimeline(a: Asset) = !a.deleted && a.visibility == "timeline"
    private fun mine(a: Asset) = a.owner == viewer

    private fun visible(a: Asset) = mine(a) || partners[a.owner] == true ||
      memberships.any { (space, shows) ->
        shows && ((space to a.id) in spaceAssets || a.library != null && (space to a.library) in spaceLibraries ||
          links.any { (link, flag) -> flag && link.first == space && (link.second to a.id) in linkedAssets })
      }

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
      is TimelineScope.RemoteAssets -> assets.filter { shown(it) && it.id in scope.assets }
      else -> error("$scope")
    }.sortedWith(compareByDescending<Asset> { it.day }.thenByDescending { it.created }.thenByDescending { it.row }).map { it.name }
  }

  private suspend fun World.random(seed: Long) {
    val random = SplittableRandom(seed)
    fun chance(percent: Int) = random.nextInt(100) < percent
    fun <T> List<T>.any() = this[random.nextInt(size)]
    val owners = listOf(viewer, viewer, "partner", "shy", "peer")
    partner("partner")
    partner("shy", inTimeline = false)
    for (album in 0 until 3) remoteAlbum("album $album")
    for (space in 0 until 3) {
      if (chance(75)) member("space $space", shown = chance(60))
      if (chance(40)) linkLibrary("space $space", "library ${random.nextInt(2)}")
      for (album in 0 until 3) if (chance(50)) {
        linkAlbum("space $space", "linked $album", shown = chance(60))
        if (chance(40)) hide("space $space", "linked $album")
      }
    }
    for (i in 0 until 40) {
      val name = "asset $i"
      asset(
        name, owner = owners.any(), at = "2024-01-0${1 + random.nextInt(3)}T12:00:0${random.nextInt(2)}Z", type = if (chance(40)) "video" else "image",
        visibility = if (chance(70)) "timeline" else listOf("archive", "hidden", "locked").any(), deleted = chance(15),
        stack = if (chance(40)) "stack ${random.nextInt(4)}" else null, library = if (chance(25)) "library ${random.nextInt(2)}" else null,
        favorite = chance(50),
      )
      if (chance(35)) inSpace("space ${random.nextInt(3)}", name)
      if (chance(35)) inAlbum("linked ${random.nextInt(3)}", name)
      if (chance(50)) remoteAlbum("album ${random.nextInt(3)}", name)
      if (chance(50)) city(name, listOf("Berlin", "Paris").any())
      if (chance(50)) face("person ${random.nextInt(2)}", name)
    }
    for (i in 0 until 4) if (chance(80)) stack("stack $i", cover = if (chance(80)) "asset ${random.nextInt(40)}" else "never synced", owner = listOf(viewer, viewer, "peer").any())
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
    )
  }

  @Test
  fun `every timeline shows what its rules say, in order, each photo once`() {
    val sizes = HashMap<String, Int>()
    for (seed in 1L..80L) world {
      random(seed)
      val model = model()
      val scopes = listOf(
        TimelineScope.Favorites, TimelineScope.Archive, TimelineScope.Trash, TimelineScope.Videos, TimelineScope.RecentlyTaken,
        TimelineScope.Partner(id("partner")), TimelineScope.Album(id("album 1")), TimelineScope.SpaceAlbum(id("space 0"), id("linked 1")),
        TimelineScope.Space(id("space 0")), TimelineScope.Space(id("space 1")), TimelineScope.Person(id("person 0")),
        TimelineScope.Place("Berlin"), TimelineScope.RemoteAssets(List(15) { id("asset $it") }),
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
    assertEquals(12, sizes.size)
  }

  private fun sections(index: IndexSnapshot) = (0 until index.size).filter { it == 0 || index.days[it] != index.days[it - 1] }
}
