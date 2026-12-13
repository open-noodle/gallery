package de.opennoodle.gallery.core.db

import de.opennoodle.gallery.core.api.TileMarks
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.TimelineState
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.model.SessionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** mobile/test/gallery/space_badge_test.dart, and what else a tile says. */
class MarksTest {
  private suspend fun World.space(name: String, color: String? = null) =
    db.write { upsert(RemoteTable.SharedSpace, id(name), "", null, color, id("peer"), null, null, true, true, null, 0L, 0L) }

  private suspend fun World.row(asset: String): RowKey =
    db.read { single("SELECT row_key FROM remote_asset WHERE id = ?1", id(asset)) { RowKey(0, it.long(0)) } }!!

  private suspend fun World.marks(asset: String, account: AccountKey? = session.account): TileMarks? = row(asset).let { row -> db.read { tileMarks(listOf(row), account) }.singleOrNull() }

  private fun TileMarks?.spaces() = this?.let { it.spaces to it.spaceColor }

  @Test
  fun `a photo in no space has no badge`() = world {
    asset("mine")
    assertEquals(0 to null, marks("mine").spaces())
  }

  @Test
  fun `the space's color is said when there is exactly one`() = world {
    asset("mine")
    space("a", "green")
    member("a")
    inSpace("a", "mine")
    assertEquals(1 to "green", marks("mine").spaces())
    space("b", "pink")
    member("b")
    inSpace("b", "mine")
    assertEquals(2 to null, marks("mine").spaces())
  }

  @Test
  fun `a space without a color is one all the same`() = world {
    asset("mine")
    space("a")
    member("a")
    inSpace("a", "mine")
    assertEquals(1 to null, marks("mine").spaces())
  }

  @Test
  fun `all three ways into a space count, and one space counts once`() = world {
    asset("album", owner = "peer")
    asset("scanned", owner = "peer", library = "library")
    asset("every way", owner = "peer", library = "library")
    space("a", "blue")
    member("a")
    linkLibrary("a", "library")
    linkAlbum("a", "trip")
    inAlbum("trip", "album", "every way")
    inSpace("a", "every way")
    for (name in listOf("album", "scanned", "every way")) assertEquals(name, 1 to "blue", marks(name).spaces())
  }

  @Test
  fun `what is hidden from the timeline still is in the space`() = world {
    asset("in a hidden space")
    asset("in a hidden album")
    space("hidden", "red")
    member("hidden", shown = false)
    inSpace("hidden", "in a hidden space")
    space("shown", "gray")
    member("shown")
    linkAlbum("shown", "quiet", shown = false)
    inAlbum("quiet", "in a hidden album")
    hide("shown", "quiet")
    assertEquals(1 to "red", marks("in a hidden space").spaces())
    assertEquals(1 to "gray", marks("in a hidden album").spaces())
  }

  @Test
  fun `a space the viewer is not in says nothing, and nor does anything without an account`() = world {
    asset("mine")
    space("theirs", "red")
    member("theirs", user = "peer")
    inSpace("theirs", "mine")
    assertEquals(0 to null, marks("mine").spaces())
    space("ours", "red")
    member("ours")
    inSpace("ours", "mine")
    assertEquals(1, marks("mine")!!.spaces)
    assertEquals(0, marks("mine", account = null)!!.spaces)
  }

  @Test
  fun `a stack counts the photos that may be shown`() = world {
    asset("cover", stack = "stack")
    asset("second", stack = "stack")
    asset("archived", stack = "stack", visibility = "archive")
    asset("trashed", stack = "stack", deleted = true)
    asset("locked", stack = "stack", visibility = "locked")
    asset("alone")
    stack("stack", cover = "cover")
    assertEquals(3, marks("cover")!!.stackCount)
    assertEquals(0, marks("alone")!!.stackCount)
  }

  @Test
  fun `videos have a length, stills that move are said to, live photos are not`() = world {
    asset("still")
    asset("video", type = "video")
    asset("gif")
    asset("live", livePhoto = "moving part")
    db.write { execute("UPDATE remote_asset SET duration_ms = 7400 WHERE id IN (?1, ?2, ?3)", id("video"), id("gif"), id("live")) }
    assertEquals(listOf(null, 7400L, null, null), listOf("still", "video", "gif", "live").map { marks(it)!!.durationMs })
    assertEquals(listOf(false, false, true, false), listOf("still", "video", "gif", "live").map { marks(it)!!.isAnimated })
  }

  @Test
  fun `photos of this phone have theirs, and a locked one says nothing wherever it lies`() = world {
    album("camera", camera = true)
    val video = file("clip", "camera", type = "video")
    val gif = file("moving", "camera", style = "imageAnimated")
    file("secret", "camera", type = "video")
    asset("secret", visibility = "locked")
    val found = db.read { tileMarks(listOf(RowKey(0, video), RowKey(0, gif)), session.account) }
    assertEquals(listOf(video, gif), found.map { it.row.low })
    assertEquals(listOf(false, true), found.map { it.isAnimated })
    assertEquals(null, marks("secret"))
  }

  @Test
  fun `they come anew when a space changes, for a tile that did not`() = world {
    asset("mine")
    space("a", "green")
    member("a")
    val app = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val timelines = DatabaseTimelines(app, db, MutableStateFlow(SessionState.Active(session)), MutableStateFlow(zone), emptyMap(), {}, Pace())
    val source = timelines.open(TimelineScope.Main())!!
    try {
      assertNotNull(source.state.first { it is TimelineState.Ready })
      val marks = source.marks(listOf(row("mine"))).map { it.single().spaces }
      val seen = MutableStateFlow<List<Int>>(emptyList())
      val job = app.launch { marks.collect { now -> seen.update { it + now } } }
      seen.first { it == listOf(0) }
      inSpace("a", "mine")
      seen.first { it.lastOrNull() == 1 }
      job.cancel()
    } finally {
      source.close()
      app.cancel()
    }
  }

  @Test
  fun `a screen of tiles costs no scan`() = world {
    val plan = db.read { query("EXPLAIN QUERY PLAN " + MARKS[0], "[1,2]", id(viewer)) { it.text(3) } }
    assertTrue(plan.toString(), plan.none { it.startsWith("SCAN remote_asset") || it.startsWith("SCAN r") || it.startsWith("SCAN o") || it.startsWith("SCAN sa") || it.startsWith("SCAN aa") })
  }

  @Test
  fun `whether a space is on the timeline follows the memberships`() = world {
    val session = MutableStateFlow<SessionState>(SessionState.Active(session))
    val app = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val timelines = DatabaseTimelines(app, db, session, MutableStateFlow(zone), emptyMap(), {}, Pace())
    assertEquals(false, timelines.hasTimelineSpace.first())
    member("theirs", user = "peer")
    member("quiet", shown = false)
    assertEquals(false, timelines.hasTimelineSpace.first())
    member("shown")
    assertEquals(true, timelines.hasTimelineSpace.first())
    session.value = SessionState.SignedOut
    assertEquals(false, timelines.hasTimelineSpace.first())
    app.cancel()
  }
}
