package de.opennoodle.gallery.core.db

import de.opennoodle.gallery.core.api.Album
import de.opennoodle.gallery.core.api.AlbumOrder
import de.opennoodle.gallery.core.api.AssetVisibility
import de.opennoodle.gallery.core.api.Space
import de.opennoodle.gallery.core.api.SpaceAlbum
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.AlbumRole
import de.opennoodle.gallery.core.model.SpaceRole
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

/**
 * `remote_album_repository_test.dart`, `space_album_repository_test.dart`, `shared_space_repository_test.dart` (the lookup) and
 * `space_remove_provider_test.dart`, and what this app has instead of the server's own lists.
 */
class DatabaseCollectionsTest {
  private val World.read get() = DatabaseCollections(db)
  private suspend fun World.albums(): List<Album> = read.albums(session.account).first()
  private suspend fun World.listed(name: String): Album = albums().single { it.id == id(name) }
  private suspend fun World.spaces(): List<Space> = read.spaces(session.account).first()
  private suspend fun World.spaceAlbums(space: String): List<SpaceAlbum> = read.spaceAlbums(session.account, id(space)).first().albums

  // Albums

  @Test
  fun `an album counts what its page shows`() = world {
    for ((name, visibility) in listOf("shown" to "timeline", "archived" to "archive", "motion" to "hidden", "secret" to "locked")) asset(name, visibility = visibility)
    asset("trashed", deleted = true)
    ownedAlbum("album", viewer, "shown", "archived", "motion", "secret", "trashed", "never synced")
    ownedAlbum("only trash", viewer, "trashed")
    ownedAlbum("empty")
    assertEquals(mapOf("album" to 2, "only trash" to 0, "empty" to 0), albums().associate { it.name to it.photos })
    assertEquals(shows(TimelineScope.Album(id("album"))).size, listed("album").photos)
  }

  @Test
  fun `a stack counts as all of it`() = world {
    for (name in listOf("a", "b")) asset(name, stack = "stack")
    stack("stack", "a")
    ownedAlbum("album", viewer, "a", "b")
    assertEquals(2, listed("album").photos)
    assertEquals(listOf("a"), shows(TimelineScope.Album(id("album"))))
  }

  @Test
  fun `the dates are those of what it shows, by the wall clock`() = world {
    asset("old", at = "2020-01-01T12:00:00Z", local = "2020-01-01T20:00:00Z")
    asset("new", at = "2024-01-01T12:00:00Z", local = "2024-01-01T04:00:00Z")
    asset("trashed", at = "2010-01-01T12:00:00Z", deleted = true)
    asset("secret", at = "2030-01-01T12:00:00Z", visibility = "locked")
    asset("undated", local = null)
    ownedAlbum("album", viewer, "old", "new", "trashed", "secret", "undated")
    ownedAlbum("empty")
    ownedAlbum("one", viewer, "undated")
    assertEquals(World.millis("2020-01-01T20:00:00Z") to World.millis("2024-01-01T04:00:00Z"), listed("album").let { it.firstAt to it.lastAt })
    for (name in listOf("empty", "one")) assertEquals(null to null, listed(name).let { it.firstAt to it.lastAt })
  }

  @Test
  fun `the role is the viewer's own, for every role there is and one there is not`() = world {
    for (role in listOf("viewer", "editor", "curator")) {
      ownedAlbum(role, "ben")
      albumUser(role, viewer, role)
    }
    ownedAlbum("own")
    ownedAlbum("not a member", "ben")
    ownedAlbum("shared by me")
    albumUser("shared by me", "ben", "editor")
    assertEquals(
      mapOf("viewer" to AlbumRole.Viewer, "editor" to AlbumRole.Editor, "curator" to null, "own" to AlbumRole.Owner, "not a member" to null, "shared by me" to AlbumRole.Owner),
      albums().associate { it.name to it.role },
    )
    assertEquals(setOf("ben", viewer), albums().mapNotNull { it.owner?.name }.toSet())
    assertEquals("shared with somebody besides its owner", setOf("viewer", "editor", "curator", "shared by me"), albums().filter { it.isShared }.map { it.name }.toSet())
  }

