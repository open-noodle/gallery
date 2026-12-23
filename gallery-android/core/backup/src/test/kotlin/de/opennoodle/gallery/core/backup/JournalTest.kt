package de.opennoodle.gallery.core.backup

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import de.opennoodle.gallery.core.api.Backoff
import de.opennoodle.gallery.core.api.DeviceAlbumId
import de.opennoodle.gallery.core.api.DeviceFileType
import de.opennoodle.gallery.core.api.FileVersion
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.DeviceKey
import de.opennoodle.gallery.core.model.RemoteId
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class JournalTest {
  @get:Rule val folder = TemporaryFolder()
  private val driver = BundledSQLiteDriver()
  private val file by lazy { File(folder.root, "backup.sqlite") }
  private val me = AccountKey(RemoteId(1, 1), "here")
  private val you = AccountKey(RemoteId(2, 2), "here")
  private val photo = Source.Device(DeviceKey("external", "v1", 7))
  private val ofFile = FileVersion(10, 20, 3)
  private val sha1 = Sha1(ByteArray(20) { 1 })
  private val other = Sha1(ByteArray(20) { 2 })
  private val remote = RemoteId(9, 9)

  private fun journal(block: suspend Journal.() -> Unit) = runBlocking {
    val journal = Journal.open(driver, file.path)
    try {
      journal.block()
    } finally {
      journal.close()
    }
  }

  private fun accepted(sha1: Sha1 = this.sha1, relation: Relation = Relation.Same, trashed: Boolean = false) = Accepted(sha1, remote, relation, trashed, 5, 4, null)

  private fun same(now: Long) = { _: Int, _: Int -> now }

  @Test
  fun `the schema as it shipped`() = journal {
    close()
    val connection = driver.open(file.path)
    val sql = connection.prepare("SELECT name FROM sqlite_schema WHERE type = 'table' AND name NOT LIKE 'sqlite_%' ORDER BY name").use { buildList { while (it.step()) add(it.getText(0)) } }
    assertEquals(listOf("accepted", "account", "album_added", "album_link", "attempt", "followup", "install", "manual", "run", "watch"), sql)
    assertEquals(6L, connection.prepare("PRAGMA user_version").use { it.step(); it.getLong(0) })
    connection.close()
    // Editing a script that has shipped leaves installations behind: add another one.
    for ((i, shipped) in listOf(SCHEMA_1, SCHEMA_2, SCHEMA_3, SCHEMA_4, SCHEMA_5, SCHEMA_6).withIndex()) {
      val digest = Sha1(Sha1.digest().digest(JournalDatabase.script(i + 1).encodeToByteArray())).hex
      assertEquals("schema/${i + 1}.sql was changed", shipped, digest)
    }
  }

  @Test
  fun `a journal of version 1 keeps all it has`() {
    driver.open(file.path).apply {
      val script = JournalDatabase.script(1).lineSequence().map { it.substringBefore("--").trimEnd() }.filter { it.isNotBlank() }.joinToString("\n")
      for (sql in script.split(";").map { it.trim() }.filter { it.isNotEmpty() } + listOf(
        "INSERT INTO account (id, user_id, local, enabled, mobile_videos) VALUES (1, x'00000000000000010000000000000001', 'here', 1, 1)",
        "INSERT INTO attempt VALUES (1, 'external', 'v1', 7, 10, 20, NULL, 'r', 'failed', 2, 0, 5, 6, 'Failed', NULL)",
        "PRAGMA user_version = 1",
      )) prepare(sql).use { while (it.step()) continue }
      close()
    }
    journal {
      assertEquals(BackupSettings(true, NetworkRules(videosOnMobileData = true), chargingOnly = false, delaySeconds = 30, pausedUntil = null), settingsNow(me))
      assertEquals(photo, attempts(me).single().source)
      assertEquals(Watch(), watch())
      assertEquals(emptyList<BackgroundRun>(), runs(me, 10))
    }
  }

  /**
   * Version 4 wrote what the user left out without a try as a failure the phone could not read, also when they kept a photo the
   * server deleted. Those say nothing failed now; real failures stay as they were.
   */
  @Test
  fun `a journal of version 4 no longer says a photo left out without a try could not be read`() {
    driver.open(file.path).apply {
      val scripts = (1..4).joinToString("\n") { JournalDatabase.script(it) }
      val statements = scripts.lineSequence().map { it.substringBefore("--").trimEnd() }.filter { it.isNotBlank() }.joinToString("\n")
      for (sql in statements.split(";").map { it.trim() }.filter { it.isNotEmpty() } + listOf(
        "INSERT INTO account (id, user_id, local) VALUES (1, x'00000000000000010000000000000001', 'here')",
        // As ignore() wrote it, left out at 5, and once more after a try again.
        "INSERT INTO attempt VALUES (1, 'external', 'v1', 7, 10, 20, NULL, '', 'failed', 1, 0, 5, 5, 'Unreadable', NULL, 1)",
        "INSERT INTO attempt VALUES (1, 'external', 'v1', 8, 10, 20, NULL, '', 'failed', 1, 0, 0, 0, 'Unreadable', NULL, 1)",
        // Failures that were real, one of them left out, and one that could not be read, tried again by the user.
        "INSERT INTO attempt VALUES (1, 'external', 'v1', 9, 10, 20, NULL, 'r', 'failed', 2, 0, 5, 6000, 'toolarge', '413', 1)",
        "INSERT INTO attempt VALUES (1, 'external', 'v1', 10, 10, 20, NULL, '', 'failed', 1, 0, 0, 0, 'unreadable', NULL, 0)",
        "PRAGMA user_version = 4",
      )) prepare(sql).use { while (it.step()) continue }
      close()
    }
    journal {
      val byId = attempts(me).associateBy { (it.source as Source.Device).key.id }
      assertEquals(listOf(null, null, AttemptError.TooLarge, AttemptError.Unreadable), listOf(7L, 8L, 9L, 10L).map { byId.getValue(it).error })
      assertEquals(listOf(true, true, true, false), listOf(7L, 8L, 9L, 10L).map { byId.getValue(it).ignored })
      assertEquals("nothing was kept off by version 4", false, byId.values.any { it.keptOff })
    }
  }

  @Test
  fun `a photo kept off the server is left out without a failure, and is not any more once tried again`() = journal {
    val left = Source.Device(DeviceKey("external", "v1", 8))
    ignore(me, listOf(photo to ofFile), 5, keptOff = true)
    ignore(me, listOf(left to ofFile), 5)
    val (kept, plain) = attempts(me, listOf(photo, left)).map { it!! }
    assertEquals(listOf(true, true, null), listOf(kept.ignored, kept.keptOff, kept.error))
    assertEquals(listOf(true, false, null), listOf(plain.ignored, plain.keptOff, plain.error))
    retry(me, listOf(photo))
    assertEquals(false to false, attempts(me, listOf(photo)).single()!!.let { it.ignored to it.keptOff })
  }

  @Test
  fun `what ran is kept, with what ended it, and not for ever`() = journal {
    val first = runBegan(me, RunKind.Upload, "active", 100)
    assertNull(runs(me, 1).single().end)
    runEnded(first, RunEnd(RunEnded.Stopped, "10"), 3, 1, 200)
    runEnded(first, RunEnd(RunEnded.Done), 0, 0, 300)
    assertEquals("the first end counts", BackgroundRun(first, RunKind.Upload, 100, "active", 200, RunEnd(RunEnded.Stopped, "10"), 3, 1), runs(me, 1).single())
    val dead = runBegan(me, RunKind.Transfer, "", 400)
    val alive = runBegan(me, RunKind.Upload, "", 500)
    runsDied(500, 450, "LowMemory")
    assertEquals(listOf(null, RunEnd(RunEnded.Died, "LowMemory")), runs(me, 2).map { it.end })
    assertEquals(listOf(alive, dead), runs(me, 2).map { it.id })
    assertEquals(450L, runs(me, 2)[1].endedAt)
    runsDied(501, 1, null)
    assertEquals("not before it began", 500L, runs(me, 1).single().endedAt)
    assertEquals(emptyList<BackgroundRun>(), runs(you, 10))
    repeat(600) { runBegan(me, RunKind.Upload, "", it.toLong()) }
    assertTrue(runs(me, 1_000).size in 500..502)
  }

  @Test
  fun `the watch, the good times and the pause survive`() {
    journal {
      watch { Watch(5, 6, Interruption(7, InterruptedBy.ForceStop)) }
      good(me, 9)
      choose(me, BackupSettings(true, NetworkRules(true, false), true, 600))
      pause(me, 77)
    }
    journal {
      assertEquals(Watch(5, 6, Interruption(7, InterruptedBy.ForceStop)), watch())
      watch { it.copy(interruption = null, armedAt = null) }
      assertEquals(Watch(null, 6, null), watch())
      assertEquals(9L to null, goodAt(me) to goodAt(you))
      assertEquals(BackupSettings(true, NetworkRules(true, false), true, 600, 77), settingsNow(me))
      pause(me, null)
      assertNull(settingsNow(me).pausedUntil)
    }
  }

  @Test
  fun `a journal of a later version is not touched`() {
    journal { }
    driver.open(file.path).apply {
      prepare("PRAGMA user_version = 99").use { it.step() }
      close()
    }
    assertThrows(IllegalStateException::class.java) { journal { } }
    driver.open(file.path).apply {
      assertEquals(99L, prepare("PRAGMA user_version").use { it.step(); it.getLong(0) })
      close()
    }
  }

  @Test
  fun `it names the device once and for ever`() {
    var id = ""
    journal { id = deviceId() }
    journal { assertEquals(id, deviceId()) }
  }

  @Test
  fun `a try and what becomes of it`() = journal {
    assertEquals(listOf(null), attempts(me, listOf(photo)))
    sending(me, photo, ofFile, sha1, "r1")
    assertEquals(Attempt(photo, ofFile.copy(generation = 0), sha1, "r1", AttemptPhase.Sending, 0, 0, 0, 0, null, null), attempts(me).single())
    failed(me, photo, ofFile, sha1, AttemptPhase.Failed, AttemptError.TooLarge, "413", 100) { tries, changes -> 1_000L * tries + changes }
    assertEquals(Attempt(photo, ofFile.copy(generation = 0), sha1, "r1", AttemptPhase.Failed, 1, 0, 100, 1_100, AttemptError.TooLarge, "413"), attempts(me).single())
    sending(me, photo, ofFile, sha1, "r2")
    failed(me, photo, ofFile, sha1, AttemptPhase.Checking, AttemptError.Failed, null, 200) { tries, _ -> 1_000L * tries }
    assertEquals(listOf(2, 2_200L, AttemptPhase.Checking), attempts(me).single().let { listOf(it.tries, it.nextAt, it.phase) })
  }

  @Test
  fun `another version starts over, except for how often it changed`() = journal {
    sending(me, photo, ofFile, sha1, "r1")
    failed(me, photo, ofFile, sha1, AttemptPhase.Failed, AttemptError.Changed, null, 1, same(1))
    failed(me, photo, ofFile, sha1, AttemptPhase.Failed, AttemptError.Failed, null, 1, same(1))
    assertEquals(2 to 1, attempts(me).single().let { it.tries to it.changes })
    val edited = ofFile.copy(size = 11)
    sending(me, photo, edited, other, "r2")
    assertEquals(0 to 1, attempts(me).single().let { it.tries to it.changes })
    failed(me, photo, edited, other, AttemptPhase.Failed, AttemptError.Changed, null, 1, same(1))
    assertEquals(1 to 2, attempts(me).single().let { it.tries to it.changes })
    assertEquals(other, attempts(me).single().sha1)
  }

  @Test
  fun `what was being sent when the process ended has to be asked about`() {
    journal { sending(me, photo, ofFile, sha1, "r1") }
    journal {
      recover(me, 50)
      assertEquals(listOf(AttemptPhase.Checking, 1, 50L), attempts(me).single().let { listOf(it.phase, it.tries, it.nextAt) })
      recover(me, 60)
      assertEquals("once", 1, attempts(me).single().tries)
    }
  }

  @Test
  fun `a photo with which the process ends time and again lets others go first`() = journal {
    val waits = (1..5).map { i ->
      sending(me, photo, ofFile, sha1, "r$i")
      recover(me, 1_000)
      attempts(me).single().nextAt - 1_000
    }
    assertEquals(listOf(0L, 0L, 5_000L, 20_000L, 80_000L), waits)
  }

  @Test
  fun `one that was withdrawn is asked about and nothing is held against it`() = journal {
    sending(me, photo, ofFile, sha1, "r1")
    withdrawn(me, photo)
    assertEquals(listOf(AttemptPhase.Checking, 0, null), attempts(me).single().let { listOf(it.phase, it.tries, it.error) })
    failed(me, photo, ofFile, sha1, AttemptPhase.Failed, AttemptError.Rejected, null, 1, same(1))
    withdrawn(me, photo)
    assertEquals("only what was on its way", AttemptPhase.Failed, attempts(me).single().phase)
  }

  @Test
  fun `tries of long ago are forgotten, unless they are under way or still to come`() = journal {
    sending(me, photo, ofFile, sha1, "r")
    prune(me, 1_000)
    assertEquals(1, attempts(me).size)
    failed(me, photo, ofFile, sha1, AttemptPhase.Failed, AttemptError.Failed, null, 10, same(1_000))
    prune(me, 1_000)
    assertEquals("its time is still to come", 1, attempts(me).size)
    prune(you, 5_000)
    assertEquals(1, attempts(me).size)
    prune(me, 5_000)
    assertEquals(0, attempts(me).size)
  }

  @Test
  fun `a try of which nobody knows whether the server has it is not forgotten, though it has no time`() = journal {
    sending(me, photo, ofFile, sha1, "r")
    withdrawn(me, photo)
    prune(me, 5_000)
    assertEquals(listOf(AttemptPhase.Checking), attempts(me).map { it.phase })
    failed(me, photo, ofFile, sha1, AttemptPhase.Checking, AttemptError.Failed, null, 10, same(1_000))
    prune(me, 5_000)
    assertEquals(1, attempts(me).size)
  }

  @Test
  fun `accepting ends the try and writes down what is left to do, or none of it`() = journal {
    sending(me, photo, ofFile, sha1, "r1")
    accept(me, accepted(), listOf(photo), listOf(Followup.Stack(other), Followup.Remember(photo.key)))
    assertEquals(emptyList<Attempt>(), attempts(me))
    assertEquals(accepted(), accepted(me).single())
    assertEquals(listOf(accepted(), null), accepted(me, listOf(sha1, other)))
    assertEquals(listOf(Followup.Stack(other), Followup.Remember(photo.key)), followups(me).map { it.what })
    assertEquals(setOf(remote), followups(me).map { it.remote }.toSet())
    // Accepted again, as after a death between the answer and the disk.
    accept(me, accepted(), listOf(photo), listOf(Followup.Stack(other), Followup.Remember(photo.key)))
    assertEquals(2, followups(me).size)
  }

  @Test
  fun `when the server last took something from this phone, for this account alone`() = journal {
    assertNull(lastAcceptedAt(me))
    accept(me, accepted().copy(acceptedAt = 30), emptyList(), emptyList())
    accept(me, accepted(other).copy(acceptedAt = 50), emptyList(), emptyList())
    accept(you, accepted(Sha1(ByteArray(20) { 3 })).copy(acceptedAt = 90), emptyList(), emptyList())
    assertEquals(50L, lastAcceptedAt(me))
    assertEquals(90L, lastAcceptedAt(you))
  }

  @Test
  fun `what is left to do is done, or tried later`() = journal {
    val album = Followup.Add(Destination.Album(RemoteId(3, 3)))
    val space = Followup.Add(Destination.Space(RemoteId(3, 3)))
    accept(me, accepted(), emptyList(), listOf(album, space))
    val (first, second) = followups(me)
    assertEquals(listOf(album, space), listOf(first.what, second.what))
    followupFailed(first.row, 10, 20)
    followupDone(second.row)
    assertEquals(listOf(first.copy(tries = 1, failedAt = 10, nextAt = 20)), followups(me))
  }

  @Test
  fun `accepted bytes are settled, looked at, and missed`() = journal {
    accept(me, accepted(relation = Relation.Unknown), emptyList(), emptyList())
    resolve(me, sha1, Relation.Other, true)
    absent(me, listOf(sha1), 77)
    assertEquals(accepted(relation = Relation.Other, trashed = true).copy(absentAt = 77), accepted(me).single())
    accept(me, accepted(), emptyList(), emptyList())
    assertNull("accepted anew", accepted(me).single().absentAt)
    settled(me, listOf(sha1, other))
    assertEquals(emptyList<Accepted>(), accepted(me))
  }

  @Test
  fun `requests are kept in their order, and one for the same file is one with all destinations`() = journal {
    val a = Destination.Album(RemoteId(3, 3))
    val b = Destination.Space(RemoteId(4, 4))
    val file = ManualFile(photo.key, null, "a.jpg", DeviceFileType.Video, 5, listOf(a))
    val (first) = request(me, listOf(file))
    val (shared, twin) = request(me, List(2) { ManualFile(null, "/copy", "b.jpg", DeviceFileType.Image, 6, emptyList()) })
    assertEquals(listOf(first.id), request(me, listOf(file.copy(destinations = listOf(b, a)))).map { it.id })
    val all = manual(me)
    assertEquals(listOf(first.id, shared.id, twin.id), all.map { it.id })
    assertEquals(ManualRequest(first.id, photo, null, "a.jpg", DeviceFileType.Video, 5, listOf(a, b), false, null, null), all[0])
    assertEquals(Source.Shared(shared.id), all[1].source)
    assertNotEquals("two shared files are two", all[1].source, all[2].source)
    assertEquals("/copy", all[1].path)
    manualFailed(me, photo, AttemptError.Rejected, "no").single().let { assertEquals(listOf(true, AttemptError.Rejected, "no"), listOf(it.failed, it.error, it.detail)) }
    request(me, listOf(file))
    assertFalse("asked for again", manual(me)[0].failed)
    assertEquals(listOf(shared.id), cancelManual(me, listOf(shared.id, 999)).map { it.id })
    assertEquals(listOf(first.id, twin.id), manual(me).map { it.id })
  }

  @Test
  fun `accepting answers requests and passes on where they were to go, unless it is in the trash`() = journal {
    val album = Destination.Album(RemoteId(3, 3))
    for (trashed in listOf(false, true)) {
      request(me, listOf(ManualFile(photo.key, null, "a.jpg", DeviceFileType.Image, 5, listOf(album))))
      assertEquals(1, accept(me, accepted(trashed = trashed), listOf(photo), emptyList()).size)
      assertEquals(emptyList<ManualRequest>(), manual(me))
      assertEquals(if (trashed) emptyList() else listOf<Followup>(Followup.Add(album)), followups(me).map { it.what })
      followups(me).forEach { followupDone(it.row) }
    }
  }

  @Test
  fun `asking for a photo ends its pause`() = journal {
    sending(me, photo, ofFile, sha1, "r")
    failed(me, photo, ofFile, sha1, AttemptPhase.Failed, AttemptError.Failed, null, 1_000, same(50_000))
    request(me, listOf(ManualFile(photo.key, null, "a.jpg", DeviceFileType.Image, 5, emptyList())))
    assertTrue(attempts(me).single().let { Backoff.isDue(1_001, it.failedAt, it.nextAt) })
    failed(me, photo, ofFile, sha1, AttemptPhase.Failed, AttemptError.Failed, null, 1_000, same(50_000))
    retryFailed(me)
    assertTrue(attempts(me).single().let { Backoff.isDue(1_001, it.failedAt, it.nextAt) })
  }

  @Test
  fun `nothing of one account is another's`() = journal {
    sending(me, photo, ofFile, sha1, "r")
    accept(me, accepted(other), emptyList(), listOf(Followup.Remember(photo.key)))
    request(me, listOf(ManualFile(photo.key, null, "a.jpg", DeviceFileType.Image, 5, emptyList())))
    choose(me, BackupSettings(true, NetworkRules(true, false)))
    val before = listOf(attempts(me), accepted(me), followups(me), manual(me), settingsNow(me))
    for (account in listOf(you, me.copy(local = "another sign-in"))) {
      assertEquals(listOf(emptyList<Any>(), emptyList<Any>(), emptyList<Any>(), emptyList<Any>(), BackupSettings()), listOf(attempts(account), accepted(account), followups(account), manual(account), settingsNow(account)))
      recover(account, 1)
      retryFailed(account)
      settled(account, listOf(other))
      absent(account, listOf(other), 5)
      resolve(account, other, Relation.Other, true)
      withdrawn(account, photo)
      forget(account, photo)
      cancelManual(account, manual(me).map { it.id })
      manualFailed(account, photo, AttemptError.Gone, null)
      choose(account, BackupSettings(false))
      assertEquals(before, listOf(attempts(me), accepted(me), followups(me), manual(me), settingsNow(me)))
    }
    forget(me, photo)
    assertEquals(emptyList<Attempt>(), attempts(me))
  }

  @Test
  fun `choices are kept and told`() = journal {
    assertEquals(BackupSettings(), settings(me).first())
    val chosen = BackupSettings(true, NetworkRules(photosOnMobileData = true, videosOnMobileData = true))
    choose(me, chosen)
    assertEquals(chosen, settings(me).first())
  }

  @Test
  fun `syncing albums is off unless chosen`() = journal {
    assertFalse(settingsNow(me).syncAlbums)
    choose(me, BackupSettings(syncAlbums = true))
    assertTrue(settingsNow(me).syncAlbums)
    assertFalse(settingsNow(you).syncAlbums)
  }

  @Test
  fun `a link is kept, lost with its album, and made again only when the user chooses`() = journal {
    val trips = DeviceAlbumId("external", "7")
    val album = RemoteId(3, 3)
    link(me, AlbumLink(trips, album, "Trips"))
    added(me, album, listOf(remote))
    assertEquals(listOf(AlbumLink(trips, album, "Trips")), links(me))
    assertEquals(emptyList<AlbumLink>(), links(you))
    assertEquals(setOf(remote), addedTo(me, album))
    unlink(me, listOf(album))
    assertEquals(listOf(AlbumLink(trips, null, "Trips")), links(me))
    assertEquals(emptySet<RemoteId>(), addedTo(me, album))
    relink(me)
    assertEquals(emptyList<AlbumLink>(), links(me))
  }

  @Test
  fun `an album follow-up that was done is remembered as added, one given up is not`() = journal {
    val album = RemoteId(3, 3)
    accept(me, accepted(), emptyList(), listOf(Followup.Add(Destination.Album(album))))
    followupDone(followups(me).single().row, added = true)
    assertEquals(setOf(remote), addedTo(me, album))
    accept(me, accepted(other).copy(id = RemoteId(8, 8)), emptyList(), listOf(Followup.Add(Destination.Album(album))))
    followupDone(followups(me).single().row)
    assertEquals(setOf(remote), addedTo(me, album))
  }

  @Test
  fun `what cannot be written says so, and leaves what was there`() = journal {
    sending(me, photo, ofFile, sha1, "r")
    fill()
    assertThrows(JournalException::class.java) { runBlocking { accept(me, accepted(), listOf(photo), emptyList()) } }
    assertEquals(1, attempts(me).size)
    unfill()
    accept(me, accepted(), listOf(photo), emptyList())
    assertEquals(0, attempts(me).size)
  }

  @Test
  fun `every write is told before and after`() = runBlocking {
    val steps = ArrayList<String>()
    val journal = Journal.open(driver, file.path, { steps += it })
    journal.sending(me, photo, ofFile, sha1, "r")
    journal.forget(me, photo)
    journal.close()
    assertEquals(listOf("journal sending: before", "journal sending: after", "journal forget: before", "journal forget: after"), steps)
  }

  private companion object {
    const val SCHEMA_1 = "9afa0ee3fc57e8ca30b778c51a4acf9849bf326e"
    const val SCHEMA_2 = "ff0088dde1d11b5964490c00cf1d48d15c90484f"
    const val SCHEMA_3 = "865a26de785c3135d76a98db3184acde62f9654e"
    const val SCHEMA_4 = "d8da106a2b3789ae54393cbd987905bd6fe0d11b"
    const val SCHEMA_5 = "2a7493c2135c1ce2024f7df9e776996976d4b8d8"
    const val SCHEMA_6 = "2a230525bd0555a6bb84eee8b8eeade64b58481c"
  }
}
