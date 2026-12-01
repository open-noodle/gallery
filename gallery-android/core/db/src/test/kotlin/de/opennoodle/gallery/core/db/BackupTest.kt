package de.opennoodle.gallery.core.db

import de.opennoodle.gallery.core.api.AlbumSelection
import de.opennoodle.gallery.core.api.BackupCounts
import de.opennoodle.gallery.core.api.BackupCursor
import de.opennoodle.gallery.core.api.BackupSummary
import de.opennoodle.gallery.core.api.BackupWork
import de.opennoodle.gallery.core.db.World.Companion.NOON
import de.opennoodle.gallery.core.db.World.Companion.millis
import de.opennoodle.gallery.core.model.Session
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** mobile/test/medium/repositories/backup_repository_test.dart, case by case, then the table of 4.5. */
class BackupTest {
  private suspend fun World.page(after: BackupCursor? = null, limit: Int = 100, hashedOnly: Boolean = true) =
    db.read { backupWork(session, after, limit, hashedOnly) } as BackupWork.Page

  private suspend fun World.candidates(hashedOnly: Boolean = true) = page(hashedOnly = hashedOnly).items.map { fileName(it.row.low) }

  private suspend fun World.counts() = (db.read { backupSummary(session) } as BackupSummary.Known).counts

  private suspend fun World.total() = counts().total

  /** Not on the server yet: Flutter's "remainder", which includes what is still to be hashed. */
  private suspend fun World.remainder() = counts().waiting

  private suspend fun World.processing() = counts().hashing

  private fun synced(block: suspend World.() -> Unit) = world {
    completeSync()
    block()
  }

  // getAllCounts

  @Test
  fun `zeros when no albums exist`() = synced {
    assertEquals(BackupCounts(0, 0, 0, 0, 0, 0, 0), counts())
  }

  @Test
  fun `zeros when no album is selected`() = synced {
    album("none", AlbumSelection.None)
    album("unchosen")
    album("camera", camera = true)
    for (album in listOf("none", "unchosen", "camera")) file("in $album", album)
    assertEquals(BackupCounts(0, 0, 0, 0, 0, 0, 0), counts())
  }

  @Test
  fun `a file of a selected album is in the total and the remainder`() = synced {
    album("selected", AlbumSelection.Selected)
    file("photo", "selected")
    assertEquals(Triple(1, 1, 0), Triple(total(), remainder(), processing()))
  }

  @Test
  fun `a backed up file is not in the remainder`() = synced {
    album("selected", AlbumSelection.Selected)
    asset("remote", checksum = "same")
    file("photo", "selected", checksum = "same")
    assertEquals(Triple(1, 0, 0), Triple(total(), remainder(), processing()))
    assertEquals(1, counts().backedUp)
  }

  @Test
  fun `a file without a checksum is being processed`() = synced {
    album("selected", AlbumSelection.Selected)
    file("photo", "selected", checksum = null)
    assertEquals(Triple(1, 1, 1), Triple(total(), remainder(), processing()))
  }

  /** On Android a file is in one album. The same photo copied into an excluded one is another file, and counts by its own. */
  @Test
  fun `a file of an excluded album does not count, its copy in a selected one does`() = synced {
    album("selected", AlbumSelection.Selected)
    album("excluded", AlbumSelection.Excluded)
    file("copy", "excluded", checksum = "same")
    assertEquals(0, total())
    file("photo", "selected", checksum = "same")
    assertEquals(1, total())
    assertEquals(listOf("photo"), candidates())
  }

  /** Moved, not copied: the album changes and the file is still one file. */
  @Test
  fun `a file moved to another selected album counts once`() = synced {
    album("one", AlbumSelection.Selected)
    album("two", AlbumSelection.Selected)
    val row = file("photo", "one")
    db.write { execute("UPDATE device_asset SET album_key = (SELECT album_key FROM device_album WHERE bucket_id = 'two')") }
    assertEquals(1, total())
    assertEquals(listOf(row), page().items.map { it.row.low })
  }

  @Test
  fun `another user's copy does not back a file up`() = synced {
    partner("partner")
    album("selected", AlbumSelection.Selected)
    asset("partner's", owner = "partner", checksum = "same")
    file("photo", "selected", checksum = "same")
    assertEquals(Pair(1, 1), Pair(total(), remainder()))
  }

  @Test
  fun `a mix counts each`() = synced {
    album("selected", AlbumSelection.Selected)
    asset("remote", checksum = "same")
    file("backed up", "selected", checksum = "same")
    file("hashed", "selected")
    file("unhashed", "selected", checksum = null)
    assertEquals(Triple(3, 2, 1), Triple(total(), remainder(), processing()))
  }

  // getCandidates

  @Test
  fun `nothing to do without a selected album`() = synced {
    album("none", AlbumSelection.None)
    album("selected", AlbumSelection.Selected)
    file("photo", "none")
    assertEquals(emptyList<String>(), candidates())
    file("control", "selected")
    assertEquals(listOf("control"), candidates())
  }

