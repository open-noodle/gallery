package de.opennoodle.gallery.core.db

import de.opennoodle.gallery.core.api.MapFilter
import de.opennoodle.gallery.core.api.TileFlags
import de.opennoodle.gallery.core.api.TimelineOrder
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.GeoBounds
import de.opennoodle.gallery.core.model.GeoPoint
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

/**
 * Case by case: mobile/test/medium/repositories/timeline_repository_test.dart,
 * mobile/test/infrastructure/repositories/timeline_repository_test.dart, mobile/test/gallery/stacks/album_stack_collapse_test.dart.
 */
class ScopeTimelineTest {
  private val day2 = "2024-01-02T12:00:00Z"
  private val day3 = "2024-01-03T12:00:00Z"
  private fun World.albumOf(name: String) = TimelineScope.Album(id(name))
  private fun World.space(name: String) = TimelineScope.Space(id(name))
  private fun World.spaceAlbum(name: String) = TimelineScope.SpaceAlbum(id("space"), id(name))
  private fun World.person(name: String) = TimelineScope.Person(id(name))
  private fun World.all() = listOf(
    TimelineScope.Main(), TimelineScope.Favorites, TimelineScope.Archive, TimelineScope.Trash, TimelineScope.Videos,
    TimelineScope.RecentlyAdded, TimelineScope.RecentlyTaken, albumOf("album"), space("space"), spaceAlbum("space album"),
    person("person"), TimelineScope.Place("Berlin"), TimelineScope.Partner(id("partner")), TimelineScope.Map(GeoBounds.World, MapFilter(archived = true, partners = true)),
    TimelineScope.RemoteAssets(listOf(id("locked"), id("trashed and locked"), id("theirs"))),
  )

  // Albums

  @Test
  fun `a photo with two device copies is in the album once, and says it is on the device`() = world {
    album("camera", camera = true)
    asset("photo")
    file("one", "camera", checksum = "bytes of photo")
    file("two", "camera", checksum = "bytes of photo")
    remoteAlbum("album", "photo")
    assertEquals(listOf("photo"), shows(albumOf("album")))
    assertEquals(TileFlags.ON_SERVER or TileFlags.ON_DEVICE, index(albumOf("album")).flags.single())
  }

  @Test
  fun `an album is ordered by day, then instant, in either direction`() = world {
    asset("shifted later", at = "2024-09-02T12:00:00Z", local = "2024-09-03T12:00:00Z")
    asset("shifted earlier", at = "2024-09-03T12:00:00Z", local = "2024-09-02T12:00:00Z")
    asset("later", at = "2024-09-04T14:00:00Z")
    asset("earlier", at = "2024-09-04T12:00:00Z")
    val members = arrayOf("shifted later", "shifted earlier", "later", "earlier")
    remoteAlbum("down", *members)
    remoteAlbum("up", *members, order = "asc")
    assertEquals(listOf("later", "earlier", "shifted later", "shifted earlier"), shows(albumOf("down")))
    assertEquals(listOf("shifted earlier", "shifted later", "earlier", "later"), shows(albumOf("up")))
    assertArrayEquals(intArrayOf(0, 1, 2), index(albumOf("up")).sectionStarts)
    assertArrayEquals(intArrayOf(0, 2, 3), index(albumOf("down")).sectionStarts)
    assertEquals(TimelineOrder.OldestFirst, index(albumOf("up")).order)
    remoteAlbum("up", order = "desc")
    assertEquals("the order is the album's, not the screen's", shows(albumOf("down")), shows(albumOf("up")))
  }

  @Test
  fun `an album that is gone is empty`() = world {
    asset("photo")
    db.write { upsert(RemoteTable.RemoteAlbumAsset, id("album"), id("photo")) }
    assertEquals(emptyList<String>(), shows(albumOf("album")))
  }