  @Test
  fun `an album is there before its users are`() = world {
    remoteAlbum("album")
    assertNull(listed("album").owner)
    assertNull(listed("album").role)
    albumUser("album", viewer, "owner")
    assertEquals("their account has not come", AlbumRole.Owner, listed("album").role)
  }

  @Test
  fun `one with two owners is one album`() = world {
    ownedAlbum("album", "ben")
    user("anna")
    albumUser("album", "anna", "owner")
    assertEquals(1, albums().size)
    albumUser("album", viewer, "owner")
    user(viewer)
    // Whatever their ids.
    for (i in 0 until 8) {
      user("owner $i")
      albumUser("album", "owner $i", "owner")
    }
    assertTrue((0 until 8).any { "${id("owner $it")}" < "${id(viewer)}" } && (0 until 8).any { "${id("owner $it")}" > "${id(viewer)}" })
    assertEquals(viewer, albums().single().owner?.name)
  }

  @Test
  fun `its cover is the chosen one, or else the newest, and never one that may not be shown`() = world {
    asset("old", at = "2020-01-01T12:00:00Z")
    asset("new", at = "2024-01-01T12:00:00Z")
    asset("secret", at = "2025-01-01T12:00:00Z", visibility = "locked")
    asset("trashed", at = "2025-01-01T12:00:00Z", deleted = true)
    asset("motion", at = "2025-01-01T12:00:00Z", visibility = "hidden")
    val all = arrayOf("old", "new", "secret", "trashed", "motion")
    for ((chosen, shown) in listOf("old" to "old", null to "new", "secret" to "new", "trashed" to "new", "motion" to "new", "never synced" to "new")) {
      ownedAlbum("album", viewer, *all)
      albumRow("album", cover = chosen)
      assertEquals("$chosen", id(shown), listed("album").cover?.ref?.remote)
    }
    ownedAlbum("only secrets", viewer, "secret", "motion", "trashed")
    albumRow("only secrets", cover = "secret")
    assertNull(listed("only secrets").cover)
    assertTrue(albums().none { it.cover?.visibility == AssetVisibility.Locked })
  }

  @Test
  fun `a cover on this phone is that file`() = world {
    asset("a")
    album("Camera", camera = true)
    file("a", "Camera")
    ownedAlbum("album", viewer, "a")
    assertTrue(listed("album").cover!!.ref.isMerged)
  }

  @Test
  fun `everything else of an album`() = world {
    user(viewer)
    albumRow("album", "Alps", "in winter", "2020-01-01T00:00:00Z", "2021-01-01T00:00:00Z", activity = false, order = "asc")
    albumUser("album", viewer, "owner")
    val album = listed("album")
    assertEquals(
      listOf("Alps", "in winter", World.millis("2020-01-01T00:00:00Z"), World.millis("2021-01-01T00:00:00Z"), false, AlbumOrder.OldestFirst),
      listOf(album.name, album.description, album.createdAt, album.updatedAt, album.isActivityEnabled, album.order),
    )
    assertEquals(listOf("viewer@test.local", "pink", true, 7L), album.owner!!.let { listOf(it.email, it.avatarColor, it.hasPicture, it.pictureChangedAt) })
  }

  @Test
  fun `one album with its members, the owner first`() = world {
    for (name in listOf("zoe", "ben", "anna")) user(name)
    ownedAlbum("album", "zoe")
    albumUser("album", "ben", "editor")
    albumUser("album", "anna", "viewer")
    albumUser("album", "no account yet", "viewer")
    val details = read.album(session.account, id("album")).first()!!
    assertEquals(listOf("zoe" to AlbumRole.Owner, "anna" to AlbumRole.Viewer, "ben" to AlbumRole.Editor), details.members.map { it.user.name to it.role })
    assertEquals("album", details.album.name)
    assertNull(read.album(session.account, id("another")).first())
  }