  @Test
  fun `a file that is not backed up is work`() = synced {
    album("selected", AlbumSelection.Selected)
    val row = file("photo", "selected")
    val item = page().items.single()
    assertEquals(row, item.row.low)
    assertEquals(listOf("external_primary", "v1", 100L), listOf(item.device.volume, item.device.storeVersion, item.device.id))
    assertEquals(listOf(1_000L, millis(NOON), 1L), listOf(item.size, item.modifiedAt, item.generation))
    assertEquals(World.sha1("bytes of photo").toList(), item.sha1!!.toList())
  }

  @Test
  fun `a file that is backed up is not`() = synced {
    album("selected", AlbumSelection.Selected)
    asset("remote", checksum = "same")
    file("photo", "selected", checksum = "same")
    file("control", "selected")
    assertEquals(listOf("control"), candidates())
  }

  @Test
  fun `one backed up by somebody else is`() = synced {
    partner("partner")
    album("selected", AlbumSelection.Selected)
    asset("partner's", owner = "partner", checksum = "same")
    file("photo", "selected", checksum = "same")
    assertEquals(listOf("photo"), candidates())
  }

  @Test
  fun `one in an excluded album is not`() = synced {
    album("selected", AlbumSelection.Selected)
    album("excluded", AlbumSelection.Excluded)
    file("in excluded", "excluded")
    file("control", "selected")
    assertEquals(listOf("control"), candidates())
  }

  @Test
  fun `one without a checksum is only when asked for`() = synced {
    album("selected", AlbumSelection.Selected)
    file("unhashed", "selected", checksum = null)
    assertEquals(emptyList<String>(), candidates())
    assertEquals(listOf("unhashed"), candidates(hashedOnly = false))
    assertNull(page(hashedOnly = false).items.single().sha1)
  }

  @Test
  fun `the newest comes first`() = synced {
    album("selected", AlbumSelection.Selected)
    file("january", "selected", at = "2024-01-01T00:00:00Z")
    file("march", "selected", at = "2024-03-01T00:00:00Z")
    file("february", "selected", at = "2024-02-01T00:00:00Z")
    assertEquals(listOf("march", "february", "january"), candidates())
  }

  @Test
  fun `each file comes once, whatever is selected`() = synced {
    for (name in listOf("one", "two")) {
      album(name, AlbumSelection.Selected)
      file("in $name", name, checksum = "bytes of $name")
    }
    chooseForAnotherAccount()
    assertEquals(listOf("in one", "in two"), candidates().sorted())
  }

  private suspend fun World.chooseForAnotherAccount() = db.write {
    chooseAlbum(session.account.copy(local = "another sign-in"), "external_primary", "one", AlbumSelection.Selected)
    chooseAlbum(session.account.copy(local = "another sign-in"), "external_primary", "two", AlbumSelection.Excluded)
  }

  // immich-33320: types the server does not take

  @Test
  fun `no list from the server means everything is accepted`() = synced {
    album("selected", AlbumSelection.Selected)
    file("scan", "selected", extension = ".djvu")
    assertEquals(listOf("scan"), candidates())
    assertEquals(0, counts().unsupported)
  }

  @Test
  fun `an unsupported file is outside the totals, until the list changes or it is on the server`() = synced {
    album("selected", AlbumSelection.Selected)
    file("photo", "selected")
    file("scan", "selected", extension = ".djvu")
    file("no extension", "selected", extension = "")
    asset("remote", checksum = "same")
    file("uploaded", "selected", extension = ".mpv", checksum = "same")
    suspend fun accept(vararg extensions: String) = db.write {
      execute("DELETE FROM server_media_type")
      for (it in extensions) execute("INSERT INTO server_media_type VALUES (?1, ?2)", accountId(session.account), it)
    }
    accept(".jpg", ".mp4")
    assertEquals(BackupCounts(2, 1, 0, 1, 0, 0, 2), counts())
    assertEquals(listOf("photo"), candidates())
    accept(".jpg", ".djvu")
    assertEquals(listOf("photo", "scan"), candidates().sorted())
    accept()
    assertEquals(BackupCounts(4, 1, 0, 3, 0, 0, 0), counts())
  }

  // The table of 4.5

  @Test
  fun `whatever form the server has it in, it is not uploaded`() = synced {
    album("selected", AlbumSelection.Selected)
    for (visibility in listOf("timeline", "archive", "hidden", "locked")) {
      asset(visibility, visibility = visibility)
      file("$visibility on device", "selected", checksum = "bytes of $visibility")
    }
    asset("trashed", deleted = true)
    file("trashed on device", "selected", checksum = "bytes of trashed")
    asset("in a library", library = "library", checksum = "l")
    file("library on device", "selected", checksum = "l")
    assertEquals(emptyList<String>(), candidates(hashedOnly = false))
    assertEquals(BackupCounts(total = 6, backedUp = 5, inServerTrash = 1, waiting = 0, hashing = 0, unreadable = 0, unsupported = 0), counts())
  }

  @Test
  fun `an untrashed copy wins over a trashed one`() = synced {
    album("selected", AlbumSelection.Selected)
    asset("trashed", checksum = "same", deleted = true)
    asset("in a library", checksum = "same", library = "library")
    file("photo", "selected", checksum = "same")
    assertEquals(Pair(1, 0), Pair(counts().backedUp, counts().inServerTrash))
  }

