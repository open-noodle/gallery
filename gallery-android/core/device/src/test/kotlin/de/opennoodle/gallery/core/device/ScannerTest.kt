package de.opennoodle.gallery.core.device

import de.opennoodle.gallery.core.api.AlbumSelection
import de.opennoodle.gallery.core.api.Checkpoint
import de.opennoodle.gallery.core.api.MediaAccess
import de.opennoodle.gallery.core.api.MediaReadException
import de.opennoodle.gallery.core.api.Pass
import de.opennoodle.gallery.core.device.Phone.Companion.CAMERA
import de.opennoodle.gallery.core.device.Phone.Companion.CARD
import de.opennoodle.gallery.core.device.Phone.Companion.PRIMARY
import de.opennoodle.gallery.core.device.Rig.Companion.hex
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The rules of 4.5, device index, against a real database and a phone with the media store's habits. */
class ScannerTest {
  private val other = "Pictures/Trip/"

  // The first look

  @Test
  fun `the first look indexes everything, the newest first, in chunks`() = rig {
    for (i in 1..8) phone.add("$i.jpg")
    var first: List<String>? = null
    phone.onRead = { if (it == 4) first = kotlinx.coroutines.runBlocking { names() } }
    assertTrue(scan().isComplete)
    assertEquals((1..8).map { "$it.jpg" }, names())
    assertEquals(listOf("6.jpg", "7.jpg", "8.jpg"), first)
    assertEquals(3, phone.largest)
    assertEquals(listOf(3, 6, 8), progress.map { it.second })
  }

  @Test
  fun `nothing to see is an answer too`() = rig {
    assertTrue(scan().isComplete)
    assertEquals(Checkpoint("$PRIMARY-1", 1), store.checkpoint(PRIMARY))
  }

  @Test
  fun `pending and trashed ones are not indexed until they are neither`() = rig {
    val pending = phone.add("pending.jpg").also { phone.pending(it, true) }
    val trashed = phone.add("trashed.jpg").also { phone.trash(it) }
    scanned()
    assertEquals(emptyList<String>(), names())
    phone.pending(pending, false)
    phone.trash(trashed, false)
    scanned()
    assertEquals(listOf("pending.jpg", "trashed.jpg"), names())
  }

  @Test
  fun `rows without a usable name, folder or file are skipped and counted, and looked at again`() = rig {
    val blank = phone.add("blank.jpg")
    val rooted = phone.add("rooted.jpg")
    val cloud = phone.add("cloud.jpg").also { phone.offload(it) }
    phone.add("good.jpg")
    val honest = phone.row
    phone.row = { file ->
      when (file) {
        blank -> honest(file).copy(name = " ")
        rooted -> honest(file).copy(bucketId = null)
        else -> honest(file)
      }
    }
    assertEquals(3, scan().skipped)
    assertEquals(listOf("good.jpg"), names())
    // None of this moves a generation.
    phone.offload(cloud, false)
    assertEquals(2, scan().skipped)
    assertEquals(listOf("cloud.jpg", "good.jpg"), names())
    restart()
    phone.row = honest
    assertEquals(0, scan().skipped)
    assertEquals(listOf("blank.jpg", "cloud.jpg", "good.jpg", "rooted.jpg"), names())
  }

  // Changes

  @Test
  fun `a new look finds what was added, edited, renamed, moved, marked and deleted`() = rig {
    val names = listOf("edited", "renamed", "moved", "favorite", "deleted", "same")
    val (edited, renamed, moved, favorite, deleted) = names.map { phone.add("$it.jpg") }
    scanned()
    hashAll()
    val before = index().associateBy { it.id }
    phone.edit(edited, "other bytes")
    phone.rename(renamed, "new name.jpg")
    phone.move(moved, other)
    phone.favorite(favorite)
    phone.delete(deleted)
    phone.add("added.jpg")
    scanned()
    val after = index().associateBy { it.name }
    assertEquals(listOf("added.jpg", "edited.jpg", "favorite.jpg", "moved.jpg", "new name.jpg", "same.jpg"), names())
    // Each is the row it was.
    for ((name, file) in listOf("edited.jpg" to edited, "new name.jpg" to renamed, "moved.jpg" to moved, "favorite.jpg" to favorite)) {
      assertEquals(name, before.getValue(file.id).row, after.getValue(name).row)
    }
    assertEquals("pending" to hex("bytes of edited.jpg"), after.getValue("edited.jpg").let { it.state to it.previous })
    assertEquals("Trip", after.getValue("moved.jpg").folder)
    assertTrue(after.getValue("favorite.jpg").favorite)
    for (name in listOf("new name.jpg", "moved.jpg", "favorite.jpg")) {
      assertEquals("recheck" to before.getValue(after.getValue(name).id).checksum, after.getValue(name).let { it.state to it.checksum })
    }
    assertEquals("hashed", after.getValue("same.jpg").state)
  }

