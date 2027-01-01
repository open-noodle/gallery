package de.opennoodle.gallery.core.db

import de.opennoodle.gallery.core.api.thumbhashColor
import de.opennoodle.gallery.core.api.AlbumSelection
import de.opennoodle.gallery.core.api.LibraryView
import de.opennoodle.gallery.core.api.TileFlags
import de.opennoodle.gallery.core.db.World.Companion.sha1
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate

class MainTimelineTest {
  private suspend fun World.days() = snapshot().days.map { LocalDate.ofEpochDay(it.toLong()).toString() }

  private suspend fun World.headed() = timeline().zip(days())

  // mobile/test/infrastructure/repositories/merged_asset_drift_test.dart: headers and cells come from one read.

  @Test
  fun `assets stay under their headers, and a deleted one takes its empty header along`() = world {
    asset("a", at = "2026-04-26T10:00:00Z")
    asset("b", at = "2026-04-26T12:00:00Z")
    asset("ghost", at = "2026-04-26T11:00:00Z", local = "2027-03-04T12:00:00Z")
    assertEquals(listOf("ghost" to "2027-03-04", "b" to "2026-04-26", "a" to "2026-04-26"), headed())
    assertEquals(listOf(0, 1), snapshot().sectionStarts.toList())
    deleteAsset("ghost")
    assertEquals(listOf("b" to "2026-04-26", "a" to "2026-04-26"), headed())
    assertEquals(listOf(0), snapshot().sectionStarts.toList())
  }

  /** The nearest level shows each photo at its own shape: height over width, as stored (already turned), from the index alone. */
  @Test
  fun `each photo comes with its shape, from the server and the device`() = world {
    asset("wide", at = "2026-04-26T12:00:00Z")
    asset("tall", at = "2026-04-26T11:00:00Z")
    asset("broken", at = "2026-04-26T08:00:00Z")
    asset("panorama", at = "2026-04-26T07:00:00Z")
    album("camera", camera = true)
    file("turned", "camera", at = "2026-04-26T10:00:00Z")
    file("unknown", "camera", at = "2026-04-26T09:00:00Z")
    db.write {
      execute("UPDATE remote_asset SET width = 4000, height = 3000 WHERE name = 'wide.jpg'")
      execute("UPDATE remote_asset SET width = 2000, height = 3000 WHERE name = 'tall.jpg'")
      execute("UPDATE remote_asset SET width = 0, height = 3000 WHERE name = 'broken.jpg'")
      execute("UPDATE remote_asset SET width = 12000, height = 1000 WHERE name = 'panorama.jpg'")
      execute("UPDATE device_asset SET width = 3000, height = 4000 WHERE name = 'turned'")
      execute("UPDATE device_asset SET width = NULL, height = 4000 WHERE name = 'unknown'")
    }
    val snapshot = snapshot()
    assertEquals(listOf("wide", "tall", "turned", "unknown", "broken", "panorama"), timeline())
    // Height over width times 4096: a panorama wider than four to one is kept at a quarter.
    assertEquals(listOf<Short>(3072, 6144, 5461, 0, 0, 1024), snapshot.shapes?.toList())
    assertEquals(listOf(0.75f, 1.5f, 0f, 0.25f), listOf(0, 1, 3, 5).map(snapshot::shape))
    db.write {
      execute("UPDATE remote_asset SET width = NULL, height = NULL")
      execute("UPDATE device_asset SET width = NULL, height = NULL")
    }
    assertNull("none known: no list of them at all", snapshot().shapes)
  }

  @Test
  fun `assets of one day are ordered by instant, as on the web`() = world {
    asset("shot late, taken early", at = "2026-07-24T01:00:00Z", local = "2026-07-24T22:00:00Z")
    asset("shot early, taken late", at = "2026-07-24T15:00:00Z", local = "2026-07-24T08:00:00Z")
    assertEquals(listOf("shot early, taken late", "shot late, taken early"), timeline())
  }

  @Test
  fun `device files are among the server's by the day they show under`() = world {
    asset("remote", at = "2024-04-26T03:00:00Z", local = "2024-04-26T10:00:00Z")
    asset("older", at = "2024-04-25T03:00:00Z", local = "2024-04-25T10:00:00Z")
    album("selected", AlbumSelection.Selected)
    file("device", "selected", at = "2024-04-26T12:00:00Z")
    file("oldest", "selected", at = "2024-04-24T12:00:00Z")
    assertEquals(
      listOf("device" to "2024-04-26", "remote" to "2024-04-26", "older" to "2024-04-25", "oldest" to "2024-04-24"), headed(),
    )
    assertEquals(listOf(0, 2, 3), snapshot().sectionStarts.toList())
  }

