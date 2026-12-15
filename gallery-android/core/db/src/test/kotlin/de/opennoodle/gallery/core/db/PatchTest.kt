package de.opennoodle.gallery.core.db

import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.RemoteId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.SplittableRandom

/** What the user changed, against a stream that began before and one that began after. */
class PatchTest {
  private val at = World.millis(World.NOW)

  private suspend fun World.begin() = db.write { beginStream() }
  private suspend fun World.whole(now: Long = at) = db.write { completeSync(session, now) }
  private suspend fun World.patches() = db.read { long("SELECT count(*) FROM patch") }
  private suspend fun World.value(table: String, field: String, name: String, key: String = "id") =
    db.read { query("SELECT $field FROM $table WHERE $key = ?1", id(name)) { row -> row.value(0).let { if (it is ByteArray) nameOf(remoteId(it)) else it } }.singleOrNull() }

  private suspend fun World.exif(asset: String, rating: Int? = null, description: String? = null, latitude: Double? = null, longitude: Double? = null, taken: Long? = null, zone: String? = null) = db.write {
    upsertExif(
      id(asset), "Berlin", null, null, taken, description, null, null, null, null, null, null, latitude, longitude, null, null, null, null, null, zone, rating, null,
    )
  }

  /** A change, where it shows, what was there before it and after it, and a line that says [value]. */
  private class Case(
    val name: String,
    val before: Any?,
    val after: Any?,
    val change: suspend World.() -> Unit,
    val read: suspend World.() -> Any?,
    /** Another device's change, for the stream that brings it. */
    val other: Any?,
    val line: suspend World.(value: Any?) -> Unit,
  )

  private fun asset(name: String, field: String, before: Any?, after: Any?, other: Any?, change: suspend World.() -> Unit, line: suspend World.(Any?) -> Unit) =
    Case(name, before, after, change, { value("remote_asset", field, "a") }, other, line)

  private fun exif(field: String, before: Any?, after: Any?, other: Any?, change: suspend World.() -> Unit, line: suspend World.(Any?) -> Unit) =
    Case(field, before, after, change, { value("remote_exif", field, "a", "asset_id") }, other, line)

  private val noon = World.millis(World.NOON)
  private val moved = World.millis("2020-05-06T05:08:09Z")
  private val movedWall = World.millis("2020-05-06T07:08:09Z")

  private val cases = listOf(
    asset("favorite, by the photo", "is_favorite", 0L, 1L, 0L, { db.write { patchFavorites(listOf(id("a")), true, at) } }) { asset("a", favorite = it == 1L) },
    asset("favorite, by the viewer's stream", "is_favorite", 0L, 1L, 0L, { db.write { patchFavorites(listOf(id("a")), true, at) } }) { value -> db.write { setFavorite(id("a"), value == 1L) } },
    asset("archive", "visibility", "timeline", "archive", "locked", { db.write { patchVisibility(listOf(id("a")), "archive", at) } }) { asset("a", visibility = it as String) },
    asset("trash", "deleted_at IS NOT NULL", 0L, 1L, 0L, { db.write { patchTrashed(listOf(id("a")), at) } }) { asset("a", deleted = it == 1L) },
    asset("taken", "created_at", noon, moved, moved + 1_000, { dateTime() }) { asset("a", at = "${java.time.Instant.ofEpochMilli(it as Long)}", local = World.NOON) },
    asset("wall clock", "local_date_time", noon, movedWall, movedWall + 1_000, { dateTime() }) { asset("a", local = "${java.time.Instant.ofEpochMilli(it as Long)}") },
    asset("stack", "stack_id", null, "s", "another", { db.write { patchStacked(id("s"), id(viewer), id("a"), listOf(id("a")), at) } }) { asset("a", stack = it as String?) },
    exif("rating", null, 4L, 2L, { db.write { patchRating(id("a"), 4, at) } }) { exif("a", rating = (it as Long?)?.toInt()) },
    exif("description", null, "mine", "theirs", { db.write { patchDescription(id("a"), "mine", at) } }) { exif("a", description = it as String?) },
    exif("latitude", null, 1.5, 3.5, { location() }) { exif("a", latitude = it as Double?) },
    exif("longitude", null, 2.5, 3.5, { location() }) { exif("a", longitude = it as Double?) },
    exif("date_time_original", null, moved, noon, { dateTime() }) { exif("a", taken = it as Long?) },
    exif("time_zone", null, "UTC+02:00", "UTC+9", { dateTime() }) { exif("a", zone = it as String?) },
    Case(
      "the cover of a stack", "a", "b", { db.write { patchStackCover(id("t"), id("b"), at) } }, { value("stack", "primary_asset_id", "t") }, "c",
    ) { stack("t", it as String) },
    Case(
      "the cover of an album", null, "a", { db.write { patchAlbumCover(id("album"), id("a"), at) } }, { value("remote_album", "thumbnail_asset_id", "album") }, "b",
    ) { cover -> db.write { upsert(RemoteTable.RemoteAlbum, id("album"), "album", "", 0L, 0L, (cover as String?)?.let { id(it) }, true, false, "desc") } },
    Case(
      "out of an album", 1L, 0L, { db.write { patchRemovedFromAlbum(id("album"), listOf(id("a")), at) } },
      { db.read { long("SELECT count(*) FROM remote_album_asset WHERE asset_id = ?1", id("a")) } }, 1L,
    ) { there -> db.write { if (there == 1L) upsert(RemoteTable.RemoteAlbumAsset, id("album"), id("a")) else delete(RemoteTable.RemoteAlbumAsset, id("album"), id("a")) } },
  )