  @Test
  fun `the albums with a photo, a trashed one too, count as ever`() = world {
    asset("a")
    asset("gone", deleted = true)
    ownedAlbum("one", viewer, "a", "gone")
    ownedAlbum("two", viewer, "a")
    ownedAlbum("three")
    assertEquals(mapOf("one" to 1, "two" to 1), read.albumsWith(session.account, id("a")).associate { it.name to it.photos })
    assertEquals(listOf("one"), read.albumsWith(session.account, id("gone")).map { it.name })
    assertEquals(emptyList<Album>(), read.albumsWith(session.account, id("nothing")))
  }

  @Test
  fun `a photo picker knows what is in an album, of the viewer's or of a space`() = world {
    for (name in listOf("a", "b", "c", "d")) asset(name)
    remoteAlbum("album", "a", "b")
    inAlbum("album", "c")
    val rows = db.read { query("SELECT id, row_key FROM remote_asset") { nameOf(it.id(0)) to it.long(1) }.toMap() }
    assertEquals(setOf("a", "b", "c").map { rows.getValue(it) }.toSet(), read.rowsOfAlbum(id("album")).map { it.low }.toSet())
  }

  // Spaces

  @Test
  fun `a space with what was synced of it`() = world {
    for (name in listOf(viewer, "zoe", "anna", "ben")) user(name)
    asset("cover")
    asset("a", thumbHash = byteArrayOf(1))
    space("space", "zoe", "Family", "green", "cover", activity = 5, people = false)
    member("space", "zoe", role = "owner")
    member("space", "ben", role = "viewer", shown = false)
    member("space", "anna", role = "archivist")
    member("space", role = "editor", shown = false)
    inSpace("space", "a", "cover")
    val space = spaces().single()
    assertEquals(listOf("Family", "about space", "green", 30, false, true, 5L, 1L, 2L), space.run { listOf(name, description, color, coverCropY, hasPeople, hasPets, lastActivityAt, createdAt, updatedAt) })
    assertEquals(
      listOf("zoe" to SpaceRole.Owner, "anna" to null, "ben" to SpaceRole.Viewer, viewer to SpaceRole.Editor), space.members.map { it.user.name to it.role },
    )
    assertEquals(listOf(true, true, false, false), space.members.map { it.showsInTimeline })
    assertEquals(SpaceRole.Editor, space.role)
    assertEquals(false, space.showsInTimeline)
    assertEquals(id("cover"), space.cover?.ref?.remote)
    assertEquals(2, space.photos)
    assertNull("only the server knows", space.newPhotos)
    assertNull(space.management)
    assertEquals("Family", read.space(session.account, id("space")).first()?.name)
    assertNull(read.space(session.account, id("another")).first())
  }

  @Test
  fun `the spaces are the viewer's, and whoever made one owns it`() = world {
    space("mine")
    space("theirs", "ben")
    member("theirs", "ben", role = "owner")
    space("ours", "ben")
    member("ours")
    assertEquals(mapOf("mine" to SpaceRole.Owner, "ours" to SpaceRole.Viewer), spaces().associate { it.name to it.role })
  }

  @Test
  fun `a space counts what its page shows, whatever way it came`() = world {
    space("space")
    member("space")
    for (name in listOf("direct", "both", "linked", "unseen", "library", "archived")) asset(name, owner = "ben", visibility = if (name == "archived") "archive" else "timeline", library = if (name == "library" || name == "both") "library" else null)
    for ((name, visibility) in listOf("secret" to "locked", "motion" to "hidden")) asset(name, visibility = visibility)
    asset("trashed", deleted = true)
    inSpace("space", "direct", "both", "secret", "motion", "trashed", "archived")
    linkLibrary("space", "library")
    spaceAlbum("shown")
    link("space", "shown")
    inAlbum("shown", "linked", "both")
    spaceAlbum("hidden")
    link("space", "hidden", shown = false)
    inAlbum("hidden", "unseen")
    val space = spaces().single()
    assertEquals(shows(TimelineScope.Space(id("space"))).size, space.photos)
    assertEquals(5, space.photos)
    assertEquals(2, space.albums)
  }