  @Test
  fun `trashed, hidden and locked photos of an album do not show, archived ones do`() = world {
    asset("archived", visibility = "archive")
    asset("hidden", visibility = "hidden")
    asset("locked", visibility = "locked")
    asset("trashed", deleted = true)
    remoteAlbum("album", "archived", "hidden", "locked", "trashed")
    assertEquals(listOf("archived"), shows(albumOf("album")))
  }

  /** A stack of three, the cover the latest, and one photo beside it. */
  private suspend fun World.stacked(owner: String = viewer) {
    asset("early", owner = owner, stack = "stack")
    asset("late", owner = owner, at = day2, stack = "stack")
    asset("cover", owner = owner, at = day3, stack = "stack")
    asset("loose", owner = owner, at = "2024-01-04T12:00:00Z")
    stack("stack", cover = "cover", owner = owner)
  }

  @Test
  fun `an album shows the cover of my stack when it has it`() = world {
    stacked()
    remoteAlbum("album", "cover", "early", "loose")
    assertEquals(listOf("loose", "cover"), shows(albumOf("album")))
  }

  @Test
  fun `and the earliest it has when it has not`() = world {
    stacked()
    remoteAlbum("album", "late", "early")
    assertEquals(listOf("early"), shows(albumOf("album")))
  }

  @Test
  fun `two of one instant are told apart by their id, as on the server`() = world {
    asset("a", stack = "stack")
    asset("b", stack = "stack")
    stack("stack", cover = "elsewhere")
    remoteAlbum("album", "a", "b")
    assertEquals(listOf(listOf("a", "b").minBy { "${id(it)}" }), shows(albumOf("album")))
  }

  @Test
  fun `a trashed, archived or locked cover`() = world {
    asset("cover", at = day3, stack = "stack", deleted = true)
    asset("early", stack = "stack")
    asset("late", at = day2, stack = "stack")
    stack("stack", cover = "cover")
    remoteAlbum("album", "cover", "early", "late")
    assertEquals("a trashed one is passed over", listOf("early"), shows(albumOf("album")))
    asset("cover", at = day3, stack = "stack", visibility = "locked")
    assertEquals("so is a locked one, which shows nowhere", listOf("early"), shows(albumOf("album")))
    asset("cover", at = day3, stack = "stack", visibility = "archive")
    assertEquals("an archived one shows", listOf("cover"), shows(albumOf("album")))
  }

  @Test
  fun `other people's stacks stay apart in an album`() = world {
    stacked(owner = "owner")
    remoteAlbum("album", "cover", "early")
    assertEquals(listOf("cover", "early"), shows(albumOf("album")))
    assertEquals(listOf("cover"), shows(albumOf("album"), AccountKey(id("owner"), "here")))
  }

  // Spaces

  @Test
  fun `a space album collapses the same way, by its own members`() = world {
    stacked()
    inAlbum("space album", "late", "early", "loose")
    remoteAlbum("space album", "cover")
    assertEquals(listOf("loose", "early"), shows(spaceAlbum("space album")))
  }

  @Test
  fun `a space album shows all it has, whatever the space shows of it`() = world {
    asset("theirs", owner = "peer")
    asset("archived", owner = "peer", visibility = "archive")
    asset("elsewhere", owner = "peer")
    member("space")
    linkAlbum("space", "space album", shown = false)
    inAlbum("space album", "theirs", "archived")
    assertEquals(setOf("theirs", "archived"), shows(spaceAlbum("space album")).toSet())
  }

  @Test
  fun `other people's stacks stay apart in a space album`() = world {
    stacked(owner = "peer")
    inAlbum("space album", "cover", "early", "late")
    assertEquals(listOf("cover", "late", "early"), shows(spaceAlbum("space album")))
  }

  @Test
  fun `an album's photos show in the space while its link says so`() = world {
    asset("theirs", owner = "peer")
    member("space")
    linkAlbum("space", "album")
    inAlbum("album", "theirs")
    assertEquals(listOf("theirs"), shows(space("space")))
    linkAlbum("space", "album", shown = false)
    assertEquals(emptyList<String>(), shows(space("space")))
    linkAlbum("space", "album", shown = true)
    hide("space", "album")
    assertEquals("a viewer's own hide is about the timeline", listOf("theirs"), shows(space("space")))
  }

