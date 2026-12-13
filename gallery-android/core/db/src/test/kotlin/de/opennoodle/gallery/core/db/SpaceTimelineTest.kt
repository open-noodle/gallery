package de.opennoodle.gallery.core.db

import de.opennoodle.gallery.core.api.AlbumSelection
import de.opennoodle.gallery.core.api.LibraryView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** mobile/test/gallery/shared_space_timeline_drift_test.dart, case by case. */
class SpaceTimelineTest {
  @Test
  fun `a space asset shows to a member who owns nothing`() = world {
    asset("theirs", owner = "owner")
    member("space")
    inSpace("space", "theirs")
    assertEquals(listOf("theirs"), timeline())
  }

  @Test
  fun `a member's stack shows through its cover, and flat while the cover is not here`() = world {
    asset("edit", owner = "owner", stack = "stack", at = "2024-01-01T12:00:01Z")
    asset("original", owner = "owner", stack = "stack")
    member("space", role = "editor")
    inSpace("space", "edit", "original")
    // No stack row yet.
    assertEquals(listOf("edit", "original"), timeline())
    stack("stack", cover = "edit", owner = "owner")
    assertEquals(listOf("edit"), timeline())
    deleteAsset("edit")
    assertEquals(listOf("original"), timeline())
  }

  @Test
  fun `an asset of a library linked to a space shows`() = world {
    asset("scanned", owner = "owner", library = "library")
    member("space")
    linkLibrary("space", "library")
    assertEquals(listOf("scanned"), timeline())
  }

  @Test
  fun `a space hidden by its member does not show`() = world {
    asset("theirs", owner = "owner")
    asset("control", owner = "owner")
    member("hidden", shown = false)
    member("shown")
    inSpace("hidden", "theirs")
    inSpace("shown", "control")
    assertEquals(listOf("control"), timeline())
  }

  @Test
  fun `a space the viewer is no member of does not show`() = world {
    asset("theirs", owner = "owner")
    asset("mine")
    member("space", user = "owner", role = "owner")
    inSpace("space", "theirs")
    assertEquals(listOf("mine"), timeline())
  }

  @Test
  fun `a partner's spaces are not the viewer's`() = world {
    partner("partner")
    asset("partner's", owner = "partner")
    asset("in partner's space", owner = "owner")
    member("space", user = "partner")
    inSpace("space", "in partner's space")
    assertEquals(listOf("partner's"), timeline())
  }

  @Test
  fun `an asset that is owned and shared shows once`() = world {
    asset("mine")
    member("space", role = "owner")
    inSpace("space", "mine")
    assertEquals(listOf("mine"), timeline())
  }

  @Test
  fun `the space predicates look assets up, they never scan a link table`() = world {
    suspend fun plan(sql: String) = db.read { query("EXPLAIN QUERY PLAN $sql") { it.text(3) } }
    for ((sql, first) in mapOf(
      MainTimeline.REMOTE to "SCAN r USING INDEX remote_asset_timeline",
      MainTimeline.DIRECT_PATHS to "SCAN sa USING COVERING INDEX shared_space_asset_asset",
      MainTimeline.ALBUM_PATHS to "SCAN aa USING COVERING INDEX shared_space_album_asset_asset",
      MainTimeline.LIBRARY_PATHS to "SCAN sl USING COVERING INDEX shared_space_library_library",
    )) {
      val plan = plan(sql)
      assertEquals(first, plan.first())
      // Everything after the index the rows come from is a lookup, and nothing is sorted.
      assertEquals(emptyList<String>(), plan.drop(1).filter { it.startsWith("SCAN") || "TEMP B-TREE" in it })
    }
    for (sql in listOf(MainTimeline.DIRECT_PATHS, MainTimeline.ALBUM_PATHS)) {
      assertTrue(plan(sql).last { it.startsWith("SEARCH r") }.contains("COVERING INDEX sqlite_autoindex_remote_asset_1 (id=?)"))
    }
    assertTrue(plan(MainTimeline.LIBRARY_PATHS).any { it == "SEARCH r USING COVERING INDEX remote_asset_library (library_id=?)" })
    assertEquals("SCAN d USING INDEX device_asset_timeline", plan(MainTimeline.DEVICE).first())
    assertTrue(plan(MainTimeline.COPIES).first().startsWith("SEARCH d USING COVERING INDEX device_asset_checksum"))
  }

  @Test
  fun `toggling the space for the viewer is announced to whoever watches`() = world {
    asset("theirs", owner = "owner")
    member("space")
    inSpace("space", "theirs")
    watching {
      assertEquals(listOf("theirs"), next())
      member("space", shown = false)
      assertEquals(emptyList<String>(), next())
    }
  }

  @Test
  fun `the row of a space asset is the asset's own`() = world {
    asset("theirs", owner = "owner")
    member("space")
    inSpace("space", "theirs")
    val key = db.read { long("SELECT row_key FROM remote_asset WHERE id = ?1", id("theirs")) }
    assertEquals(key, snapshot().key(0).low)
    assertEquals(0L, snapshot().key(0).high)
  }