  @Test
  fun `the day wins over the instant, so every asset is under its own month`() = world {
    asset("may", at = "2024-04-30T23:00:00Z", local = "2024-05-01T08:00:00Z")
    asset("april", at = "2024-05-01T01:00:00Z", local = "2024-04-30T20:00:00Z")
    assertEquals(listOf("may" to "2024-05-01", "april" to "2024-04-30"), headed())
  }

  @Test
  fun `of the same instant the last stored comes first, on the server and on the device alike`() = world {
    asset("first")
    album("selected", AlbumSelection.Selected)
    file("second", "selected")
    asset("third")
    file("fourth", "selected")
    // The sections differ only where the zone moves the device's day; noon does not.
    assertEquals(listOf("fourth", "third", "second", "first"), timeline())
  }

  // timeline_temporal_scope_repository_test.dart: merged local-only semantics; timeline_repository_test.dart: partner copies

  @Test
  fun `a device file shows when its album is selected, and never beside the server's copy`() = world {
    partner("partner")
    asset("mine", at = "2025-05-01T12:00:00Z")
    asset("partner's", owner = "partner", at = "2025-06-01T12:00:00Z")
    asset("duplicate", checksum = "same", at = "2025-07-01T12:00:00Z")
    album("selected", AlbumSelection.Selected)
    album("excluded", AlbumSelection.Excluded)
    album("unchosen")
    album("none", AlbumSelection.None)
    file("shown", "selected", at = "2025-04-01T12:00:00Z")
    file("in excluded", "excluded")
    file("in unchosen", "unchosen")
    file("in none", "none")
    file("duplicate 1", "selected", checksum = "same")
    file("duplicate 2", "selected", checksum = "same")
    assertEquals(listOf("duplicate", "partner's", "mine", "shown"), timeline())
  }

  @Test
  fun `a partner's copy stands for the device file, anyone else's does not`() = world {
    partner("partner")
    partner("shy partner", inTimeline = false)
    asset("partner's", owner = "partner", checksum = "p")
    asset("shy", owner = "shy partner", checksum = "s")
    asset("stranger's", owner = "stranger", checksum = "x")
    album("selected", AlbumSelection.Selected)
    file("same as partner's", "selected", checksum = "p")
    file("same as shy", "selected", checksum = "s")
    file("same as stranger's", "selected", checksum = "x")
    assertEquals(listOf("partner's", "same as shy", "same as stranger's"), timeline().sorted())
  }

  /** #1455: the same photo from the phone and from a space. */
  @Test
  fun `a copy in a space stands for the device file where the space shows it`() = world {
    album("selected", AlbumSelection.Selected)
    member("family")
    member("off", shown = false)
    asset("shown", owner = "stranger", checksum = "shown")
    asset("archived", owner = "stranger", checksum = "archived", visibility = "archive")
    asset("trashed", owner = "stranger", checksum = "trashed", deleted = true)
    asset("off", owner = "stranger", checksum = "off")
    inSpace("family", "shown", "archived", "trashed")
    inSpace("off", "off")
    for (name in listOf("shown", "archived", "trashed", "off")) file("file $name", "selected", checksum = name)
    assertEquals(listOf("file archived", "file off", "file trashed", "shown"), timeline().sorted())
    assertEquals(listOf("file archived", "file off", "file shown", "file trashed"), timeline(LibraryView.Personal).sorted())
    assertEquals(listOf("shown"), timeline(LibraryView.Spaces))
    member("family", shown = false)
    assertEquals("hiding the space brings it back", listOf("file archived", "file off", "file shown", "file trashed"), timeline().sorted())
  }

  @Test
  fun `a copy in a space's album stands for the device file until that album is hidden`() = world {
    album("selected", AlbumSelection.Selected)
    member("family")
    linkAlbum("family", "trip")
    asset("shown", owner = "stranger", checksum = "shown")
    inAlbum("trip", "shown")
    file("file shown", "selected", checksum = "shown")
    assertEquals(listOf("shown"), timeline())
    hide("family", "trip")
    assertEquals(listOf("file shown"), timeline())
  }