  @Test
  fun `a photo on three paths shows once, and an album in two spaces in both`() = world {
    asset("theirs", owner = "peer", library = "library")
    member("space")
    inSpace("space", "theirs")
    linkLibrary("space", "library")
    linkAlbum("space", "album")
    linkAlbum("other", "album")
    inAlbum("album", "theirs")
    assertEquals(listOf("theirs"), shows(space("space")))
    assertEquals(listOf("theirs"), shows(space("other")))
    assertEquals(emptyList<String>(), shows(space("third")))
  }

  @Test
  fun `a space shows archived photos, and neither hidden nor locked nor trashed ones`() = world {
    for (visibility in listOf("archive", "hidden", "locked")) asset(visibility, owner = "peer", visibility = visibility)
    asset("trashed", owner = "peer", deleted = true)
    inSpace("space", "archive", "hidden", "locked", "trashed")
    assertEquals(listOf("archive"), shows(space("space")))
  }

  @Test
  fun `a space collapses everyone's stacks to their cover`() = world {
    stacked(owner = "peer")
    inSpace("space", "cover", "early", "late", "loose")
    assertEquals(listOf("loose", "cover"), shows(space("space")))
  }

  @Test
  fun `of a stack whose cover is here but not in the space nothing shows`() = world {
    stacked(owner = "peer")
    inSpace("space", "early", "late")
    assertEquals(emptyList<String>(), shows(space("space")))
  }

  @Test
  fun `a stack lies flat while its row or its cover is not here`() = world {
    asset("one", owner = "peer", at = day2, stack = "stack")
    asset("two", owner = "peer", stack = "stack")
    inSpace("space", "one", "two")
    assertEquals(listOf("one", "two"), shows(space("space")))
    stack("stack", cover = "never synced", owner = "peer")
    assertEquals(listOf("one", "two"), shows(space("space")))
  }

  // Favorites

  @Test
  fun `my favorites, timeline and archive`() = world {
    asset("mine", favorite = true, at = day2)
    asset("archived", favorite = true, visibility = "archive")
    asset("plain")
    asset("trashed", favorite = true, deleted = true)
    asset("hidden", favorite = true, visibility = "hidden")
    assertEquals(listOf("mine", "archived"), shows(TimelineScope.Favorites))
  }

  @Test
  fun `somebody else's favorite shows while I see the photo`() = world {
    asset("theirs", owner = "peer", favorite = true)
    assertEquals(emptyList<String>(), shows(TimelineScope.Favorites))
    inSpace("space", "theirs")
    assertEquals("not a member", emptyList<String>(), shows(TimelineScope.Favorites))
    member("space")
    assertEquals(listOf("theirs"), shows(TimelineScope.Favorites))
    member("space", shown = false)
    assertEquals("a space I hid from my timeline", listOf("theirs"), shows(TimelineScope.Favorites))
    member("second")
    inSpace("second", "theirs")
    assertEquals("once", listOf("theirs"), shows(TimelineScope.Favorites))
  }

  @Test
  fun `through a library or an album of a hidden space too, not through an album I hid`() = world {
    asset("scanned", owner = "peer", favorite = true, library = "library", at = day2)
    asset("in album", owner = "peer", favorite = true)
    member("space", shown = false)
    linkLibrary("space", "library")
    linkAlbum("space", "album", shown = false)
    inAlbum("album", "in album")
    assertEquals(listOf("scanned", "in album"), shows(TimelineScope.Favorites))
    hide("space", "album")
    assertEquals(listOf("scanned"), shows(TimelineScope.Favorites))
  }