  @Test
  fun `only what changed is read`() = rig {
    for (i in 1..9) phone.add("$i.jpg")
    scanned()
    val read = phone.reads
    phone.add("new.jpg")
    scanned()
    // volumes, head, one page, head, its end, ids, volumes, head
    assertEquals(8, phone.reads - read)
    assertEquals(2, progress.drop(3).size - progress.drop(4).size + 1)
  }

  @Test
  fun `when the generation has not moved nothing is read`() = rig {
    phone.add("a.jpg")
    scanned()
    val read = phone.reads
    scanned()
    assertEquals(2, phone.reads - read)
  }

  @Test
  fun `a file moved into an album that is then emptied is not lost`() = rig {
    val moved = phone.add("moved.jpg")
    phone.add("stays.jpg")
    phone.add("there.jpg", other)
    scanned()
    val row = row("moved.jpg").row
    phone.move(moved, other)
    scanned()
    phone.files.filter { it.folder == CAMERA }.forEach(phone::delete)
    scanned()
    assertEquals(listOf("moved.jpg", "there.jpg"), names())
    assertEquals(row, row("moved.jpg").row)
    assertEquals(listOf("Trip 2"), store.albums(null).first().map { "${it.name} ${it.count}" })
  }

  @Test
  fun `an edit within the second that keeps the size shows nowhere, one that changes it does`() = rig {
    val file = phone.add("a.jpg", content = "aaaa")
    scanned()
    hashAll()
    phone.editWithinSecond(file, "bbbb")
    scanned()
    // Measured: there is nothing to see. The hash computed while sending is what catches it.
    assertEquals("hashed" to hex("aaaa"), row("a.jpg").let { it.state to it.checksum })
    phone.editWithinSecond(file, "ccccc")
    scanned()
    assertEquals("pending" to hex("aaaa"), row("a.jpg").let { it.state to it.previous })
  }

  @Test
  fun `the generation is read before the rows, so what happens meanwhile is found the next time`() = rig {
    val a = phone.add("a.jpg")
    phone.add("b.jpg")
    phone.add("c.jpg")
    phone.add("d.jpg")
    // After the page that held it was read.
    phone.onRead = { if (it == 3) phone.edit(phone.files.last(), "edited") }
    scanned()
    assertEquals("bytes of d.jpg".length.toLong(), row("d.jpg").size)
    phone.onRead = {}
    scanned()
    assertEquals("edited".length.toLong(), row("d.jpg").size)
    phone.delete(a)
    phone.onRead = { if (it == phone.reads - 1) phone.add("$it.jpg") }
    scanned()
    phone.onRead = {}
    scanned()
    assertEquals(phone.files.map { it.name }.sorted(), names())
  }

  @Test
  fun `an album that vanishes keeps its choice, and its name while it is chosen`() = rig {
    val file = phone.add("a.jpg", other)
    scanned()
    choose(other, AlbumSelection.Selected)
    phone.delete(file)
    scanned()
    assertEquals(listOf("Trip 0 Selected"), store.albums(account).first().map { "${it.name} ${it.count} ${it.selection}" })
    phone.add("b.jpg", other)
    scanned()
    assertEquals(listOf("Trip 1 Selected"), store.albums(account).first().map { "${it.name} ${it.count} ${it.selection}" })
  }