  @Test
  fun `a copy in a stack stands for the device file only as its cover`() = world {
    album("selected", AlbumSelection.Selected)
    member("family")
    for (name in listOf("cover", "under")) {
      asset(name, owner = "stranger", checksum = name, stack = "stack")
      inSpace("family", name)
      file("file $name", "selected", checksum = name)
    }
    stack("stack", cover = "cover")
    assertEquals(listOf("cover", "file under"), timeline().sorted())
  }

  @Test
  fun `a partner outside the timeline does not show`() = world {
    partner("partner", inTimeline = false)
    asset("partner's", owner = "partner")
    asset("mine")
    assertEquals(listOf("mine"), timeline())
    partner("partner")
    assertEquals(listOf("mine", "partner's"), timeline().sorted())
  }

  // Privacy rule: locked and the like are never shown, and still match.

  @Test
  fun `nothing but the timeline is displayed, and everything matches`() = world {
    album("selected", AlbumSelection.Selected)
    for (visibility in listOf("archive", "hidden", "locked")) {
      asset(visibility, visibility = visibility)
      file("$visibility on device", "selected", checksum = "bytes of $visibility")
    }
    asset("trashed", deleted = true)
    file("trashed on device", "selected", checksum = "bytes of trashed")
    asset("control")
    assertEquals(listOf("control"), timeline())
    assertEquals(listOf("control"), timeline(LibraryView.Personal))
  }

  @Test
  fun `a locked asset shows on no path and in no view`() = world {
    partner("partner")
    member("space")
    linkAlbum("space", "album")
    linkLibrary("space", "library")
    for (owner in listOf(viewer, "partner", "peer")) for (library in listOf(null, "library")) {
      val name = "$owner in $library"
      asset(name, owner = owner, visibility = "locked", library = library)
      inSpace("space", name)
      inAlbum("album", name)
      asset("shown $name", owner = owner, library = library)
      inSpace("space", "shown $name")
    }
    for (view in LibraryView.entries) assertEquals("$view", 0, timeline(view).count { !it.startsWith("shown") })
    assertEquals(6, timeline().size)
  }

  // The camera folder shows unless excluded, with backup on, off or never set up

  @Test
  fun `the camera folder shows unless it is excluded, without a backup choice or an account`() = world {
    album("camera", camera = true)
    album("downloads")
    file("photo", "camera")
    file("download", "downloads")
    assertEquals(listOf("photo"), timeline())
    assertEquals(listOf("photo"), timeline(account = null))
    for (choice in listOf(AlbumSelection.None, AlbumSelection.Selected)) {
      album("camera", choice, camera = true)
      assertEquals("$choice", listOf("photo"), timeline())
    }
    album("camera", AlbumSelection.Excluded, camera = true)
    assertEquals(emptyList<String>(), timeline())
    assertEquals(listOf("photo"), timeline(account = null))
  }

  @Test
  fun `choices belong to their account`() = world {
    album("downloads", AlbumSelection.Selected)
    file("download", "downloads")
    assertEquals(listOf("download"), timeline())
    assertEquals(emptyList<String>(), timeline(account = session.account.copy(local = "another sign-in")))
  }

  @Test
  fun `two device files with the same bytes are one photo, while one of them shows`() = world {
    album("camera", camera = true)
    album("unchosen")
    file("not shown", "unchosen", checksum = "same")
    file("original", "camera", checksum = "same")
    file("copy", "camera", checksum = "same")
    file("not hashed", "camera", checksum = null)
    file("not hashed either", "camera", checksum = null)
    assertEquals(listOf("not hashed", "not hashed either", "original"), timeline().sorted())
  }

  @Test
  fun `an unhashed file of a photo the server has shows until it is hashed`() = world {
    asset("remote", checksum = "same")
    album("camera", camera = true)
    val row = file("device", "camera", checksum = null)
    assertEquals(listOf("device", "remote"), timeline())
    db.write { setChecksum(row, 1_000, World.millis(World.NOON), sha1("same")) }
    assertEquals(listOf("remote"), timeline())
  }

  @Test
  fun `spaces only has no device files`() = world {
    album("camera", camera = true)
    file("device", "camera")
    member("space")
    asset("theirs", owner = "peer")
    inSpace("space", "theirs")
    assertEquals(listOf("theirs"), timeline(LibraryView.Spaces))
  }