  @Test
  fun `a partner's favorites show from their timeline, while they are in mine`() = world {
    asset("theirs", owner = "partner", favorite = true)
    asset("archived", owner = "partner", favorite = true, visibility = "archive")
    asset("shy's", owner = "shy", favorite = true)
    partner("partner")
    partner("shy", inTimeline = false)
    assertEquals(listOf("theirs"), shows(TimelineScope.Favorites))
    db.write { delete(RemoteTable.Partner, id("partner"), id(viewer)) }
    db.write { upsert(RemoteTable.Partner, id(viewer), id("partner"), true) }
    assertEquals("the other way round is nothing", emptyList<String>(), shows(TimelineScope.Favorites))
  }

  // Archive, trash, recently taken and added, partner

  @Test
  fun `archive and trash are mine alone`() = world {
    asset("archived", visibility = "archive")
    asset("trashed", deleted = true, at = day2)
    asset("trashed from the archive", deleted = true, visibility = "archive")
    asset("a live photo's video", deleted = true, visibility = "hidden")
    asset("theirs", owner = "peer", visibility = "archive")
    asset("theirs, trashed", owner = "peer", deleted = true)
    asset("plain")
    partner("peer")
    member("space")
    inSpace("space", "theirs")
    assertEquals(listOf("archived"), shows(TimelineScope.Archive))
    assertEquals(listOf("trashed", "trashed from the archive"), shows(TimelineScope.Trash))
  }

  @Test
  fun `the trash is by the day it was trashed, here, the last trashed first`() = world {
    asset("taken last, trashed first", at = "2024-03-01T12:00:00Z", deleted = true, deletedAt = "2024-05-01T08:00:00Z")
    asset("taken first, trashed last", at = "2024-01-01T12:00:00Z", deleted = true, deletedAt = "2024-05-03T10:00:00Z")
    asset("trashed after midnight", at = "2024-02-01T12:00:00Z", deleted = true, deletedAt = "2024-05-01T22:30:00Z")
    assertEquals(listOf("taken first, trashed last", "trashed after midnight", "taken last, trashed first"), shows(TimelineScope.Trash))
    val berlin = index(TimelineScope.Trash)
    val days = listOf("2024-05-03", "2024-05-02", "2024-05-01").map { LocalDate.parse(it).toEpochDay().toInt() }
    assertEquals(days, berlin.sectionStarts.map { berlin.days[it] })
    assertEquals(TimelineOrder.LastTrashedFirst, berlin.order)
    val utc = index(TimelineScope.Trash, zone = ZoneId.of("UTC"))
    assertEquals("after midnight in Berlin is the day before in UTC", listOf(0, 1), utc.sectionStarts.toList())
  }

  @Test
  fun `recently taken is my timeline, with stacks flat and nobody else's`() = world {
    stacked()
    asset("theirs", owner = "partner")
    asset("archived", visibility = "archive")
    partner("partner")
    assertEquals(listOf("loose", "cover", "late", "early"), shows(TimelineScope.RecentlyTaken))
    assertEquals(listOf("theirs"), shows(TimelineScope.Partner(id("partner"))))
  }

  @Test
  fun `recently added is by the day of the upload, here`() = world {
    suspend fun added(name: String, at: String?, visibility: String = "timeline", owner: String = viewer) = db.write {
      upsertAssets(
        listOf(
          RemoteAssetRow(
            id(name), id(owner), World.sha1(name), name, "image", visibility, World.millis(day2), 0, at?.let(World::millis), World.millis(day2),
          ),
        ),
        id(viewer), 0, zone,
      )
    }
    added("before midnight", "2024-05-01T21:59:59Z")
    added("after midnight", "2024-05-01T22:00:00Z")
    added("archived", "2024-04-01T10:00:00Z", visibility = "archive")
    added("the same day", "2024-04-01T09:00:00Z")
    added("unknown", null)
    added("locked", "2024-06-01T10:00:00Z", visibility = "locked")
    added("theirs", "2024-06-01T10:00:00Z", owner = "peer")
    assertEquals(listOf("after midnight", "before midnight", "archived", "the same day"), shows(TimelineScope.RecentlyAdded))
    val berlin = index(TimelineScope.RecentlyAdded)
    val days = listOf("2024-05-02", "2024-05-01", "2024-04-01").map { LocalDate.parse(it).toEpochDay().toInt() }
    assertEquals(days, berlin.sectionStarts.map { berlin.days[it] })
    assertEquals(TimelineOrder.LastAddedFirst, berlin.order)
    val utc = index(TimelineScope.RecentlyAdded, zone = ZoneId.of("UTC"))
    assertEquals(listOf(0, 2), utc.sectionStarts.toList())
  }

