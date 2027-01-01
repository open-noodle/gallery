package de.opennoodle.gallery.core.db

import de.opennoodle.gallery.core.api.AssetVisibility
import de.opennoodle.gallery.core.model.GeoBounds
import de.opennoodle.gallery.core.api.MapFilter
import de.opennoodle.gallery.core.api.TimelineScope
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.Modifier

/**
 * A locked photo is displayed by one thing alone. Every way a photo can come out of the database is listed here: a new
 * timeline, a new query of a list or a new place that reads photos fails until somebody has looked at it.
 */
class LockedRuleTest {
  private fun World.scopes(): Map<Class<*>, TimelineScope> = listOf(
    TimelineScope.Main(), TimelineScope.Favorites, TimelineScope.Archive, TimelineScope.Trash, TimelineScope.Videos,
    TimelineScope.RecentlyAdded, TimelineScope.RecentlyTaken, TimelineScope.Album(id("album 0")), TimelineScope.Space(id("space 0")),
    TimelineScope.SpaceAlbum(id("space 0"), id("linked 0")), TimelineScope.Person(id("person 0")), TimelineScope.Place("Berlin"),
    TimelineScope.Partner(id("partner")), TimelineScope.DeviceAlbum("external_primary", "camera"),
    TimelineScope.Map(GeoBounds.World, MapFilter(archived = true, partners = true)),
    TimelineScope.RemoteAssets(List(40) { id("asset $it") }), TimelineScope.Locked,
  ).associateBy { it.javaClass }

  @Test
  fun `every timeline there is is in this test`() = world {
    // What a search or a memory shows is not here, and comes from its own provider.
    assertEquals(TimelineScope::class.java.permittedSubclasses.toSet() - TimelineScope.Other::class.java, scopes().keys)
  }

  @Test
  fun `locked photos are in the locked folder, and in nothing else, on whatever path`() = world {
    var shown = 0
    for (seed in 0L until 30L) {
      everyPath(seed)
      asset("always", visibility = "locked")
      taken("always", 10.0, 10.0, "Berlin")
      album("camera", camera = true)
      // The phone has each of them too.
      for (i in 0 until 40) file("copy $i", "camera", checksum = "bytes of asset $i")
      val locked = db.read { query("SELECT row_key, owner_id, deleted_at IS NULL FROM remote_asset WHERE visibility = 'locked'") { Triple(it.long(0), it.id(1), it.boolean(2)) } }
      val keys = locked.map { it.first }.toSet()
      assertTrue(keys.isNotEmpty())
      for ((_, scope) in scopes()) {
        val index = index(scope)
        val rows = List(index.size, index::key)
        if (scope == TimelineScope.Locked) {
          val mine = locked.filter { it.second == session.account.userId && it.third }.map { it.first }.toSet()
          assertEquals("the viewer's own, and all of them", mine, rows.map { it.low }.toSet())
          assertEquals(mine.size, rows.size)
          shown += mine.size
          continue
        }
        assertEquals("$seed $scope", emptyList<Long>(), rows.map { it.low }.filter { it in keys })
        val details = db.read { assetDetails(rows, session.account, deviceFirst = scope is TimelineScope.DeviceAlbum) }
        assertEquals("$seed $scope", 0, details.count { it.visibility == AssetVisibility.Locked })
        // A file of the phone's says nothing of the server's photo behind the PIN.
        val named = details.mapNotNull { it.ref.remote }
        assertEquals("$seed $scope", emptyList<Any>(), named.filter { id -> db.read { single("SELECT visibility FROM remote_asset WHERE id = ?1", id) { it.text(0) } } == "locked" })
      }
    }
    assertTrue(shown > 0)
  }

  @Test
  fun `places and markers of a map leave them out`() = world {
    for (seed in 0L until 20L) {
      everyPath(seed)
      asset("always", visibility = "locked")
      taken("always", 10.0, 10.0, "Berlin")
      val locked = db.read { query("SELECT row_key FROM remote_asset WHERE visibility = 'locked'") { it.long(0) } }.toSet()
      val read = DatabaseCollections(db)
      val places = read.places(session.account).first()
      assertTrue(places.none { it.cover.ref.row.low in locked || it.cover.visibility == AssetVisibility.Locked })
      val markers = read.markers(session.account, MapFilter(archived = true, partners = true)) { 0L }.first()
      assertEquals("$seed", emptyList<Long>(), (0 until markers.size).map { markers.row(it).low }.filter { it in locked })
    }
  }