  private suspend fun World.dateTime() = db.write { patchDateTime(listOf(id("a")), moved, movedWall, "UTC+02:00", at) }
  private suspend fun World.location() = db.write { patchLocation(listOf(id("a")), 1.5, 2.5, at) }

  private fun each(block: suspend World.(Case) -> Unit) {
    for (case in cases) world {
      asset("a")
      asset("b")
      exif("a")
      stack("t", "a")
      remoteAlbum("album", "a")
      try {
        assertEquals("given", case.before, case.read(this))
        block(case)
      } catch (e: Throwable) {
        throw AssertionError("${case.name}: ${e.message}", e)
      }
    }
  }

  @Test
  fun `a stream that was under way cannot take it back, and the next one settles it`() = each { case ->
    begin()
    case.change(this)
    assertEquals(case.after, case.read(this))
    case.line(this, case.before)
    assertEquals("from before the change", case.after, case.read(this))
    whole()
    assertEquals(case.after, case.read(this))
    assertTrue("the stream began before it", patches() > 0)
    begin()
    case.line(this, case.after)
    whole()
    assertEquals(case.after, case.read(this))
    assertEquals(0L, patches())
  }

  @Test
  fun `one that begins later brings what another device made of it`() = each { case ->
    begin()
    whole()
    case.change(this)
    begin()
    case.line(this, case.other)
    assertEquals(case.other, case.read(this))
    whole()
    assertEquals(case.other, case.read(this))
    assertEquals(0L, patches())
  }

  @Test
  fun `what another device did in the meantime is not lost, though the server says it only once`() = each { case ->
    begin()
    case.change(this)
    case.line(this, case.other)
    assertEquals("it may be from before", case.after, case.read(this))
    whole()
    begin()
    whole()
    assertEquals(case.other, case.read(this))
    assertEquals(0L, patches())
  }

  @Test
  fun `where nothing was said about it, it stays`() = each { case ->
    begin()
    case.change(this)
    whole()
    begin()
    whole()
    assertEquals(case.after, case.read(this))
    assertEquals(0L, patches())
  }

  @Test
  fun `a stream that breaks off settles nothing`() = each { case ->
    begin()
    case.change(this)
    case.line(this, case.before)
    begin()
    assertEquals(case.after, case.read(this))
    assertTrue(patches() > 0)
    // The next one takes up where that ended, and is whole.
    begin()
    case.line(this, case.other)
    whole()
    assertEquals(case.other, case.read(this))
  }

  @Test
  fun `what is not here is neither changed nor remembered`() = world {
    db.write {
      val gone = listOf(id("not here"))
      patchFavorites(gone, true, at)
      patchVisibility(gone, "archive", at)
      patchTrashed(gone, at)
      patchRestored(gone, at)
      patchDeleted(gone, at)
      patchDateTime(gone, 0, 0, "UTC+00:00", at)
      patchLocation(gone, 0.0, 0.0, at)
      patchRating(gone.single(), 1, at)
      patchDescription(gone.single(), "", at)
    }
    assertEquals(0L, patches())
    asset("not here")
    assertEquals(listOf("not here"), timeline())
  }

  @Test
  fun `a deletion by the server ends it, and so does another account`() = world {
    asset("a")
    asset("b")
    db.write {
      patchFavorites(listOf(id("a"), id("b")), true, at)
      patchRating(id("a"), 1, at)
    }
    db.write { deleteAssets(listOf(id("a"))) }
    assertEquals(1L, patches())
    db.write { wipeRemote() }
    assertEquals(0L, patches())
    assertFalse(db.write { belongsTo(session.account) })
  }