  // Videos and places: `viewer_visibility.dart`

  private suspend fun World.matrix(scope: TimelineScope, show: suspend World.(String, String, String?) -> Unit) {
    suspend fun check(expected: List<String>, why: String) = assertEquals(why, expected, shows(scope))
    show("mine", viewer, null)
    check(listOf("mine"), "1 the viewer's own")
    deleteAsset("mine")
    show("partner's", "partner", null)
    show("shy's", "shy", null)
    partner("partner")
    partner("shy", inTimeline = false)
    check(listOf("partner's"), "2 a partner in the timeline")
    deleteAsset("partner's")
    show("theirs", "peer", "library")
    check(emptyList(), "3, 12 a stranger's")
    inSpace("space", "theirs")
    check(emptyList(), "6 in a space the viewer is not in")
    member("space", user = "partner")
    check(emptyList(), "6 a partner's membership")
    member("space")
    check(listOf("theirs"), "4, 11 in the viewer's space")
    member("second")
    inSpace("second", "theirs")
    check(listOf("theirs"), "9 once, in two")
    linkLibrary("space", "library")
    check(listOf("theirs"), "10 once, on two paths")
    member("space", shown = false)
    member("second", shown = false)
    check(emptyList(), "5, 8 hidden from the timeline, also the library")
    member("second")
    db.write { delete(RemoteTable.SharedSpaceAsset, id("second"), id("theirs")) }
    check(emptyList(), "the space that shows it is the other one")
    linkLibrary("second", "library")
    check(listOf("theirs"), "7 a library")
    db.write { delete(RemoteTable.SharedSpaceLibrary, id("second"), id("library")) }
    linkAlbum("second", "album")
    inAlbum("album", "theirs")
    check(listOf("theirs"), "15 an album")
    inSpace("second", "theirs")
    check(listOf("theirs"), "18 once, through an album and directly")
    db.write { delete(RemoteTable.SharedSpaceAsset, id("second"), id("theirs")) }
    hide("second", "album")
    check(listOf("theirs"), "my hide of the album is about the timeline")
    linkAlbum("second", "album", shown = false)
    check(emptyList(), "16 the album's flag")
    linkAlbum("second", "album")
    member("second", shown = false)
    check(emptyList(), "17 the member's")
  }

  @Test
  fun `videos the viewer sees`() = world {
    asset("a photo")
    asset("archived", type = "video", visibility = "archive")
    asset("trashed", type = "video", deleted = true)
    asset("motion", type = "video", visibility = "hidden")
    matrix(TimelineScope.Videos) { name, owner, library -> asset(name, owner = owner, library = library, type = "video") }
  }

  @Test
  fun `photos of a place the viewer sees`() = world {
    asset("elsewhere")
    city("elsewhere", "Paris")
    asset("nowhere")
    city("nowhere", null)
    asset("archived", visibility = "archive")
    city("archived", "Berlin")
    matrix(TimelineScope.Place("Berlin")) { name, owner, library ->
      asset(name, owner = owner, library = library)
      taken(name, 52.5, 13.4, "Berlin")
    }
  }

  // Maps

  @Test
  fun `photos of a map the viewer sees, with their partners`() = world {
    matrix(TimelineScope.Map(GeoBounds(52.0, 13.0, 53.0, 14.0), MapFilter(partners = true))) { name, owner, library ->
      asset(name, owner = owner, library = library)
      taken(name, 52.5, 13.4)
    }
  }