  @Test
  fun `deleted for good on the server, it is uploaded again`() = synced {
    album("selected", AlbumSelection.Selected)
    asset("remote", checksum = "same")
    file("photo", "selected", checksum = "same")
    deleteAsset("remote")
    assertEquals(listOf("photo"), candidates())
  }

  @Test
  fun `a changed file is work again, with the checksum the server may hold`() = synced {
    album("selected", AlbumSelection.Selected)
    asset("remote", checksum = "same")
    val row = file("photo", "selected", checksum = "same")
    db.write { setChecksum(row, 1_000, millis(NOON), World.sha1("edited")) }
    val item = page().items.single()
    assertEquals(World.sha1("edited").toList(), item.sha1!!.toList())
    assertEquals(World.sha1("same").toList(), item.previousSha1!!.toList())
  }

  @Test
  fun `what cannot be read is counted, not tried`() = synced {
    album("selected", AlbumSelection.Selected)
    val row = file("broken", "selected", checksum = null)
    db.write { execute("UPDATE device_asset SET state = 'unreadable' WHERE row_key = ?1", row) }
    assertEquals(emptyList<String>(), candidates(hashedOnly = false))
    assertEquals(BackupCounts(total = 1, backedUp = 0, inServerTrash = 0, waiting = 0, hashing = 0, unreadable = 1, unsupported = 0), counts())
  }

  // Nothing is planned before a complete sync (4.5), and stale rows back nothing up (4.4, rule 6).

  @Test
  fun `before the first complete sync of a session everything is being checked`() = world {
    album("selected", AlbumSelection.Selected)
    file("photo", "selected")
    assertEquals(BackupWork.Checking, db.read { backupWork(session, null, 10) })
    assertEquals(BackupSummary.Checking, db.read { backupSummary(session) })
    completeSync()
    assertEquals(listOf("photo"), candidates())
  }

  @Test
  fun `during a reset everything is being checked, and after it only what came back counts`() = synced {
    album("selected", AlbumSelection.Selected)
    for (name in listOf("kept", "gone")) {
      asset(name)
      file("$name on device", "selected", checksum = "bytes of $name")
    }
    db.write { beginReset() }
    assertEquals(BackupWork.Checking, db.read { backupWork(session, null, 10) })
    assertEquals(BackupSummary.Checking, db.read { backupSummary(session) })
    asset("kept")
    completeSync()
    assertEquals(listOf("gone on device"), candidates())
  }

  @Test
  fun `stale rows back nothing up even if asked`() = synced {
    album("selected", AlbumSelection.Selected)
    asset("remote", checksum = "same")
    file("photo", "selected", checksum = "same")
    db.write { execute("UPDATE sync_state SET mark = mark + 1, completed_mark = mark + 1") }
    assertEquals(listOf("photo"), candidates())
    assertEquals(Pair(0, 1), Pair(counts().backedUp, counts().waiting))
  }

  @Test
  fun `a new session and another account are being checked`() = synced {
    album("selected", AlbumSelection.Selected)
    file("photo", "selected")
    for (other in listOf(session.copy(generation = 2), Session(session.account.copy(local = "x"), 1))) {
      assertEquals("$other", BackupWork.Checking, db.read { backupWork(other, null, 10) })
      assertEquals("$other", BackupSummary.Checking, db.read { backupSummary(other) })
    }
  }

  // Pages

  @Test
  fun `pages follow each other without a gap, also within one instant`() = synced {
    album("selected", AlbumSelection.Selected)
    val names = List(7) { i -> "photo $i".also { file(it, "selected", at = if (i < 5) NOON else "2024-01-02T00:00:00Z") } }
    val seen = mutableListOf<String>()
    var cursor: BackupCursor? = null
    do {
      val page = page(cursor, limit = 2)
      seen += page.items.map { fileName(it.row.low) }
      cursor = page.next
    } while (cursor != null)
    assertEquals(names.reversed(), seen)
  }

  @Test
  fun `a file that arrives between two pages moves nothing`() = synced {
    album("selected", AlbumSelection.Selected)
    for (i in 1..4) file("photo $i", "selected", at = "2024-01-0${i}T00:00:00Z")
    val first = page(limit = 2)
    file("new", "selected", at = "2024-02-01T00:00:00Z")
    assertEquals(listOf("photo 2", "photo 1"), page(first.next, limit = 2).items.map { fileName(it.row.low) })
  }

  @Test
  fun `work looks rows up, it scans no more than the device's own index`() = synced {
    for ((sql, scans) in listOf(WORK to emptyList(), COUNTS to listOf("SCAN files"))) {
      val plan = db.read { query("EXPLAIN QUERY PLAN $sql") { it.text(3) } }
      assertEquals(scans, plan.filter { it.startsWith("SCAN") } - "SCAN sync_state")
      assertEquals(plan.toString(), 0, plan.count { "TEMP B-TREE" in it })
    }
  }
}