  @Test
  fun `a card shows the four newest pictures`() = world {
    space("space")
    member("space")
    for (i in 1..6) {
      asset("p$i", at = "2024-01-0${i}T12:00:00Z", thumbHash = byteArrayOf(1))
      inSpace("space", "p$i")
    }
    asset("video", at = "2025-01-01T12:00:00Z", type = "video", thumbHash = byteArrayOf(1))
    asset("raw", at = "2025-01-01T12:00:00Z")
    asset("secret", at = "2025-01-01T12:00:00Z", visibility = "locked", thumbHash = byteArrayOf(1))
    inSpace("space", "video", "raw", "secret")
    assertEquals(listOf("p6", "p5", "p4", "p3"), spaces().single().recent.map { nameOf(it.ref.remote!!) })
    space("empty")
    assertEquals(emptyList<String>(), spaces().single { it.name == "empty" }.recent.map { "$it" })
  }

  @Test
  fun `a cover that may not be shown is none`() = world {
    asset("secret", visibility = "locked")
    space("space", cover = "secret")
    assertNull(spaces().single().cover)
  }

  // Albums of spaces

  @Test
  fun `a space's albums with their places, dates and counts`() = world {
    space("space")
    asset("old", at = "2020-03-01T22:00:00Z", local = "2020-03-02T00:30:00Z")
    asset("new", at = "2024-01-01T12:00:00Z")
    asset("motion", visibility = "hidden")
    asset("trashed", deleted = true, at = "2001-01-01T00:00:00Z")
    asset("secret", visibility = "locked", at = "2031-01-01T00:00:00Z")
    asset("undated", local = null)
    spaceAlbum("trip", "Trip", "to Rome", "old", "2019-01-01T00:00:00Z", "2022-01-01T00:00:00Z")
    link("space", "trip", shown = false, folder = "italy", at = "2023-01-01T00:00:00Z")
    inAlbum("trip", "old", "new", "motion", "trashed", "secret", "never synced")
    spaceAlbum("empty")
    link("space", "empty")
    spaceAlbum("undatedOnly")
    link("space", "undatedOnly")
    inAlbum("undatedOnly", "undated")
    spaceAlbum("elsewhere")
    link("another", "elsewhere")
    link("space", "not here yet")
    hide("space", "trip")
    hide("space", "empty", "somebody else")
    folder("italy", "space", "2024", "Italy")
    folder("far", "another")
    val found = read.spaceAlbums(session.account, id("space")).first()
    val albums = found.albums.associateBy { it.name }
    assertEquals(setOf("Trip", "empty", "undatedOnly"), albums.keys)
    val trip = albums.getValue("Trip")
    assertEquals(
      listOf("to Rome", 2, false, true, id("italy"), AlbumOrder.OldestFirst),
      trip.run { listOf(description, photos, showsInSpace, isHiddenFromMyTimeline, folder, order) },
    )
    assertEquals(
      listOf("2023-01-01", "2022-01-01", "2019-01-01", "2020-03-02", "2024-01-01").map { World.millis("${it}T00:00:00Z") },
      trip.run { listOf(linkedAt, updatedAt, createdAt, firstDay, lastDay) },
    )
    assertEquals(id("old"), trip.cover?.ref?.remote)
    for (name in listOf("empty", "undatedOnly")) assertEquals(name, null to null, albums.getValue(name).let { it.firstDay to it.lastDay })
    assertEquals(listOf(0, 1), listOf("empty", "undatedOnly").map { albums.getValue(it).photos })
    assertEquals(false, albums.getValue("empty").isHiddenFromMyTimeline)
    assertEquals(listOf(Triple(id("italy"), id("2024"), "Italy")), found.folders.map { Triple(it.id, it.parent, it.name) })
  }