  @Test
  fun `partners are left out of a map unless they are asked for, spaces never are`() = world {
    partner("partner")
    member("space")
    for ((name, owner) in listOf("mine" to viewer, "partner's" to "partner", "theirs" to "peer")) {
      asset(name, owner = owner)
      taken(name, 52.5, 13.4)
    }
    inSpace("space", "theirs")
    fun map(filter: MapFilter = MapFilter()) = TimelineScope.Map(GeoBounds.World, filter)
    assertEquals(setOf("mine", "theirs"), shows(map()).toSet())
    assertEquals(setOf("mine", "theirs", "partner's"), shows(map(MapFilter(partners = true))).toSet())
  }

  @Test
  fun `a map shows what lies within it, its edges included, also across the date line`() = world {
    for ((name, at) in listOf("west" to -180.0, "fiji" to 178.0, "samoa" to -172.0, "greenwich" to 0.0, "east" to 180.0)) {
      asset(name)
      taken(name, -15.0, at)
    }
    asset("nowhere")
    city("nowhere", "Berlin")
    suspend fun within(south: Double, west: Double, north: Double, east: Double) = shows(TimelineScope.Map(GeoBounds(south, west, north, east))).toSet()
    assertEquals(setOf("fiji"), within(-15.0, 178.0, -15.0, 178.0))
    assertEquals(setOf("fiji", "east", "west", "samoa"), within(-20.0, 170.0, -10.0, -170.0))
    assertEquals(setOf("greenwich"), within(-20.0, -10.0, 0.0, 10.0))
    assertEquals(emptySet<String>(), within(0.0, -180.0, 10.0, 180.0))
    assertEquals(setOf("west", "fiji", "samoa", "greenwich", "east"), shows(TimelineScope.Map(GeoBounds.World)).toSet())
  }

  @Test
  fun `a map searched shows what was taken in those cities and countries, within it, whatever they are called`() = world {
    for ((name, city, country) in listOf(
      Triple("lisbon", "Lisbon", "Portugal"), Triple("porto", "Porto", "Portugal"), Triple("kyoto", "Kyoto", "Japan"), Triple("quoted", "L\"A\\quila", "Italy"), Triple("no city", null, "Japan"),
    )) {
      asset(name)
      city(name, city, GeoPoint(10.0, 10.0), country = country)
    }
    asset("no name")
    taken("no name", 10.0, 10.0)
    suspend fun of(vararg places: String, bounds: GeoBounds = GeoBounds.World) = shows(TimelineScope.Map(bounds, places = places.toSet())).toSet()
    assertEquals(setOf("lisbon", "porto"), of("Portugal"))
    assertEquals(setOf("lisbon", "kyoto", "no city"), of("Lisbon", "Japan"))
    assertEquals(setOf("quoted"), of("L\"A\\quila"))
    assertEquals("no place matched, which is not every place", emptySet<String>(), of())
    assertEquals(emptySet<String>(), of("Portugal", bounds = GeoBounds(20.0, 20.0, 30.0, 30.0)))
    assertEquals("not searched", 6, shows(TimelineScope.Map(GeoBounds.World)).size)
  }

  @Test
  fun `a map shows so many days, or from one day to another, never both`() = world {
    for ((name, at) in listOf("old" to "2025-11-01T12:00:00Z", "late" to "2025-12-30T12:00:00Z", "new" to "2025-12-31T12:00:00Z")) {
      asset(name, at = at)
      taken(name, 1.0, 1.0)
    }
    suspend fun with(filter: MapFilter) = shows(TimelineScope.Map(GeoBounds.World, filter))
    assertEquals(listOf("new", "late", "old"), with(MapFilter()))
    assertEquals(listOf("new"), with(MapFilter(days = 1)))
    assertEquals(listOf("new", "late"), with(MapFilter(days = 7)))
    assertEquals(listOf("new", "late"), with(MapFilter(from = World.millis("2025-12-30T12:00:00Z"))))
    assertEquals(listOf("late", "old"), with(MapFilter(to = World.millis("2025-12-30T12:00:00Z"))))
    assertEquals("the range decides alone", listOf("late", "old"), with(MapFilter(days = 1, to = World.millis("2025-12-30T12:00:00Z"))))
  }