  @Test
  fun `a look in another time zone moves photos to the day they were taken on there`() = rig {
    phone.now = 23 * 3600
    phone.add("a.jpg")
    scanned()
    suspend fun day() = db.read { long("SELECT group_day FROM device_asset") }
    assertEquals(0L, day())
    zone = java.time.ZoneId.of("Europe/Berlin")
    scanned()
    assertEquals(1L, day())
  }

  // Failure

  @Test
  fun `a read that fails, whichever it is, deletes nothing and moves no checkpoint`() = rig {
    for (i in 1..7) phone.add("$i.jpg")
    scanned()
    val checkpoint = store.checkpoint(PRIMARY)
    val rows = index().map { it.row }
    phone.delete(phone.files.first())
    phone.add("new.jpg")
    var failures = 0
    while (true) {
      val from = phone.reads
      phone.onRead = { if (it - from == failures) throw MediaReadException("null cursor") }
      val result = scan()
      if (result.isComplete) break
      assertTrue("$result", result.failed.values.all { "null cursor" in it })
      assertEquals(checkpoint, store.checkpoint(PRIMARY))
      assertTrue(index().map { it.row }.containsAll(rows))
      failures++
    }
    // volumes, head, page, head, end, ids, volumes, head
    assertEquals(8, failures)
    assertEquals(phone.files.map { it.name }.sorted(), names())
  }

  @Test
  fun `the process may die at every write, before and after it, and the next look completes the index`() = rig {
    for (i in 1..7) phone.add("$i.jpg")
    phone.add("card.jpg", volume = CARD)
    for (rebuilt in listOf(true, false)) for (committed in listOf(false, true)) {
      var at = 0
      while (true) {
        phone.delete(phone.files.first { it.volume == PRIMARY })
        phone.edit(phone.files[1], "edited $rebuilt $committed $at")
        phone.add("new $rebuilt $committed $at.jpg")
        if (rebuilt) phone.reset()
        mortal.writes = 0
        mortal.dieAt = at
        mortal.committed = committed
        val died = scan().failed.isNotEmpty()
        restart()
        scanned()
        assertEquals(phone.files.map { it.name }.sorted(), names())
        assertEquals(index().size, index().distinctBy { it.volume to it.name }.size)
        if (!died) break
        at++
      }
      // Pages and the end of it, or one page and the end of it.
      assertEquals(if (rebuilt) 4 else 2, at)
    }
  }

  @Test
  fun `an interrupted first pass goes on where it was, and finds what changed behind it`() = rig {
    for (i in 1..9) phone.add("$i.jpg")
    mortal.dieAt = 2
    scan()
    restart()
    assertEquals(Pass(Checkpoint("$PRIMARY-1", 10), 103), store.pass(PRIMARY))
    phone.edit(phone.files.last(), "edited")
    phone.delete(phone.files[7])
    progress.clear()
    scanned()
    assertEquals(listOf("1.jpg", "2.jpg", "3.jpg", "4.jpg", "5.jpg", "6.jpg", "7.jpg", "9.jpg"), names())
    assertEquals("edited".length.toLong(), row("9.jpg").size)
    // The three that were left, then the one that changed.
    assertEquals(listOf(3, 4), progress.map { it.second })
    assertEquals(null, store.pass(PRIMARY))
  }

  @Test
  fun `a pass that is interrupted twice still finds what changed before the second time`() = rig {
    for (i in 1..9) phone.add("$i.jpg")
    for (i in 1..2) {
      mortal.dieAt = 1
      scan()
      restart()
      phone.edit(phone.files[8], "edited $i")
      phone.edit(phone.files[0], "also edited $i")
    }
    scanned()
    assertEquals("edited 2".length.toLong(), row("9.jpg").size)
    assertEquals("also edited 2".length.toLong(), row("1.jpg").size)
  }

  @Test
  fun `what changes while an interrupted pass goes on is found, however often it is interrupted`() = rig {
    for (i in 1..9) phone.add("$i.jpg")
    mortal.dieAt = 1
    scan()
    restart()
    // Behind what was read, and then a page more is read before the next interruption.
    phone.edit(phone.files[8], "edited")
    mortal.dieAt = 1
    scan()
    restart()
    scanned()
    assertEquals("edited".length.toLong(), row("9.jpg").size)
  }