  // Stacks

  @Test
  fun `a stack shows through its cover, and flat while the stack or the cover is missing`() = world {
    asset("cover", stack = "s", at = "2024-01-01T10:00:00Z")
    asset("second", stack = "s", at = "2024-01-01T09:00:00Z")
    assertEquals(listOf("cover", "second"), timeline())
    stack("s", cover = "cover")
    assertEquals(listOf("cover"), timeline())
    stack("s", cover = "never synced")
    assertEquals(listOf("cover", "second"), timeline())
  }

  // What tiles draw

  @Test
  fun `flags say what a tile draws`() = world {
    asset("photo", at = "2024-01-09T12:00:00Z")
    asset("video", type = "video", at = "2024-01-08T12:00:00Z")
    asset("motion", livePhoto = "movie", at = "2024-01-07T12:00:00Z")
    asset("favorite", favorite = true, at = "2024-01-06T12:00:00Z")
    asset("starred", aiStar = true, thumbHash = java.util.Base64.getDecoder().decode("1QcSHQRnh493V4dIh4eXh1h4kJUI"), at = "2024-01-05T18:00:00Z")
    asset("stacked", stack = "s", at = "2024-01-05T12:00:00Z")
    asset("merged", checksum = "m", at = "2024-01-04T12:00:00Z")
    album("camera", camera = true)
    file("copy", "camera", checksum = "m")
    file("device", "camera", at = "2024-01-03T12:00:00Z")
    file("device video", "camera", at = "2024-01-02T12:00:00Z", type = "video")
    file("device motion", "camera", at = "2024-01-01T12:00:00Z", style = "livePhoto")
    val flags = timeline().zip(snapshot().flags.toList()).toMap()
    assertEquals(
      mapOf(
        "photo" to TileFlags.ON_SERVER,
        "video" to (TileFlags.ON_SERVER or TileFlags.VIDEO),
        "motion" to (TileFlags.ON_SERVER or TileFlags.MOTION),
        "favorite" to (TileFlags.ON_SERVER or TileFlags.FAVORITE),
        "starred" to (TileFlags.ON_SERVER or TileFlags.AI_STAR),
        "stacked" to (TileFlags.ON_SERVER or TileFlags.STACK),
        "merged" to (TileFlags.ON_SERVER or TileFlags.ON_DEVICE),
        "device" to TileFlags.ON_DEVICE,
        "device video" to (TileFlags.ON_DEVICE or TileFlags.VIDEO),
        "device motion" to (TileFlags.ON_DEVICE or TileFlags.MOTION),
      ),
      flags,
    )
  }

  @Test
  fun `a file outside the selected albums still makes its photo one that is on the device`() = world {
    asset("merged", checksum = "m")
    album("unchosen")
    file("copy", "unchosen", checksum = "m")
    assertEquals(listOf(TileFlags.ON_SERVER or TileFlags.ON_DEVICE), snapshot().flags.toList())
  }

  @Test
  fun `the color is the thumbhash's average, and 0 without one`() = world {
    val hash = java.util.Base64.getDecoder().decode("1QcSHQRnh493V4dIh4eXh1h4kJUI")
    asset("colored", thumbHash = hash, at = "2024-01-02T12:00:00Z")
    asset("plain")
    assertEquals(listOf(thumbhashColor(hash), 0), snapshot().colors.toList())
  }

  // Incremental

  @Test
  fun `a favorite patches a copy and shares the rest`() = world {
    asset("a")
    asset("b")
    val before = snapshot()
    val version = db.version.value
    db.write { setFavorite(id("a"), true) }
    val changes = db.changesSince(version)
    assertEquals(setOf("remote_asset"), changes.tables)
    val rows = changes.retiled!!
    assertEquals(setOf(before.keyLow(1)), rows)
    val after = db.read { MainTimeline(session.account).retiled(this, before, rows, 2) }!!
    assertEquals(listOf(TileFlags.ON_SERVER, TileFlags.ON_SERVER or TileFlags.FAVORITE), after.flags.toList())
    assertEquals(listOf(TileFlags.ON_SERVER, TileFlags.ON_SERVER), before.flags.toList())
    assertEquals(2, after.version)
    assertEquals(snapshot().flags.toList(), after.flags.toList())
  }