  @Test
  fun `a map shows archived photos and favorites alone where it is told to`() = world {
    for ((name, visibility, favorite) in listOf(Triple("plain", "timeline", false), Triple("loved", "timeline", true), Triple("archived", "archive", true))) {
      asset(name, visibility = visibility, favorite = favorite)
      taken(name, 1.0, 1.0)
    }
    suspend fun with(filter: MapFilter) = shows(TimelineScope.Map(GeoBounds.World, filter)).toSet()
    assertEquals(setOf("plain", "loved"), with(MapFilter()))
    assertEquals(setOf("loved"), with(MapFilter(onlyFavorites = true)))
    assertEquals(setOf("plain", "loved", "archived"), with(MapFilter(archived = true)))
    assertEquals(setOf("loved", "archived"), with(MapFilter(onlyFavorites = true, archived = true)))
  }

  // People

  @Test
  fun `a person is in my photos and in every partner's, once each`() = world {
    partner("partner")
    partner("shy", inTimeline = false)
    for ((name, owner) in listOf("mine" to viewer, "partner's" to "partner", "shy's" to "shy", "stranger's" to "peer")) {
      asset(name, owner = owner)
      face("person", name)
    }
    face("person", "mine")
    member("space")
    inSpace("space", "stranger's")
    remoteAlbum("album", "stranger's")
    assertEquals(setOf("mine", "partner's", "shy's"), shows(person("person")).toSet())
    assertEquals(3, shows(person("person")).size)
    assertEquals(emptyList<String>(), shows(person("somebody")))
  }

  @Test
  fun `faces that are hidden or gone, and photos that are not in the timeline, do not count`() = world {
    for (name in listOf("hidden face", "deleted face", "shown")) asset(name)
    face("person", "hidden face", visible = false)
    face("person", "deleted face", deleted = true)
    face("person", "shown")
    for (visibility in listOf("archive", "hidden", "locked")) {
      asset(visibility, visibility = visibility)
      face("person", visibility)
    }
    asset("trashed", deleted = true)
    face("person", "trashed")
    assertEquals(listOf("shown"), shows(person("person")))
  }

  @Test
  fun `a person's photos are ordered by the day they show under`() = world {
    asset("shifted later", at = "2024-09-02T12:00:00Z", local = "2024-09-03T12:00:00Z")
    asset("shifted earlier", at = "2024-09-03T12:00:00Z", local = "2024-09-02T12:00:00Z")
    face("person", "shifted later")
    face("person", "shifted earlier")
    assertEquals(listOf("shifted later", "shifted earlier"), shows(person("person")))
  }

  @Test
  fun `a space person is the photos the server named, owned by whoever`() = world {
    asset("theirs", owner = "peer")
    asset("archived", owner = "peer", visibility = "archive")
    asset("hidden", owner = "peer", visibility = "hidden")
    asset("locked", owner = "peer", visibility = "locked")
    asset("not named", owner = "peer")
    val named = listOf("theirs", "archived", "hidden", "locked", "not here").map { id(it) }
    assertEquals(setOf("theirs", "archived"), shows(TimelineScope.RemoteAssets(named)).toSet())
    assertEquals(emptyList<String>(), shows(TimelineScope.RemoteAssets(emptyList())))
    face("person", "theirs")
    assertEquals("the gap this closes", emptyList<String>(), shows(person("person")))
  }

  @Test
  fun `the photos the server named are newest first, or oldest first where the page says so`() = world {
    asset("shifted later", at = "2024-09-02T12:00:00Z", local = "2024-09-03T12:00:00Z")
    asset("later", at = "2024-09-04T14:00:00Z")
    asset("earlier", at = "2024-09-04T12:00:00Z")
    val named = listOf("shifted later", "later", "earlier").map { id(it) }
    assertEquals(listOf("later", "earlier", "shifted later"), shows(TimelineScope.RemoteAssets(named)))
    val up = TimelineScope.RemoteAssets(named, oldestFirst = true)
    assertEquals(listOf("shifted later", "earlier", "later"), shows(up))
    assertEquals(TimelineOrder.OldestFirst, index(up).order)
    assertArrayEquals(intArrayOf(0, 1), index(up).sectionStarts)
  }