  @Test
  fun `a pass over a store that was rebuilt meanwhile starts over`() = rig {
    for (i in 1..9) phone.add("$i.jpg")
    mortal.dieAt = 2
    scan()
    restart()
    phone.reset()
    progress.clear()
    scanned()
    assertEquals(listOf(3, 6, 9), progress.map { it.second })
    assertEquals(9, index().size)
  }

  @Test
  fun `a scan can be cancelled between chunks and loses nothing`() = rig {
    for (i in 1..9) phone.add("$i.jpg")
    coroutineScope {
      val scan = async { scan() }
      phone.onRead = { if (it == 4) scan.cancel() }
      scan.join()
      assertTrue(scan.isCancelled)
    }
    phone.onRead = {}
    assertEquals(null, store.checkpoint(PRIMARY))
    assertTrue(index().isNotEmpty())
    scanned()
    assertEquals(9, names().size)
  }

  // The store is rebuilt

  @Test
  fun `a rebuilt store renumbers files, which keep their rows and checksums`() = rig {
    val names = listOf("a.jpg", "b.jpg", "c.jpg", "d.jpg", "e.jpg").onEach { phone.add(it) }
    phone.add("a.jpg", other)
    choose(other, AlbumSelection.Selected)
    scanned()
    hashAll()
    val before = index()
    phone.reset()
    scanned()
    val after = index()
    assertEquals(before.map { listOf(it.row, it.folder, it.name, it.checksum, "hashed") }, after.map { listOf(it.row, it.folder, it.name, it.checksum, it.state) })
    assertNotEquals(before.map { it.id }, after.map { it.id })
    assertTrue(after.all { it.version == "$PRIMARY-2" })
    assertEquals(names.size + 1, after.size)
    assertEquals(Checkpoint("$PRIMARY-2", phone.volume().generation), store.checkpoint(PRIMARY))
  }

  @Test
  fun `what changed while the store was rebuilt is an edit, a deletion or a new file`() = rig {
    val edited = phone.add("edited.jpg")
    val deleted = phone.add("deleted.jpg")
    val moved = phone.add("moved.jpg")
    scanned()
    hashAll()
    val rows = index().associate { it.name to it.row }
    phone.edit(edited, "other bytes")
    phone.delete(deleted)
    phone.move(moved, other)
    phone.add("added.jpg")
    phone.reset()
    scanned()
    assertEquals(listOf("added.jpg", "edited.jpg", "moved.jpg"), names())
    assertEquals(3, index().size)
    assertEquals(rows["edited.jpg"], row("edited.jpg").row)
    assertEquals("pending", row("edited.jpg").state)
    // Nothing proves it is the same file.
    assertNotEquals(rows["moved.jpg"], row("moved.jpg").row)
    assertEquals("pending", row("moved.jpg").state)
  }

  @Test
  fun `a store that is rebuilt while it is read confuses no files`() = rig {
    // All alike to the store: only the bytes tell them apart.
    for (i in 1..7) phone.add("$i.jpg", content = "bytes $i")
    scanned()
    hashAll()
    val rows = index().associate { it.name to (it.row to it.checksum) }
    for (at in 0..12) {
      phone.add("new $at.jpg", content = "bytes $at")
      phone.favorite(phone.files.first { it.name == "1.jpg" })
      val from = phone.reads
      phone.onRead = {
        if (it - from == at) {
          phone.reset { file -> if (at % 2 == 0) file.name.hashCode() else -file.name.hashCode() }
          // Its generations have already passed the one that was stored for the store before.
          repeat(20) { phone.files.forEach(phone::favorite) }
        }
      }
      scan()
      phone.onRead = {}
      scanned()
      assertEquals("$at", rows, index().filter { it.name in rows }.associate { it.name to (it.row to it.checksum) })
      assertTrue("$at", index().all { it.checksum == null || it.checksum == hex("bytes ${it.name.removeSuffix(".jpg")}") })
    }
  }