  @Test
  fun `the tables belong to the account whose stream filled them`() = world {
    assertTrue(db.write { belongsTo(session.account) })
    assertFalse(db.write { belongsTo(AccountKey(id("peer"), "here")) })
    assertFalse(db.write { belongsTo(AccountKey(id(viewer), "elsewhere")) })
  }

  // Deleted for good

  @Test
  fun `deleted for good stays away while the server still has it in its trash, until it is gone there`() = world {
    asset("a")
    asset("b")
    begin()
    db.write { patchDeleted(listOf(id("a")), at) }
    assertEquals(listOf("b"), timeline())
    asset("a")
    assertEquals("from before", listOf("b"), timeline())
    whole()
    begin()
    asset("a", deleted = true)
    whole()
    assertEquals(listOf("b"), timeline())
    assertEquals(emptyList<String>(), shows(TimelineScope.Trash))
    db.write { deleteAssets(listOf(id("a"))) }
    assertEquals(0L, patches())
  }

  @Test
  fun `a server that does not delete it shows it in the trash again`() = world {
    asset("a")
    db.write { patchDeleted(listOf(id("a")), at) }
    begin()
    asset("a", deleted = true)
    whole(at + DELETION_TAKES - 1)
    assertEquals(emptyList<String>(), shows(TimelineScope.Trash))
    begin()
    whole(at + DELETION_TAKES)
    assertEquals(listOf("a"), shows(TimelineScope.Trash))
    assertEquals(0L, patches())
  }

  @Test
  fun `one that was taken back is back`() = world {
    asset("a")
    begin()
    db.write { patchDeleted(listOf(id("a")), at) }
    begin()
    asset("a")
    assertEquals(listOf("a"), timeline())
    assertEquals(0L, patches())
  }

  // Stacks, the trash, and the place in the timeline

  @Test
  fun `a stack shows its cover, and unstacked all of it`() = world {
    for (name in listOf("a", "b", "c")) asset(name)
    stack("old", "c")
    asset("c", stack = "old")
    db.write { patchStacked(id("s"), id(viewer), id("b"), listOf(id("b"), id("a"), id("c")), at) }
    assertEquals(listOf("b"), timeline())
    assertEquals("the stack that went into it is gone", null, value("stack", "owner_id", "old"))
    db.write { patchStackCover(id("s"), id("a"), at) }
    assertEquals(listOf("a"), timeline())
    db.write { patchUnstacked(listOf(id("s")), at) }
    assertEquals(setOf("a", "b", "c"), timeline().toSet())
    assertEquals(null, value("stack", "owner_id", "s"))
  }

  @Test
  fun `the date moves the photo to its day, by the wall clock of where it was taken`() = world {
    asset("a", at = "2024-01-01T23:30:00Z")
    asset("b", at = "2024-01-02T12:00:00Z")
    exif("a")
    assertEquals(listOf("b", "a"), timeline())
    db.write { patchDateTime(listOf(id("a")), World.millis("2024-01-02T23:30:00Z"), World.millis("2024-01-03T01:30:00Z"), "UTC+02:00", at) }
    assertEquals(listOf("a", "b"), timeline())
    assertEquals(wallDay(World.millis("2024-01-03T00:00:00Z")).toInt(), snapshot().days[0])
  }

  @Test
  fun `a date another device chose brings its day along`() = world {
    asset("a")
    begin()
    dateTime()
    asset("a", local = "2022-02-02T12:00:00Z")
    whole()
    begin()
    whole()
    assertEquals(wallDay(World.millis("2022-02-02T00:00:00Z")), value("remote_asset", "group_day", "a"))
  }

  @Test
  fun `the trash is emptied and restored whole, of its owner`() = world {
    asset("a", deleted = true)
    asset("b")
    asset("c", owner = "peer", deleted = true)
    val trash = db.write { trashOf(id(viewer)) }
    assertEquals(listOf("a"), trash.map(::nameOf))
    db.write { patchRestored(trash, at) }
    assertEquals(setOf("a", "b"), timeline().toSet())
  }

  @Test
  fun `a device copy stays hidden behind a photo that is archived, locked or in the trash`() = world {
    album("camera", camera = true)
    asset("a")
    file("a", "camera")
    for (visibility in listOf("archive", "locked")) {
      db.write { patchVisibility(listOf(id("a")), visibility, at) }
      assertEquals(emptyList<String>(), timeline())
    }
    db.write { patchVisibility(listOf(id("a")), "timeline", at) }
    db.write { patchTrashed(listOf(id("a")), at) }
    assertEquals(emptyList<String>(), timeline())
    db.write { patchDeleted(listOf(id("a")), at) }
    assertEquals("the server has it no more", 1, timeline().size)
  }

