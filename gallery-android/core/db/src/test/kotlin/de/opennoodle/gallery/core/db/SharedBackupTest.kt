package de.opennoodle.gallery.core.db

import de.opennoodle.gallery.core.api.AlbumSelection
import de.opennoodle.gallery.core.api.BackupCounts
import de.opennoodle.gallery.core.api.BackupSummary
import de.opennoodle.gallery.core.api.BackupWork
import de.opennoodle.gallery.core.api.FileMark
import de.opennoodle.gallery.core.api.JournalMarks
import de.opennoodle.gallery.core.api.MarkedFile
import de.opennoodle.gallery.core.api.SelectedPart
import de.opennoodle.gallery.core.api.ServerCopy
import de.opennoodle.gallery.core.db.World.Companion.sha1
import de.opennoodle.gallery.core.model.DeviceKey
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.coroutineScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The setting that leaves out what others already share with the user (#1455). The rules and most rows are those of PR 1536's matrix. */
class SharedBackupTest {
  /** How somebody else's photo gets to the viewer, if it does, and whether it then shows in their timeline. */
  private enum class Way(val shows: Boolean, val make: suspend World.(String) -> Unit) {
    Partner(true, { partner("other") }),
    PartnerNotInTimeline(false, { partner("other", inTimeline = false) }),

    /** The viewer shares with them, they do not share back. */
    PartnerTheOtherWay(false, { db.write { upsert(RemoteTable.Partner, id(viewer), id("other"), true) } }),
    Nobody(false, { }),
    Space(true, { member("space"); inSpace("space", it) }),
    SpaceHidden(false, { member("space", shown = false); inSpace("space", it) }),
    SpaceOfOthers(false, { member("space", user = "somebody"); inSpace("space", it) }),
    SpaceAlbum(true, { member("space"); linkAlbum("space", "album"); inAlbum("album", it) }),
    SpaceAlbumOffThePage(true, { member("space"); linkAlbum("space", "album", shown = false); inAlbum("album", it) }),
    SpaceAlbumHidden(false, { member("space"); linkAlbum("space", "album"); inAlbum("album", it); hide("space", "album") }),
    SpaceAlbumHiddenByAnother(true, { member("space"); linkAlbum("space", "album"); inAlbum("album", it); hide("space", "album", user = "other") }),
    SpaceAlbumInHiddenSpace(false, { member("space", shown = false); linkAlbum("space", "album"); inAlbum("album", it) }),
    SpaceLibrary(true, { member("space"); linkLibrary("space", "library") }),
    SpaceLibraryHidden(false, { member("space", shown = false); linkLibrary("space", "library") }),
    OneSpaceOfTwoHidden(true, { member("space", shown = false); inSpace("space", it); member("second"); inSpace("second", it) }),
    HiddenSpaceOfAPartner(true, { partner("other"); member("space", shown = false); inSpace("space", it) }),
  }

  private enum class State(val shows: Boolean, val visibility: String = "timeline", val deleted: Boolean = false) {
    Timeline(true), Archived(false, "archive"), Locked(false, "locked"), Hidden(false, "hidden"), Trashed(false, deleted = true)
  }

  private enum class Own(val copy: ServerCopy, val visibility: String = "timeline", val deleted: Boolean = false) {
    None(ServerCopy.None), Shown(ServerCopy.Untrashed), Archived(ServerCopy.Untrashed, "archive"), Locked(ServerCopy.Locked, "locked"),
    Trashed(ServerCopy.Trashed, deleted = true),
  }

  private suspend fun World.skip(on: Boolean = true) = db.write { skipShared(session.account, on) }

  private suspend fun World.candidates() = (db.read { backupWork(session, limit = 100) } as BackupWork.Page).items.map { fileName(it.row.low) }

  private suspend fun World.counts() = (db.read { backupSummary(session) } as BackupSummary.Known).counts

  private suspend fun World.part(part: SelectedPart) = db.read { selectedFiles(session, null, 100, part) }.map { fileName(it.item.row.low) }

  private val key = DeviceKey("external_primary", "v1", 100)

  private fun case(way: Way, state: State = State.Timeline, own: Own = Own.None, block: suspend World.(String) -> Unit) = world {
    completeSync()
    album("camera", AlbumSelection.Selected)
    file("photo", "camera", checksum = "same")
    asset("theirs", owner = "other", checksum = "same", visibility = state.visibility, deleted = state.deleted, library = "library".takeIf { "Library" in way.name })
    way.make(this, "theirs")
    if (own != Own.None) asset("mine", checksum = "same", visibility = own.visibility, deleted = own.deleted)
    block("$way, $state, own $own")
  }

  /** Every way, state and own copy, with the setting on and off. */
  @Test
  fun `only what shows in the timeline and is nobody's copy but theirs is left out`() {
    for (way in Way.entries) for (state in State.entries) for (own in Own.entries) case(way, state, own) { name ->
      for (on in listOf(false, true)) {
        skip(on)
        val isShared = on && way.shows && state.shows && own == Own.None
        val isWork = own == Own.None && !isShared
        val facts = DatabaseBackupFacts(db)
        assertEquals("$name, $on", if (isWork) listOf("photo") else emptyList(), candidates())
        assertEquals("$name, $on", isWork, facts.isWork(session, key))
        val file = facts.files(session, listOf(key)).single()
        assertEquals("$name, $on", isShared to own.copy, file.isShared to file.copy)
        assertEquals("$name, $on", if (isShared) listOf("photo") else emptyList(), part(SelectedPart.Shared))
        assertEquals("$name, $on", if (isWork) listOf("photo") else emptyList(), part(SelectedPart.Waiting))
        val (counts, marked) = facts.marked(session, JournalMarks(listOf(sha1("same")), listOf(MarkedFile(key))))!!
        val expected = BackupCounts(
          total = if (isShared) 0 else 1, backedUp = if (own.copy == ServerCopy.Untrashed || own.copy == ServerCopy.Locked) 1 else 0,
          inServerTrash = if (own == Own.Trashed) 1 else 0, waiting = if (isWork) 1 else 0, hashing = 0, unreadable = 0, unsupported = 0,
          shared = if (isShared) 1 else 0,
        )
        assertEquals("$name, $on", expected, counts)
        assertEquals("$name, $on", listOf(expected.waiting) to listOf(expected.shared), marked.bySha1 to marked.shared)
        assertEquals("$name, $on", listOf(if (isWork) FileMark.Waiting else FileMark.Other), marked.byFile)
      }
    }
  }

  /** The rule is written once for the whole timeline and once for one photo. */
  @Test
  fun `what is left out is what the timeline shows of others`() {
    for (way in Way.entries) for (state in State.entries) case(way, state) { name ->
      skip()
      assertEquals(name, "theirs" in timeline(), part(SelectedPart.Shared).isNotEmpty())
    }
  }

  @Test
  fun `a stack counts through its cover`() = world {
    completeSync()
    skip()
    partner("other")
    album("camera", AlbumSelection.Selected)
    for (name in listOf("cover", "under", "flat")) file(name, "camera", checksum = name)
    asset("their cover", owner = "other", checksum = "cover", stack = "stack")
    asset("their under", owner = "other", checksum = "under", stack = "stack")
    stack("stack", "their cover", owner = "other")
    asset("their flat", owner = "other", checksum = "flat", stack = "coverless")
    stack("coverless", "not here", owner = "other")
    assertEquals(listOf("flat", "cover"), part(SelectedPart.Shared))
    assertEquals(listOf("under"), candidates())
  }

  /** Nothing else has to happen: the plan is derived. */
  @Test
  fun `a photo is work again once it is not shared any more`() {
    val ends = mapOf<Way, List<suspend World.() -> Unit>>(
      Way.Partner to listOf(
        { db.write { delete(RemoteTable.Partner, id("other"), id(viewer)) } }, { partner("other", inTimeline = false) }, { deleteAsset("theirs") },
        { asset("theirs", owner = "other", checksum = "same", deleted = true) }, { asset("theirs", owner = "other", checksum = "same", visibility = "archive") },
        { skip(false) },
      ),
      Way.Space to listOf(
        { db.write { delete(RemoteTable.SharedSpaceMember, id("space"), id(viewer)) } }, { member("space", shown = false) },
        { db.write { delete(RemoteTable.SharedSpaceAsset, id("space"), id("theirs")) } },
      ),
      Way.SpaceAlbum to listOf({ hide("space", "album") }, { db.write { delete(RemoteTable.SharedSpaceAlbumLink, id("space"), id("album")) } }),
      Way.SpaceLibrary to listOf({ db.write { delete(RemoteTable.SharedSpaceLibrary, id("space"), id("library")) } }),
    )
    for ((way, all) in ends) all.forEachIndexed { i, end ->
      case(way) {
        skip()
        assertEquals("$way $i", emptyList<String>(), candidates())
        end()
        assertEquals("$way $i", listOf("photo"), candidates())
        assertEquals("$way $i", 0, counts().shared)
      }
    }
  }

  @Test
  fun `the setting is off, belongs to one account and is not lost with a reset`() = world {
    val facts = DatabaseBackupFacts(db)
    val other = session.account.copy(local = "elsewhere")
    assertFalse(facts.skipsShared(session.account).first())
    facts.skipShared(session.account, true)
    assertTrue(facts.skipsShared(session.account).first())
    assertFalse(facts.skipsShared(other).first())
    db.write { beginReset() }
    assertTrue(facts.skipsShared(session.account).first())
    facts.skipShared(session.account, false)
    assertFalse(facts.skipsShared(session.account).first())
  }

  /** Whoever plans hears of it: of the setting, and of whatever begins or ends the sharing. */
  @Test
  fun `the setting and the sharing are changes`() {
    val changes = listOf<suspend World.() -> Unit>(
      { skip() }, { partner("another") }, { member("space") }, { inSpace("space", "theirs") }, { inAlbum("album", "theirs") },
      { linkAlbum("space", "album") }, { hide("space", "album") }, { linkLibrary("space", "library") }, { stack("stack", "theirs", "other") },
    )
    changes.forEachIndexed { i, change ->
      case(Way.Nobody) {
        val seen = java.util.concurrent.atomic.AtomicInteger()
        coroutineScope {
          val job = launch { DatabaseBackupFacts(db).changes.take(2).collect { seen.incrementAndGet() } }
          while (seen.get() == 0) kotlinx.coroutines.delay(1)
          change()
          kotlinx.coroutines.withTimeoutOrNull(5_000) { job.join() } ?: job.cancel()
        }
        assertEquals("change $i", 2, seen.get())
      }
    }
  }

  /** Only what waits: neither a type the server does not take nor a file that has no bytes yet is called shared. */
  @Test
  fun `unsupported, unreadable and unhashed files stay what they are`() = world {
    completeSync()
    skip()
    partner("other")
    album("camera", AlbumSelection.Selected)
    asset("theirs", owner = "other", checksum = "scan")
    file("scan", "camera", checksum = "scan", extension = ".djvu")
    file("unhashed", "camera", checksum = null)
    val broken = file("broken", "camera", checksum = null)
    db.write {
      execute("UPDATE device_asset SET state = 'unreadable' WHERE row_key = ?1", broken)
      acceptTypes(session.account, setOf(".jpg"))
    }
    assertEquals(BackupCounts(2, 0, 0, 1, 1, 1, 1, 0), counts())
    assertEquals(emptyList<String>(), part(SelectedPart.Shared))
  }
}