  @Test
  fun `without a local time the day is that of the instant in the viewer's zone`() = world {
    asset("late", at = "2024-01-01T23:30:00Z", local = null)
    asset("early", at = "2024-01-01T12:00:00Z", local = null)
    assertEquals(listOf("late", "early"), timeline())
    assertEquals(listOf("2024-01-02", "2024-01-01"), snapshot().days.map { java.time.LocalDate.ofEpochDay(it.toLong()).toString() })
  }

  @Test
  fun `years are runs of the same order`() = world {
    asset("2025 a", at = "2025-01-01T12:00:00Z")
    asset("2025 b", at = "2025-12-31T12:00:00Z")
    asset("2024", at = "2024-06-01T12:00:00Z")
    assertEquals(listOf("2025 b", "2025 a", "2024"), timeline())
    assertEquals(listOf(2025, 2025, 2024), snapshot().days.map { java.time.LocalDate.ofEpochDay(it.toLong()).year })
  }

  // Albums linked into a space (M4)

  private suspend fun World.linkedAlbum(memberShown: Boolean = true, linkShown: Boolean = true) {
    asset("theirs", owner = "owner")
    member("space", shown = memberShown)
    linkAlbum("space", "album", shown = linkShown)
    inAlbum("album", "theirs")
  }

  @Test
  fun `an asset of a linked album shows`() = world {
    linkedAlbum()
    assertEquals(listOf("theirs"), timeline())
  }

  @Test
  fun `the link's own flag does not decide what shows in a personal timeline`() = world {
    linkedAlbum(linkShown = false)
    assertEquals(listOf("theirs"), timeline())
  }

  @Test
  fun `an asset of a linked album does not show when the member hid the space`() = world {
    linkedAlbum(memberShown = false)
    asset("mine")
    assertEquals(listOf("mine"), timeline())
  }

  @Test
  fun `an asset of an album linked to a space the viewer is not in does not show`() = world {
    asset("theirs", owner = "owner")
    asset("mine")
    member("space", user = "owner")
    linkAlbum("space", "album")
    inAlbum("album", "theirs")
    assertEquals(listOf("mine"), timeline())
  }

  @Test
  fun `toggling the link's flag is announced and changes nothing`() = world {
    linkedAlbum()
    watching {
      assertEquals(listOf("theirs"), next())
      linkAlbum("space", "album", shown = false)
      assertEquals(listOf("theirs"), next())
    }
  }

  @Test
  fun `hiding the album for oneself is announced and hides it`() = world {
    linkedAlbum()
    watching {
      assertEquals(listOf("theirs"), next())
      hide("space", "album")
      assertEquals(emptyList<String>(), next())
    }
  }

  // #1041: an asset of the viewer disappears only when every path it has into a space is one the viewer hid.

  private suspend fun World.hiddenAlbum() {
    asset("mine")
    member("s")
    linkAlbum("s", "x")
    inAlbum("x", "mine")
    hide("s", "x")
  }

  private suspend fun World.hiddenSpace() {
    asset("mine")
    member("s", shown = false)
    inSpace("s", "mine")
  }

  private suspend fun World.shows() = assertEquals(listOf("mine"), timeline())

  /** With a control, or an empty result would prove nothing. */
  private suspend fun World.absent() {
    asset("control")
    assertEquals(listOf("control"), timeline())
  }

  @Test
  fun `S1 in no space`() = world {
    asset("mine")
    shows()
  }

  @Test
  fun `S2 only in an album I hid`() = world {
    hiddenAlbum()
    absent()
  }

  @Test
  fun `S3 also in a visible album`() = world {
    hiddenAlbum()
    linkAlbum("s", "y")
    inAlbum("y", "mine")
    shows()
  }

  @Test
  fun `S4 also in the space directly`() = world {
    hiddenAlbum()
    inSpace("s", "mine")
    shows()
  }

  @Test
  fun `S5 only in a space I hid`() = world {
    hiddenSpace()
    absent()
  }

  @Test
  fun `S6 also in a second, shown space`() = world {
    hiddenSpace()
    member("t")
    inSpace("t", "mine")
    shows()
  }

  @Test
  fun `S7 album in a hidden and in a shown space`() = world {
    asset("mine")
    member("s", shown = false)
    linkAlbum("s", "x")
    member("t")
    linkAlbum("t", "x")
    inAlbum("x", "mine")
    shows()
  }

  @Test
  fun `S8 in a library linked to a hidden space`() = world {
    asset("mine", library = "library")
    member("s", shown = false)
    linkLibrary("s", "library")
    absent()
  }

  @Test
  fun `S15 album hidden in one space and linked to another`() = world {
    hiddenAlbum()
    member("t")
    linkAlbum("t", "x")
    shows()
  }

  @Test
  fun `E5 viewer belongs to no space`() = world {
    asset("mine")
    inSpace("s", "mine")
    shows()
  }