  @Test
  fun `the viewer's role in an album of a space is the album's, whatever they are in the space`() = world {
    space("space")
    for (name in listOf("mine", "edited", "seen", "nothing of mine")) {
      spaceAlbum(name)
      link("space", name)
    }
    ownedAlbum("mine")
    ownedAlbum("edited", "ben")
    albumUser("edited", viewer, "editor")
    ownedAlbum("seen", "ben")
    albumUser("seen", viewer, "viewer")
    ownedAlbum("nothing of mine", "ben")
    assertEquals(
      mapOf("mine" to AlbumRole.Owner, "edited" to AlbumRole.Editor, "seen" to AlbumRole.Viewer, "nothing of mine" to null),
      spaceAlbums("space").associate { it.name to it.role },
    )
  }

  @Test
  fun `an album in two spaces has its own place in each`() = world {
    space("one")
    space("two")
    spaceAlbum("trip")
    link("one", "trip", at = "2021-01-01T00:00:00Z")
    link("two", "trip", shown = false, at = "2022-01-01T00:00:00Z")
    assertEquals(World.millis("2021-01-01T00:00:00Z") to true, spaceAlbums("one").single().let { it.linkedAt to it.showsInSpace })
    assertEquals(World.millis("2022-01-01T00:00:00Z") to false, spaceAlbums("two").single().let { it.linkedAt to it.showsInSpace })
    assertEquals(setOf(id("one"), id("two")), read.spacesOf(id("trip")).toSet())
    assertEquals(emptyList<Any>(), read.spacesOf(id("another")))
  }

  @Test
  fun `a space that is deleted takes its folders along`() = world {
    space("space")
    folder("a", "space")
    db.write { deleteSpace(id("space")) }
    assertEquals(0L, db.read { long("SELECT count(*) FROM shared_space_album_folder") })
  }

  // Looking up

  @Test
  fun `the spaces a selection can be taken out of, the one with most of it first`() = world {
    for (name in listOf("direct", "linked", "library")) asset(name, library = if (name == "library") "lib" else null)
    space("editor", "ben", "Editor", "red")
    member("editor", role = "editor")
    space("owner", "ben")
    member("owner", role = "owner")
    space("created")
    space("looks", "ben")
    member("looks", role = "viewer")
    space("stranger", "ben")
    for (space in listOf("editor", "owner", "created", "looks", "stranger")) inSpace(space, "direct")
    spaceAlbum("album")
    link("editor", "album", shown = false)
    hide("editor", "album")
    inAlbum("album", "linked", "direct")
    linkLibrary("editor", "lib")
    linkLibrary("owner", "lib")
    val all = read.removableSpaces(session.account, listOf("direct", "linked", "library").map(::id))
    assertEquals(listOf("Editor", "owner", "created"), all.map { it.name })
    assertEquals(setOf("direct", "linked", "library"), all[0].assets.map(::nameOf).toSet())
    assertEquals("a photo that is there twice is one", 3, all[0].assets.size)
    assertEquals(listOf(id("direct")), all[2].assets)
    assertEquals("red", all[0].color)
    assertEquals(emptyList<Any>(), read.removableSpaces(session.account, emptyList()))
    assertEquals(emptyList<Any>(), read.removableSpaces(session.account, listOf(id("nowhere"))))
    inSpace("created", "linked")
    assertEquals("equal ones by name", listOf("created", "Editor", "owner"), read.removableSpaces(session.account, listOf(id("direct"))).map { it.name })
  }

  @Test
  fun `a selection may be as large as it likes`() = world {
    asset("a")
    space("space")
    inSpace("space", "a")
    val many = List(40_000) { id("photo $it") } + id("a")
    assertEquals(listOf(id("a")), read.removableSpaces(session.account, many).single().assets)
  }