  @Test
  fun `the profile picture`() = world {
    db.write {
      upsert(RemoteTable.AuthUser, id(viewer), "", "", false, false, 0L, "primary", 0L, 0L, null)
      upsert(RemoteTable.User, id(viewer), "", "", false, 0L, "primary")
      patchProfilePicture(id(viewer), 77)
    }
    for (table in listOf("auth_user", "user")) {
      assertEquals(1L, value(table, "has_profile_image", viewer))
      assertEquals(77L, value(table, "profile_changed_at", viewer))
    }
  }

  // Whatever happens

  /**
   * A server whose photos change by this user, here, and by others elsewhere; which streams what changed since the last one, each
   * line as it was when it was read, and the lines late. Two things always hold: what the user did here shows until a stream
   * that began later has come, and after a whole stream with nothing going on both sides are the same.
   */
  @Test
  fun `whatever comes when, nothing reverts what the user did, and both sides end the same`() {
    var streams = 0
    var masked = 0
    for (seed in 1L..150L) world {
      val random = SplittableRandom(seed)
      val names = List(4) { "asset $it" }
      class Server(var favorite: Boolean = false, var visibility: String = "timeline", var deleted: Boolean = false, var version: Int = 0)
      val server = names.associateWith { Server() }
      var versions = 1
      var acknowledged = 0
      /** Name and field to what it was set to, and the number of the stream it was set in. */
      val wanted = HashMap<Pair<String, String>, Pair<Any, Int>>()
      var running: ArrayDeque<Pair<String, Server>>? = null
      var number = 0
      var upTo = 0
      fun touch(name: String) {
        server.getValue(name).version = versions++
      }
      names.forEach { touch(it) }

      suspend fun check() {
        for ((what, value) in wanted) {
          val (name, field) = what
          if (value.second < number) continue
          val here = value("remote_asset", field, name)
          assertEquals("seed $seed: $what", value.first, if (field == "deleted_at") here != null else if (field == "is_favorite") here == 1L else here)
        }
      }

      suspend fun deliver(line: Pair<String, Server>) {
        val (name, row) = line
        wanted.entries.removeIf { it.key.first == name && it.value.second < number }
        if (wanted.keys.any { it.first == name }) masked++
        asset(name, favorite = row.favorite, visibility = row.visibility, deleted = row.deleted)
      }

      suspend fun stream() {
        begin()
        number++
        streams++
        upTo = versions
        running = ArrayDeque(names.filter { server.getValue(it).version > acknowledged }.map { name -> name to server.getValue(name).let { Server(it.favorite, it.visibility, it.deleted) } })
      }

      suspend fun finish() {
        while (running!!.isNotEmpty()) deliver(running!!.removeFirst())
        acknowledged = upTo - 1
        whole()
        wanted.entries.removeIf { it.value.second < number }
        running = null
      }

      stream()
      finish()
      repeat(60) {
        val name = names[random.nextInt(names.size)]
        val row = server.getValue(name)
        when (random.nextInt(8)) {
          0, 1 -> if (running == null) stream()
          2 -> if (running != null) finish()
          3 -> running?.removeFirstOrNull()?.let { deliver(it) }
          4 -> {
            // Another device.
            when (random.nextInt(3)) {
              0 -> row.favorite = !row.favorite
              1 -> row.visibility = if (row.visibility == "timeline") "archive" else "timeline"
              else -> row.deleted = !row.deleted
            }
            touch(name)
          }
          else -> when (random.nextInt(3)) {
            0 -> {
              row.favorite = random.nextBoolean()
              db.write { patchFavorites(listOf(id(name)), row.favorite, at) }
              wanted[name to "is_favorite"] = row.favorite to number
            }
            1 -> {
              row.visibility = if (random.nextBoolean()) "archive" else "timeline"
              db.write { patchVisibility(listOf(id(name)), row.visibility, at) }
              wanted[name to "visibility"] = row.visibility to number
            }
            else -> {
              row.deleted = random.nextBoolean()
              db.write { if (row.deleted) patchTrashed(listOf(id(name)), at) else patchRestored(listOf(id(name)), at) }
              wanted[name to "deleted_at"] = row.deleted to number
            }
          }.also { touch(name) }
        }
        check()
      }
      if (running != null) finish()
      stream()
      finish()
      for ((name, row) in server) {
        assertEquals("seed $seed: $name", listOf<Any?>(row.favorite, row.visibility, row.deleted), listOf(value("remote_asset", "is_favorite", name) == 1L, value("remote_asset", "visibility", name), value("remote_asset", "deleted_at", name) != null))
      }
      assertEquals(0L, patches())
    }
    assertTrue("$streams streams", streams > 1_000)
    assertTrue("$masked lines against a change", masked > 300)
  }

}