  @Test
  fun `E6 viewer hid nothing`() = world {
    asset("mine")
    member("s")
    linkAlbum("s", "x")
    inAlbum("x", "mine")
    shows()
  }

  @Test
  fun `E9 album linked to two spaces, hidden in both`() = world {
    hiddenAlbum()
    member("t")
    linkAlbum("t", "x")
    hide("t", "x")
    absent()
  }

  @Test
  fun `E13 no library, while a hidden space has one`() = world {
    asset("mine", library = null)
    member("s", shown = false)
    linkLibrary("s", "some other library")
    shows()
  }

  @Test
  fun `another member's hides are not mine`() = world {
    asset("mine")
    member("s")
    member("s", user = "peer", shown = false)
    linkAlbum("s", "x")
    inAlbum("x", "mine")
    hide("s", "x", user = "peer")
    shows()
  }

  // The partner trap: the viewer's hides never take a partner's photo away.

  @Test
  fun `E10 a partner's photo in an album I hid`() = world {
    partner("partner")
    asset("partner's", owner = "partner")
    member("s")
    linkAlbum("s", "x")
    inAlbum("x", "partner's")
    hide("s", "x")
    assertEquals(listOf("partner's"), timeline())
  }

  @Test
  fun `E10b a partner's photo in a space I hid`() = world {
    partner("partner")
    asset("partner's", owner = "partner")
    member("h", shown = false)
    inSpace("h", "partner's")
    assertEquals(listOf("partner's"), timeline())
  }

  @Test
  fun `E10c a partner's photo in a library linked to a space I hid`() = world {
    partner("partner")
    asset("partner's", owner = "partner", library = "library")
    member("h", shown = false)
    linkLibrary("h", "library")
    assertEquals(listOf("partner's"), timeline())
  }

  @Test
  fun `E10d my own photo on the same path is taken away`() = world {
    partner("partner")
    asset("mine")
    asset("partner's", owner = "partner")
    member("h", shown = false)
    inSpace("h", "mine", "partner's")
    assertEquals(listOf("partner's"), timeline())
  }

  // timeline_temporal_scope_repository_test.dart, the cases about main()

  @Test
  fun `the library view applies on every path`() = world {
    partner("partner")
    member("shown")
    member("hidden", shown = false)
    asset("mine")
    asset("mineInSpace", checksum = "mine-in-space")
    inSpace("shown", "mineInSpace")
    asset("mineInHiddenSpace")
    inSpace("hidden", "mineInHiddenSpace")
    linkAlbum("shown", "album")
    asset("mineInAlbum")
    inAlbum("album", "mineInAlbum")
    linkAlbum("shown", "hidden-album")
    asset("mineInHiddenAlbum")
    inAlbum("hidden-album", "mineInHiddenAlbum")
    hide("shown", "hidden-album")
    asset("mineInLibrary", library = "library")
    linkLibrary("shown", "library")
    asset("partner's", owner = "partner")
    asset("partnerInSpace", owner = "partner")
    inSpace("shown", "partnerInSpace")
    asset("peerInSpace", owner = "peer")
    inSpace("shown", "peerInSpace")
    asset("peerInHiddenSpace", owner = "peer")
    inSpace("hidden", "peerInHiddenSpace")
    asset("mineTrashed", deleted = true)
    asset("mineArchived", visibility = "archive")
    asset("mineLocked", visibility = "locked")
    album("selected", AlbumSelection.Selected)
    file("deviceOnly", "selected")
    file("mineInSpaceOnDevice", "selected", checksum = "mine-in-space")

    val expected = mapOf(
      LibraryView.Both to listOf(
        "deviceOnly", "mine", "mineInAlbum", "mineInLibrary", "mineInSpace", "partner's", "partnerInSpace", "peerInSpace",
      ),
      LibraryView.Personal to listOf("deviceOnly", "mine"),
      LibraryView.Spaces to listOf("mineInAlbum", "mineInLibrary", "mineInSpace", "partnerInSpace", "peerInSpace"),
    )
    for ((view, names) in expected) assertEquals("$view", names, timeline(view).sorted())
  }

  @Test
  fun `album-linked space assets and the owner's hides together`() = world {
    member("space")
    member("hidden space", shown = false)
    linkAlbum("space", "album")
    linkAlbum("space", "hidden album")
    hide("space", "hidden album")
    asset("album-in", owner = "owner", at = "2025-06-01T12:00:00Z")
    asset("own-in", at = "2025-05-01T12:00:00Z")
    asset("own-in-hidden-space", at = "2025-04-01T12:00:00Z")
    asset("own-in-hidden-album", at = "2025-03-01T12:00:00Z")
    inAlbum("album", "album-in")
    inSpace("hidden space", "own-in-hidden-space")
    inAlbum("hidden album", "own-in-hidden-album")
    assertEquals(listOf("album-in", "own-in"), timeline())
  }
}