  @Test
  fun `the space a photo came from, as the server looks it up`() = world {
    asset("direct", owner = "ben")
    asset("library", owner = "ben", library = "lib")
    asset("both", owner = "ben", library = "lib")
    asset("linked", owner = "ben")
    asset("trashed", owner = "ben", deleted = true)
    asset("trashed library", owner = "ben", deleted = true, library = "lib")
    for (space in listOf("a", "b", "c")) space(space, "ben")
    member("b")
    member("c")
    inSpace("a", "direct")
    inSpace("b", "direct", "trashed", "both")
    linkLibrary("a", "lib")
    linkLibrary("c", "lib")
    spaceAlbum("album")
    link("b", "album")
    inAlbum("album", "linked")
    suspend fun of(name: String) = read.spaceOf(session.account, id(name))?.let(::nameOf)
    assertEquals(
      mapOf("direct" to "b", "library" to "c", "both" to "b", "linked" to null, "trashed" to null, "trashed library" to null, "nothing" to null),
      listOf("direct", "library", "both", "linked", "trashed", "trashed library", "nothing").associateWith { of(it) },
    )
  }

  @Test
  fun `another account's tables are nobody's lists`() = world {
    ownedAlbum("album")
    space("space")
    spaceAlbum("trip")
    link("space", "trip")
    val other = AccountKey(session.account.userId, "elsewhere")
    assertEquals(0, read.albums(other).first().size)
    assertEquals(0, read.spaces(other).first().size)
    assertEquals(0, read.spaceAlbums(other, id("space")).first().albums.size)
    assertNull(read.album(other, id("album")).first())
  }

  // Following

  private suspend fun <T> World.following(flow: Flow<T>, block: suspend (next: suspend () -> T, isQuiet: suspend () -> Boolean) -> Unit) = coroutineScope {
    val seen = Channel<T>(Channel.UNLIMITED)
    val job = launch(Dispatchers.Default) { flow.collect { seen.send(it) } }
    block({ withTimeout(LONG) { seen.receive() } }, { withTimeoutOrNull(300) { seen.receive() } == null })
    job.cancel()
  }

  @Test
  fun `a list follows what it is made of, and nothing else`() = world {
    asset("a")
    ownedAlbum("album", viewer, "a")
    following(read.albums(session.account)) { next, isQuiet ->
      assertEquals(1, next().single().photos)
      asset("b")
      next()
      remoteAlbum("album", "b")
      assertEquals(2, next().single().photos)
      db.write { deleteAssets(listOf(id("a"))) }
      assertEquals(1, next().single().photos)
      db.write { upsert(RemoteTable.Partner, id("p"), id(viewer), true) }
      assertTrue(isQuiet())
    }
  }

  @Test
  fun `a sync does not keep it busy, and what the user did shows at once`() = world {
    ownedAlbum("album")
    val slow = DatabaseCollections(db, Pace(least = kotlin.time.Duration.parse("30s")))
    following(slow.albums(session.account)) { next, isQuiet ->
      next()
      albumRow("album", "from a sync")
      assertTrue(isQuiet())
      db.write(urgent = true) { patchAlbum(id("album"), "mine", null, null, null, null, null, 0) }
      assertEquals("mine", next().single().name)
    }
  }

  @Test
  fun `a list that is opened again is there as it was, and then as it is`() = world {
    ownedAlbum("album")
    space("space")
    val read = read
    assertEquals(listOf("album"), read.albums(session.account).first().map { it.name })
    assertEquals(1, read.spaces(session.account).first().size)
    albumRow("album", "renamed")
    space("another")
    following(read.albums(session.account)) { next, _ -> assertEquals(listOf("album", "renamed"), List(2) { next().single().name }) }
    following(read.spaces(session.account)) { next, _ -> assertEquals(listOf(1, 2), List(2) { next().size }) }
  }