  @Test
  fun `the timelines find something, or they would prove nothing`() = world {
    val found = HashMap<Class<*>, Int>()
    for (seed in 0L until 30L) {
      everyPath(seed)
      album("camera", camera = true)
      file("copy", "camera")
      for ((kind, scope) in scopes()) found.merge(kind, index(scope).size, Int::plus)
    }
    assertEquals(emptyList<Class<*>>(), found.filterValues { it == 0 }.keys.toList())
  }

  @Test
  fun `details are of the locked folder's own photos, asked for there, and of nothing else anywhere`() = world {
    album("camera", camera = true)
    asset("mine", visibility = "locked")
    asset("theirs", owner = "partner", visibility = "locked")
    asset("gone", visibility = "locked", deleted = true)
    asset("open")
    file("copy", "camera", checksum = "bytes of mine")
    val rows = listOf("mine", "theirs", "gone", "open").map { name -> db.read { single("SELECT row_key FROM remote_asset WHERE id = ?1", id(name)) { de.opennoodle.gallery.core.model.RowKey(0, it.long(0)) } }!! }
    val inside = db.read { lockedDetails(rows, session.account) }
    assertEquals(listOf(id("mine")), inside.map { it.ref.remote })
    assertTrue("with the phone's copy, if there is one", inside.single().ref.device != null)
    assertEquals(listOf(id("open")), db.read { assetDetails(rows, session.account) }.map { it.ref.remote })
  }

  @Test
  fun `every list of albums, spaces and people has been looked at`() {
    val public = DatabaseCollections::class.java.declaredMethods.filter { Modifier.isPublic(it.modifiers) && !it.isSynthetic && '$' !in it.name }.map { it.name }.toSet()
    assertEquals(
      setOf(
        // Covers and counts, in DatabaseCollectionsTest's `nothing locked is in any of it`.
        "albums", "album", "spaces", "space", "spaceAlbums",
        // Places and markers: photos of the timeline, and of the archive where asked (`places and markers of a map leave them out`).
        "places", "markers",
        // Memories: their photos are of the timeline, through assetDetails, which leaves locked ones out.
        "lane", "memories", "memory", "memoryPhotos", "memoryPhotosNow", "memoriesChangedSince",
        // Of photos that are shown already: the folder's own are asked for through its timeline.
        "details", "locationOf",
        // Row keys of an album's members, which only mark photos a picker shows already.
        "rowsOfAlbum",
        // Names, for a photo that is shown already.
        "albumsWith", "removableSpaces", "spaceOf", "spacesOf", "peopleOn",
        // The details of a photo that is shown already: the locked folder shows its own.
        "photoInfo",
        // The text the server read in a photo that is shown already: none of a locked one (DatabasePhotoTextTest).
        "photoText",
        // People: no photo, and only faces of the timeline count (DatabasePeopleTest).
        "people", "person", "peopleChangedSince",
        // A space's people: no photo, and only faces on photos of its timeline or archive count (DatabaseSpacePeopleTest).
        "spacePeople",
        "partners",
      ),
      public,
    )
  }

  private enum class Reads {
    /** Photos a screen shows, none of them locked. */
    Shows,

    /** The locked folder. */
    Locked,

    /** Whether the server has the bytes of a file, or what must not be kept: locked photos count, and none is shown. */
    Matches,

    /** What sync and mutations write, or keep in step. */
    Keeps,

    /** An id or a name of something else, for a photo that is shown already. */
    About,
  }