  @Test
  fun `a generation below the stored one means everything has to be read`() = rig {
    for (i in 1..3) phone.add("$i.jpg")
    scanned()
    phone.volume().generation = 1
    phone.files.forEach { it.generation = 1 }
    phone.rename(phone.files.first(), "renamed.jpg")
    scanned()
    assertEquals(listOf("2.jpg", "3.jpg", "renamed.jpg"), names())
  }

  // Volumes

  @Test
  fun `a card that is taken out keeps its files, and they are the same when it is back`() = rig {
    phone.add("phone.jpg")
    phone.add("card.jpg", volume = CARD)
    scanned()
    hashAll()
    val before = index()
    phone.unmount(CARD)
    assertEquals(setOf(CARD), scanned().missing)
    assertEquals(before, index())
    assertEquals(emptyList<Long>(), store.hashQueue(account, 0, 9, emptySet()).map { it.row })
    phone.mount(CARD)
    assertEquals(emptySet<String>(), scanned().missing)
    assertEquals(before, index())
    phone.unmount(CARD)
    scanned()
    phone.mount(CARD)
    phone.reset(CARD)
    phone.add("new.jpg", volume = CARD)
    scanned()
    assertEquals(before.map { it.row to it.checksum }, index().filter { it.name != "new.jpg" }.map { it.row to it.checksum })
  }

  @Test
  fun `a card that goes while it is read loses nothing`() = rig {
    for (i in 1..5) phone.add("$i.jpg", volume = CARD)
    scanned()
    val rows = index().map { it.row }
    // Whichever read it goes before.
    for (at in 0..9) {
      phone.mount(CARD)
      phone.add("new $at.jpg", volume = CARD)
      val from = phone.reads
      phone.onRead = { if (it - from == at) phone.unmount(CARD) }
      scan()
      assertTrue("$at", index().map { it.row }.containsAll(rows))
      phone.onRead = {}
    }
    phone.mount(CARD)
    scanned()
    assertEquals(phone.files.map { it.name }.sorted(), names())
  }

  @Test
  fun `a volume that cannot be read does not keep the others from being read`() = rig {
    phone.add("phone.jpg")
    phone.add("card.jpg", volume = CARD)
    phone.row = { file -> if (file.volume == PRIMARY) throw MediaReadException("broken") else Phone().row(file) }
    val result = scan()
    assertEquals(mapOf(PRIMARY to "broken"), result.failed)
    assertEquals(listOf("card.jpg"), names())
  }

  // Permission

  @Test
  fun `without permission everything stays as it was`() = rig {
    phone.add("a.jpg")
    scanned()
    hashAll()
    val before = index()
    phone.media = MediaAccess.None
    phone.delete(phone.files.single())
    val reads = phone.reads
    assertFalse(scan().isComplete)
    assertEquals(before, index())
    assertEquals(reads, phone.reads)
    phone.media = MediaAccess.Full
    scanned()
    assertEquals(emptyList<String>(), names())
  }

  @Test
  fun `under partial access what was not picked is kept and unavailable, and what is picked is found at once`() = rig {
    val (a, b, c) = listOf("a.jpg", "b.jpg", "c.jpg").map { phone.add(it) }
    scanned()
    hashAll()
    val before = index()
    phone.media = MediaAccess.Partial
    a.picked = true
    scanned()
    assertEquals(listOf("a.jpg"), names())
    assertEquals(listOf("b.jpg", "c.jpg"), unavailable())
    // Nothing moves a generation when the user picks another one.
    b.picked = true
    scanned()
    assertEquals(listOf("a.jpg", "b.jpg"), names())
    a.picked = false
    phone.edit(c, "edited")
    scanned()
    assertEquals(listOf("b.jpg"), names())
    phone.media = MediaAccess.Full
    scanned()
    assertEquals(listOf("a.jpg", "b.jpg", "c.jpg"), names())
    assertEquals(before.map { it.row }, index().map { it.row })
    // c came first, as the newest.
    assertEquals(before.map { it.checksum }.drop(1), index().map { it.checksum }.drop(1))
    assertEquals("pending" to hex("bytes of c.jpg"), row("c.jpg").let { it.state to it.previous })
  }