  // This phone

  @Test
  fun `a device album shows every file, and whether the viewer's server has it`() = world {
    album("bucket")
    album("other", camera = true)
    file("uploaded", "bucket", checksum = "bytes of mine", at = day3)
    file("partner's bytes", "bucket", checksum = "bytes of theirs", at = day2)
    file("twice", "bucket", checksum = "bytes of mine")
    file("elsewhere", "other")
    asset("mine")
    asset("theirs", owner = "partner")
    asset("theirs too", owner = "peer", checksum = "bytes of mine")
    partner("partner")
    val album = TimelineScope.DeviceAlbum("external_primary", "bucket")
    val index = index(album)
    assertEquals(listOf(TileFlags.ON_DEVICE or TileFlags.ON_SERVER, TileFlags.ON_DEVICE, TileFlags.ON_DEVICE or TileFlags.ON_SERVER), index.flags.toList())
    assertEquals(3, index.size)
    assertEquals("without an account", listOf(TileFlags.ON_DEVICE), index(album, account = null).flags.distinct())
    val details = db.read { assetDetails(List(3) { index.key(it) }, session.account, deviceFirst = true) }
    assertEquals(listOf(id("mine"), null, id("mine")), details.map { it.ref.remote })
    assertTrue(details.all { it.ref.device != null })
    // A file matched to the viewer's own photo is the viewer's: its Delete trashes the server copy too, and it may be edited
    // (seen on a phone: Delete in a device album left the server copy).
    assertEquals(listOf(session.account.userId, null, session.account.userId), details.map { it.owner })
  }

  // Privacy

  @Test
  fun `a locked photo shows on no timeline, however it gets there`() = world {
    partner("partner")
    member("space")
    for ((name, owner) in listOf("locked" to viewer, "partner's" to "partner", "theirs" to "peer")) {
      asset(name, owner = owner, visibility = "locked", favorite = true, type = "video", library = "library")
      taken(name, 52.5, 13.4, "Berlin")
      face("person", name)
      inSpace("space", name)
      inAlbum("space album", name)
      remoteAlbum("album", name)
    }
    asset("trashed and locked", visibility = "locked", deleted = true)
    linkAlbum("space", "space album")
    linkLibrary("space", "library")
    stack("stack", cover = "locked")
    for (scope in all()) assertEquals("$scope", emptyList<String>(), shows(scope))
    // The queries do show something, or they would prove nothing: the same photos, unlocked.
    for ((name, owner) in listOf("locked" to viewer, "partner's" to "partner", "theirs" to "peer")) {
      asset(name, owner = owner, favorite = true, type = "video", library = "library")
    }
    asset("in the archive", visibility = "archive")
    asset("trashed and locked", deleted = true)
    for (scope in all()) assertTrue("$scope", shows(scope).isNotEmpty())
  }

  @Test
  fun `details of a locked photo are not handed out, nor those of its device copy`() = world {
    album("camera", camera = true)
    val row = file("copy", "camera", checksum = "bytes of photo")
    asset("photo")
    val key = de.opennoodle.gallery.core.model.RowKey(0, row)
    assertEquals("one row on both sides", listOf(id("photo")), db.read { assetDetails(listOf(key), session.account) }.map { it.ref.remote })
    asset("photo", visibility = "locked")
    assertEquals(emptyList<Any>(), db.read { assetDetails(listOf(key), session.account) })
    val inAlbum = db.read { assetDetails(listOf(key), session.account, deviceFirst = true) }.single()
    assertNull("an album of this phone knows nothing of it", inAlbum.ref.remote)
  }

  @Test
  fun `nobody signed in, nothing from the server`() = world {
    for (scope in all().filter { it != TimelineScope.Main() }) assertNull("$scope", indexQuery(scope, null, zone))
  }
}