  @Test
  fun `what the user just changed never shows as it was`() = world {
    ownedAlbum("album")
    val read = read
    read.albums(session.account).first()
    db.write(urgent = true) { patchAlbum(id("album"), "mine", null, null, null, null, null, 0) }
    assertEquals("mine", read.albums(session.account).first().single().name)
    albumRow("album", "from a sync")
    assertEquals("for a moment", "mine", read.albums(session.account).first().single().name)
  }

  @Test
  fun `but never of another sign-in or another account`() = world {
    ownedAlbum("album")
    val read = read
    read.albums(session.account).first()
    db.write {
      wipeRemote()
      startSession(session.copy(generation = 2))
    }
    assertEquals(0, read.albums(session.account).first().size)
    val other = session.copy(account = AccountKey(id("ben"), "there"), generation = 3)
    ownedAlbum("album")
    read.albums(session.account).first()
    db.write { startSession(other) }
    assertEquals(0, read.albums(other.account).first().size)
    assertEquals(0, read.albums(session.account).first().size)
  }

  @Test
  fun `folders and albums of a space come and go`() = world {
    space("space")
    following(read.spaceAlbums(session.account, id("space"))) { next, _ ->
      assertEquals(0, next().folders.size)
      folder("a", "space")
      assertEquals(1, next().folders.size)
      spaceAlbum("trip")
      link("space", "trip", folder = "a")
      var last = next()
      while (last.albums.isEmpty()) last = next()
      assertEquals(id("a"), last.albums.single().folder)
      db.write { delete(RemoteTable.SharedSpaceAlbumFolder, id("a")) }
      assertEquals(0, next().folders.size)
    }
  }

  // Privacy

  @Test
  fun `nothing locked is in any of it, whatever it is in`() = world {
    for (seed in 0L until 20L) {
      everyPath(seed)
      for (i in 0 until 3) ownedAlbum("album $i")
      for (i in 0 until 3) {
        space("space $i")
        spaceAlbum("linked $i")
        folder("f", "space $i")
      }
      db.write {
        execute("UPDATE remote_album SET thumbnail_asset_id = (SELECT id FROM remote_asset WHERE visibility = 'locked' LIMIT 1)")
        execute("UPDATE shared_space SET thumbnail_asset_id = (SELECT id FROM remote_asset WHERE visibility = 'locked' LIMIT 1)")
        execute("UPDATE shared_space_album SET thumbnail_asset_id = (SELECT id FROM remote_asset WHERE visibility = 'locked' LIMIT 1)")
      }
      val pictures = albums().mapNotNull { it.cover } + spaces().flatMap { it.recent + listOfNotNull(it.cover) } + (0 until 3).flatMap { spaceAlbums("space $it") }.mapNotNull { it.cover }
      assertTrue(pictures.isNotEmpty())
      for (picture in pictures) {
        assertEquals(null, picture.deletedAt)
        assertTrue("${picture.visibility}", picture.visibility == AssetVisibility.Timeline || picture.visibility == AssetVisibility.Archive)
      }
      for (album in albums()) assertEquals("$seed ${album.name}", db.read {
        long("SELECT count(*) FROM remote_album_asset l JOIN remote_asset r ON r.id = l.asset_id WHERE l.album_id = ?1 AND r.deleted_at IS NULL AND r.visibility IN ('timeline', 'archive')", album.id)
      }.toInt(), album.photos)
      for (space in spaces()) assertEquals("$seed ${space.name}", index(TimelineScope.Space(space.id)).size, space.photos)
    }
  }

  // Partners (`partner_repository_test.dart`)

  private suspend fun World.partners() = read.partners(session.account).first()
  private suspend fun World.shares(by: String, with: String, shown: Boolean = false) = db.write { upsert(RemoteTable.Partner, id(by), id(with), shown) }
  private suspend fun World.account(name: String) = db.write { upsert(RemoteTable.User, id(name), name, "$name@test.local", false, 0L, "blue") }