  private val reviewed = mapOf(
    // `locked` rows are left out by assetDetails, and are all that lockedDetails keeps.
    Reads.Shows to setOf(
      "AssetRows.SERVER_ROWS", "AssetRows.FILES_FIRST", "DatabaseCollections.ALBUMS", "DatabaseCollections.PEOPLE", "DatabaseCollections.SPACE_PEOPLE", "DatabaseCollections.SPACES",
      "DatabaseCollections.SPACE_ALBUMS", "DatabaseCollections.cover", "DatabaseTimelines.STACK", "DatabaseTimelines.rowOf", "DatabaseTimelines.linked", "ScopeTimelines.ALBUM", "ScopeTimelines.ARCHIVE",
      "ScopeTimelines.FAVORITES", "Marks.SERVER_MARKS", "ScopeTimelines.PHOTOS_BY_PLACE", "ScopeTimelines.PLACES_BY_PHOTO", "DatabaseCollections.PLACES", "DatabaseCollections.CITY_PHOTOS",
      "MemoryRows.COLUMNS", "MemoryRows.PHOTOS", "ScopeTimelines.NAMED", "ScopeTimelines.OWNED", "ScopeTimelines.PERSON", "ScopeTimelines.PLACE",
      "ScopeTimelines.RECENTLY_ADDED", "ScopeTimelines.SPACE_ALBUM", "ScopeTimelines.SPACE_PATH", "ScopeTimelines.SPACE_SHOWN", "ScopeTimelines.TRASH",
      "ScopeTimelines.VIDEOS", "ScopeTimelines.ownStacks", "Timeline.ALBUM_PATHS", "Timeline.ANY_PATHS", "Timeline.DIRECT_PATHS",
      "Timeline.LIBRARY_PATHS", "Timeline.REMOTE", "Timeline.DISPLAYED",
      // Troubleshooting: nothing of a locked photo, nor of its copy on the phone.
      "Inspection.REMOTE", "Inspection.checksum",
      // How many there are at most, or at all.
      "Timeline.out", "ServerDocuments.SYNCED_COUNTS", "ScopeTimelines.IS_MAP_FULL",
    ),
    Reads.Locked to setOf("ScopeTimelines.LOCKED"),
    Reads.Matches to setOf(
      "BackupQueries.COPY", "BackupQueries.COUNTS", "BackupQueries.DELETED_ON_SERVER", "BackupQueries.FILES", "BackupQueries.ON_SERVER", "BackupQueries.UNTRASHED_ON_SERVER", "BackupQueries.WAITING", "BackupQueries.WORK", "BackupQueries.syncedAsset",
      "DatabaseLockedPhotos.IS_LOCKED", "DatabaseLockedPhotos.ROWS", "FreeUpQueries.FREE_UP", "FreeUpQueries.MIRROR_TO_RESTORE", "FreeUpQueries.MIRROR_TO_TRASH",
      "ScopeTimelines.DEVICE_ALBUM", "Timeline.COPIES", "Timeline.STANDS_ALWAYS",
    ),
    Reads.Keeps to setOf(
      // Which tables memories are watched by; it reads nothing.
      "MemoryRows.SERVER_PHOTOS",
      "DeviceRows.REMEMBER", "DeviceRows.leaveServerPhoto", "Patches.before", "Patches.here", "Patches.patchUnstacked", "Patches.row", "Patches.state",
      "Patches.trashOf", "RemoteAssets.DEVICE_ROW", "RemoteAssets.IS_MOTION_PART", "RemoteAssets.REPLACED_ROW", "RemoteAssets.STORED", "RemoteAssets.isUnknownAsset", "RemoteAssets.row",
      "RemoteAssets.shown", "Removal.bytes", "Removal.deleteLibrary", "Removal.deleteUser", "Removal.ids",
    ),
    Reads.About to setOf(
      "DatabaseCollections.ALBUM_ROWS", "DatabaseCollections.REMOVABLE", "DatabaseCollections.SPACE_OF", "DatabaseCollections.PHOTO", "DatabaseCollections.SPACES_WITH",
      // Read only to leave out a locked photo's text (DatabasePhotoTextTest).
      "DatabaseCollections.PHOTO_TEXT",
    ),
  )

  /** `FROM remote_asset` and `JOIN remote_asset` of the sources, by file and what they are in. */
  private fun reads(): Set<String> {
    val found = sortedSetOf<String>()
    val folder = File("src/main/kotlin").also { check(it.isDirectory) { it.absolutePath } }
    for (file in folder.walk().filter { it.extension == "kt" }) {
      var inside = ""
      for (line in file.readLines()) {
        Regex("""\b(?:val|fun)\s+(?:[A-Za-z]+\.)?([A-Za-z_]+)""").find(line)?.takeIf { !line.trimStart().startsWith("*") && line.indexOf(it.value) < 60 }?.let { match ->
          val indent = line.length - line.trimStart().length
          if (indent <= 4) inside = match.groupValues[1]
        }
        if (Regex("""\b(?:FROM|JOIN|from|join) remote_asset\b""") in line.substringBefore("//")) found += "${file.nameWithoutExtension}.$inside"
      }
    }
    return found
  }

  @Test
  fun `every place that reads photos has been looked at`() =
    assertEquals(reviewed.values.flatten().sorted().joinToString("\n"), reads().joinToString("\n"))
}