  @Test
  fun `full access after a partial one finds photos whose generation never moved`() = rig {
    val a = phone.add("a.jpg")
    for (name in listOf("b.jpg", "c.jpg")) phone.add(name)
    phone.media = MediaAccess.Partial
    a.picked = true
    scanned()
    assertEquals(listOf("a.jpg"), names())
    phone.media = MediaAccess.Full
    scanned()
    assertEquals(listOf("a.jpg", "b.jpg", "c.jpg"), names())
  }

  @Test
  fun `a pass begun under partial access and ended under a full one misses nothing`() = rig {
    val files = (1..9).map { phone.add("$it.jpg") }
    phone.media = MediaAccess.Partial
    files.filter { it.id % 2 == 0L }.forEach { it.picked = true }
    mortal.dieAt = 1
    scan()
    restart()
    phone.media = MediaAccess.Full
    scanned()
    assertEquals(9, names().size)
  }

  @Test
  fun `photos deleted under partial access go when everything can be seen again`() = rig {
    val file = phone.add("a.jpg")
    scanned()
    phone.media = MediaAccess.Partial
    phone.delete(file)
    scanned()
    assertEquals(listOf("a.jpg"), unavailable())
    phone.media = MediaAccess.Full
    scanned()
    assertEquals(0, index().size)
  }

  @Test
  fun `a rebuilt store under partial access keeps what cannot be seen, until it can`() = rig {
    val (a, b) = listOf("a.jpg", "b.jpg").map { phone.add(it) }
    scanned()
    hashAll()
    val before = index()
    phone.reset()
    phone.media = MediaAccess.Partial
    a.picked = true
    scanned()
    assertEquals(listOf("a.jpg") to listOf("b.jpg"), names() to unavailable())
    b.picked = true
    scanned()
    phone.media = MediaAccess.Full
    scanned()
    assertEquals(before.map { listOf(it.row, it.checksum, "hashed") }, index().map { listOf(it.row, it.checksum, it.state) })
  }

  @Test
  fun `access that changes while the store is read proves nothing about what is missing`() = rig {
    for (i in 1..5) phone.add("$i.jpg")
    scanned()
    val rows = index().map { it.row }
    for (at in 1..8) {
      phone.media = MediaAccess.Full
      phone.add("new $at.jpg")
      val from = phone.reads
      phone.onRead = { if (it - from == at) phone.media = MediaAccess.Partial }
      scan()
      phone.onRead = {}
      assertTrue("$at", index().map { it.row }.containsAll(rows))
    }
  }

  // Files without bytes

  @Test
  fun `a file whose bytes went to a cloud is unavailable and comes back without anyone saying so`() = rig {
    val file = phone.add("a.jpg")
    scanned()
    hashAll()
    val before = index()
    phone.offload(file)
    phone.favorite(file)
    scanned()
    assertEquals(listOf("a.jpg"), unavailable())
    phone.offload(file, false)
    scanned()
    assertEquals(before.map { it.row to it.checksum }, index().map { it.row to it.checksum })
    assertEquals(listOf("a.jpg"), names())
  }

  @Test
  fun `every file seeming gone in the middle of a rebuild loses no checksum`() = rig {
    val files = (1..5).map { phone.add("$it.jpg") }
    scanned()
    hashAll()
    val before = index()
    phone.reset()
    files.forEach { phone.offload(it) }
    scanned()
    files.forEach { phone.offload(it, false) }
    scanned()
    assertEquals(before.map { it.row to it.checksum }, index().map { it.row to it.checksum })
  }

  // One file

  @Test
  fun `one file can be looked at without a scan`() = rig {
    val file = phone.add("a.jpg")
    scanned()
    val checkpoint = store.checkpoint(PRIMARY)
    phone.edit(file, "edited bytes")
    scanner().look(PRIMARY, listOf(file.id))
    assertEquals("edited bytes".length.toLong(), row("a.jpg").size)
    assertEquals(checkpoint, store.checkpoint(PRIMARY))
  }
}