  @Test
  fun `who shares with whom, each way apart, by name`() = world {
    for (name in listOf(viewer, "zoe", "Ann", "ben", "strangers", "strangers' friend")) account(name)
    shares(viewer, "zoe")
    shares(viewer, "Ann")
    shares("ben", viewer, shown = true)
    shares("zoe", viewer)
    shares("strangers", "strangers' friend")
    assertEquals(listOf("Ann", "zoe"), partners().sharedWith.map { it.user.name })
    assertEquals(listOf("ben" to true, "zoe" to false), partners().sharedBy.map { it.user.name to it.inTimeline })
    assertEquals("blue" to "ben@test.local", partners().sharedBy[0].user.let { it.avatarColor to it.email })
  }

  @Test
  fun `one whose account has not arrived is not listed, nor oneself`() = world {
    account(viewer)
    shares(viewer, "unknown")
    shares(viewer, viewer)
    assertEquals(0 to 0, partners().let { it.sharedWith.size to it.sharedBy.size })
    account("unknown")
    assertEquals(listOf("unknown"), partners().sharedWith.map { it.user.name })
  }

  @Test
  fun `the list follows what the user does at once, and the timeline what it shows`() = world {
    for (name in listOf(viewer, "ben")) account(name)
    shares("ben", viewer)
    asset("theirs", owner = "ben")
    assertEquals(emptyList<String>(), shows(TimelineScope.Main()))
    coroutineScope {
      val seen = Channel<List<Boolean>>(Channel.UNLIMITED)
      val job = launch(Dispatchers.Default) { read.partners(session.account).collect { partners -> seen.send(partners.sharedBy.map { it.inTimeline }) } }
      assertEquals(listOf(false), withTimeout(LONG) { seen.receive() })
      db.write(urgent = true) { patchPartnerShown(id("ben"), id(viewer), true, 1) }
      assertEquals(listOf(true), withTimeout(LONG) { seen.receive() })
      job.cancel()
    }
    assertEquals(listOf("theirs"), shows(TimelineScope.Main()))
    assertEquals(listOf("theirs"), shows(TimelineScope.Partner(id("ben"))))
  }

  @Test
  fun `another account's are not shown`() = world {
    for (name in listOf(viewer, "ben")) account(name)
    shares(viewer, "ben")
    assertEquals(0, read.partners(AccountKey(id(viewer), "elsewhere")).first().sharedWith.size)
  }

  // Size

  /** Run with -Pbenchmark for the numbers: 200,000 photos, 2,000 albums and 50 spaces. */
  @Test
  fun `a large library's lists are read in one go`() = runBlocking {
    val isBenchmark = System.getProperty("gallery.benchmark") == "true"
    val dir = Files.createTempDirectory("collections").toFile()
    try {
      val db = CoreDatabase.open(androidx.sqlite.driver.bundled.BundledSQLiteDriver(), dir.resolve("c.sqlite").path)
      val seed = if (isBenchmark) Seed() else Seed(assets = 4_000, device = 500, albums = 100, spaces = 10)
      seed.fill(db)
      val read = DatabaseCollections(db)
      val spaces = read.spaces(seed.account).first()
      for ((name, flow) in listOf<Pair<String, Flow<Any?>>>(
        "albums" to read.albums(seed.account), "one album" to read.album(seed.account, read.albums(seed.account).first()[1].id), "spaces" to read.spaces(seed.account),
        "one space" to read.space(seed.account, spaces[0].id), "albums of a space" to read.spaceAlbums(seed.account, spaces[0].id),
      )) {
        val took = List(7) {
          val start = System.nanoTime()
          async { flow.first() }.await()
          (System.nanoTime() - start) / 1_000_000.0
        }.sorted()
        if (isBenchmark) println("collections $name: median %.1f ms".format(took[3]))
      }
      assertTrue(read.albums(seed.account).first().sumOf { it.photos } > 1_000)
      assertTrue(spaces.sumOf { it.photos } > 100)
      db.close()
    } finally {
      dir.deleteRecursively()
    }
  }
}