  @Test
  fun `a photo turned on the server patches its shape, as a read anew has it`() = world {
    asset("a")
    asset("b")
    val before = snapshot()
    val version = db.version.value
    asset("a", width = 3000, height = 4000)
    val rows = db.changesSince(version).retiled!!
    assertEquals(setOf(before.keyLow(1)), rows)
    val after = db.read { MainTimeline(session.account).retiled(this, before, rows, 2) }!!
    assertEquals(listOf<Short>(3072, 5461), after.shapes?.toList())
    assertEquals(snapshot().shapes?.toList(), after.shapes?.toList())
    assertEquals("the snapshot before stays as it was", listOf<Short>(3072, 3072), before.shapes?.toList())
  }

  @Test
  fun `a patch keeps what is known about the device`() = world {
    asset("merged", checksum = "m")
    album("camera", camera = true)
    file("copy", "camera", checksum = "m")
    val before = snapshot()
    db.write { setFavorite(id("merged"), true) }
    val after = db.read { MainTimeline(session.account).retiled(this, before, setOf(before.keyLow(0)), 2) }!!
    assertEquals(TileFlags.ON_SERVER or TileFlags.ON_DEVICE or TileFlags.FAVORITE, after.flags[0])
  }

  @Test
  fun `only a change of tiles is a patch`() = world {
    asset("a")
    asset("b")
    suspend fun retiled(write: suspend () -> Unit): Set<Long>? {
      val version = db.version.value
      write()
      return db.changesSince(version).retiled
    }
    val a = db.read { long("SELECT row_key FROM remote_asset WHERE id = ?1", id("a")) }
    assertEquals(setOf(a), retiled { asset("a", favorite = true) })
    assertEquals(setOf(a), retiled { asset("a", thumbHash = ByteArray(25) { 7 }) })
    assertNull(retiled { asset("c") })
    assertNull(retiled { asset("a", visibility = "archive") })
    assertNull(retiled { asset("a", at = "2024-01-02T12:00:00Z") })
    assertNull(retiled { asset("a", local = "2024-01-02T12:00:00Z") })
    assertNull(retiled { asset("a", deleted = true) })
    assertNull(retiled { asset("a", stack = "s") })
    assertNull(retiled { asset("a", checksum = "other") })
    assertNull(retiled { asset("a", library = "library") })
    assertNull(retiled { deleteAsset("b") })
    assertNull(retiled { db.write { execute("UPDATE remote_asset SET visibility = 'timeline'") } })
    // Another table's change is nobody's retile, and says so by not being about assets.
    val version = db.version.value
    member("space")
    assertEquals(setOf("shared_space_member"), db.changesSince(version).tables)
    assertNotNull(retiled { asset("c", favorite = true) })
  }

  @Test
  fun `days are taken again when the zone changes, for photos that have only an instant`() = world {
    db.write { refreshDays(zone) }
    asset("instant", at = "2024-01-01T23:30:00Z", local = null)
    asset("wall clock", at = "2024-01-01T23:30:00Z", local = "2024-01-03T01:30:00Z")
    album("camera", camera = true)
    file("device", "camera", at = "2024-01-01T23:30:00Z")
    assertEquals(mapOf("instant" to "2024-01-02", "device" to "2024-01-02", "wall clock" to "2024-01-03"), headed().toMap())
    db.write { refreshDays(java.time.ZoneId.of("America/New_York")) }
    assertEquals(mapOf("instant" to "2024-01-01", "device" to "2024-01-01", "wall clock" to "2024-01-03"), headed().toMap())
    assertEquals("America/New_York", db.read { single("SELECT zone FROM device_state") { it.text(0) } })
    val version = db.version.value
    db.write { refreshDays(java.time.ZoneId.of("America/New_York")) }
    assertEquals(version, db.version.value)
  }

  // timeline_repository_test.dart, live photos

  @Test
  fun `a live photo is one row, with its local copy or without`() = world {
    asset("remote only", livePhoto = "movie 1", at = "2024-01-02T12:00:00Z")
    asset("merged", livePhoto = "movie 2", checksum = "m")
    album("unchosen")
    file("copy", "unchosen", checksum = "m")
    assertEquals(listOf("remote only", "merged"), timeline())
    assertEquals(
      listOf(TileFlags.ON_SERVER or TileFlags.MOTION, TileFlags.ON_SERVER or TileFlags.MOTION or TileFlags.ON_DEVICE),
      snapshot().flags.toList(),
    )
  }
}
