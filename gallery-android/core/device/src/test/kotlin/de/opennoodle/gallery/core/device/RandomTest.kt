package de.opennoodle.gallery.core.device

import de.opennoodle.gallery.core.api.MediaAccess
import de.opennoodle.gallery.core.api.MediaReadException
import de.opennoodle.gallery.core.device.Phone.Companion.CAMERA
import de.opennoodle.gallery.core.device.Phone.Companion.CARD
import de.opennoodle.gallery.core.device.Phone.Companion.PRIMARY
import de.opennoodle.gallery.core.device.Rig.Companion.hex
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * Whatever happens to a phone, in whatever order and with the process dying wherever it likes: no photo is lost, none is there
 * twice, no checksum is on other bytes than it was made of, and nothing is deleted because something could not be read.
 */
class RandomTest {
  @Test
  fun `any sequence of changes, failures and deaths`() {
    val sequences = System.getProperty("gallery.sequences")?.toInt() ?: 150
    val from = System.getProperty("gallery.seed")?.toInt() ?: 1
    var scans = 0
    var deaths = 0
    var failures = 0
    for (seed in from until from + sequences) rig {
      val run = Sequence(this, Random(seed))
      try {
        repeat(40) { run.step() }
        run.settle()
      } catch (e: Throwable) {
        throw AssertionError("seed $seed: ${e.message}\n${run.story.joinToString("\n")}", e)
      }
      scans += run.scans
      deaths += run.deaths
      failures += run.failures
    }
    // That the sequences do what they are for.
    assertTrue("$scans scans, $deaths deaths, $failures failures", scans > sequences * 3 && deaths > sequences / 2 && failures > sequences)
  }

  private class Sequence(val rig: Rig, val random: Random) {
    val story = ArrayList<String>()
    var scans = 0
    var deaths = 0
    var failures = 0
    private val phone get() = rig.phone
    private var names = 0

    /** What a file was seen as by the last scan that saw it. */
    private val rows = HashMap<Phone.File, Long>()
    private val renamed = HashSet<Phone.File>()
    private val rebuilt = HashSet<Phone.File>()

    /** What was in a file, by all that the store says of it: its size and the second it was written in. */
    private val contents = HashMap<Phone.File, MutableMap<Pair<Long, Long>, MutableSet<String>>>()

    /** Had other bytes too that look the same to the store: also after two edits within a second, the second back to the old size. */
    private fun silent(file: Phone.File) = alike(file).size > 1
    private fun alike(file: Phone.File) = contents.getValue(file).getValue(file.storeSize to file.second)

    private fun pick(): Phone.File? = phone.files.takeIf { it.isNotEmpty() }?.random(random)
    private fun folder() = listOf(CAMERA, CAMERA, "Pictures/Trip/", "Download/").random(random)
    private fun content() = "x".repeat(1 + random.nextInt(3)) + random.nextInt(1_000_000)

    private fun tell(what: String) {
      story += what
    }

    private fun wrote(file: Phone.File) {
      contents.getOrPut(file) { HashMap() }.getOrPut(file.storeSize to file.second) { HashSet() } += file.content
    }

    private fun change() {
      val file = pick()
      when (random.nextInt(18)) {
        0, 1, 2 -> phone.add("${names++}.jpg", folder(), content(), if (random.nextInt(4) == 0) CARD else PRIMARY).also {
          wrote(it)
          it.picked = random.nextInt(3) == 0
          tell("add ${it.name} ${it.volume}")
        }
        3 -> file?.let {
          phone.edit(it, content())
          wrote(it)
          tell("edit ${it.name}")
        }
        4 -> file?.let {
          phone.editWithinSecond(it, if (random.nextBoolean()) it.content.reversed().replaceFirstChar { c -> if (c == 'y') 'z' else 'y' } else content())
          wrote(it)
          tell("edit within the second ${it.name} ${silent(it)}")
        }
        5 -> file?.let {
          phone.rename(it, "${names++}.jpg")
          renamed += it
          tell("rename to ${it.name}")
        }
        6 -> file?.let {
          phone.move(it, folder())
          renamed += it
          tell("move ${it.name} to ${it.folder}")
        }
        7 -> file?.let {
          phone.favorite(it)
          tell("favorite ${it.name}")
        }
        8 -> file?.let {
          phone.trash(it, !it.trashed)
          tell("trash ${it.name} ${it.trashed}")
        }
        9 -> file?.let {
          phone.pending(it, !it.pending)
          tell("pending ${it.name} ${it.pending}")
        }
        10 -> file?.let {
          phone.delete(it)
          tell("delete ${it.name}")
        }
        11 -> phone.volumes.keys.random(random).let { volume ->
          if (random.nextInt(3) == 0) {
            phone.reset(volume) { random.nextInt() }
            rebuilt += phone.volumes.getValue(volume).files
            tell("reset $volume")
          }
        }
        12 -> phone.volumes[CARD]?.let {
          it.mounted = !it.mounted
          tell("card ${it.mounted}")
        }
        13 -> {
          phone.media = MediaAccess.entries.random(random)
          tell("access ${phone.media}")
        }
        14, 15 -> file?.let {
          it.picked = !it.picked
          tell("pick ${it.name} ${it.picked}")
        }
        16 -> file?.let {
          phone.offload(it, it.onDisk)
          tell("on disk ${it.name} ${it.onDisk}")
        }
        17 -> {
          phone.now++
          tell("a second")
        }
      }
    }

    suspend fun step() = when (random.nextInt(10)) {
      0, 1, 2, 3, 4 -> change()
      5 -> scan()
      6 -> {
        val at = phone.reads + random.nextInt(10)
        tell("a read fails")
        scan { if (it == at) throw MediaReadException("broken") }
      }
      7 -> {
        val at = phone.reads + random.nextInt(10)
        scan { if (it == at) repeat(1 + random.nextInt(3)) { change() } }
      }
      8 -> {
        rig.mortal.writes = 0
        rig.mortal.dieAt = random.nextInt(5)
        rig.mortal.committed = random.nextBoolean()
        tell("dies at write ${rig.mortal.dieAt} ${rig.mortal.committed}")
        scan()
        rig.mortal.dieAt = -1
        rig.restart()
      }
      else -> hash()
    }

    private suspend fun scan(onRead: (Int) -> Unit = {}) {
      scans++
      val before = rig.index()
      val access = phone.media
      val mounted = phone.volumes.values.filter { it.mounted }.map { it.name }.toSet()
      val hidden = HashSet<Phone.File>()
      phone.onRead = {
        onRead(it)
        for (volume in phone.volumes.values) hidden += volume.files - phone.visible(volume.name).toSet()
      }
      val quiet = story.size
      val result = rig.scan()
      phone.onRead = {}
      val undisturbed = story.size == quiet
      tell("scan ${result.failed} ${result.access.media}")
      val after = rig.index()
      checkRows(after)
      val died = result.failed.values.any { "died" in it }
      if (died) deaths++
      if (result.failed.isNotEmpty()) failures++
      for (volume in phone.volumes.keys) {
        val was = before.filter { it.volume == volume }
        val now = after.filter { it.volume == volume }
        val read = access != MediaAccess.None && undisturbed && volume in mounted && volume !in result.failed && WHOLE !in result.failed
        if (!read) {
          // A death after the commit of the last write is a success nobody heard of.
          if (!(died && rig.mortal.committed) && (volume in result.failed || WHOLE in result.failed || access == MediaAccess.None || undisturbed && volume !in mounted)) {
            assertTrue("rows of $volume were lost", now.map { it.row }.containsAll(was.map { it.row }))
          }
          if (undisturbed && (access == MediaAccess.None || volume !in mounted)) assertEquals("$volume is frozen", was, now)
          // Gone for a moment while it was read, or still: nothing is known of what it was.
          if (access == MediaAccess.Full) rows -= hidden
          continue
        }
        val visible = phone.visible(volume)
        fun shown(file: Phone.File) = Triple(file.id, file.name, file.folder.trimEnd('/').substringAfterLast('/'))
        val shown = now.filter { it.available }.map { Triple(it.id, it.name, it.folder) }
        // That the bytes of a file are gone shows only when its row is read for another reason.
        assertTrue("$volume shows $shown", shown.containsAll(visible.filter { it.onDisk }.map(::shown)))
        assertTrue("$volume shows nothing else: $shown", visible.map(::shown).containsAll(shown))
        assertEquals("$volume has one row per file", shown.size, shown.toSet().size)
        if (access == MediaAccess.Full) {
          assertTrue("$volume keeps what is gone", visible.map { it.id }.containsAll(now.map { it.id }))
          assertTrue(now.all { it.version == phone.volume(volume).version })
          phone.volume(volume).files.filter { it !in visible }.forEach { rows -= it }
        } else {
          assertTrue("partial access lost rows", now.map { it.row }.containsAll(was.map { it.row }))
        }
        for (file in visible) {
          val row = now.firstOrNull { it.id == file.id && it.version == phone.volume(volume).version }?.row ?: continue
          val known = rows.put(file, row)
          if (known != null && !(file in renamed && file in rebuilt)) assertEquals("${file.name} is the row it was", known, row)
          renamed -= file
          rebuilt -= file
        }
      }
    }

    /** At any time, complete or not. */
    private fun checkRows(rows: List<Indexed>) {
      assertEquals("rows", rows.size, rows.distinctBy { it.row }.size)
      assertEquals("ids", rows.size, rows.distinctBy { Triple(it.volume, it.version, it.id) }.size)
      for (row in rows) {
        val checksum = row.checksum ?: continue
        val store = phone.volumes.getValue(row.volume)
        val file = store.files.firstOrNull { it.id == row.id && store.version == row.version } ?: continue
        if (file.storeSize != row.size || file.second * 1000 != row.modified) continue
        assertTrue("${row.name} has the checksum of other bytes", checksum in alike(file).map(::hex))
      }
    }

    /** The real hasher until nothing is left, with files being written to under it. */
    private suspend fun hash(disturbed: Boolean = random.nextBoolean()) {
      tell("hash $disturbed")
      phone.onHashed = { file ->
        synchronized(this) {
          if (disturbed && random.nextInt(3) == 0) {
            phone.editWithinSecond(file, file.content.reversed() + "!")
            wrote(file)
            tell("written while hashed ${file.name}")
          }
        }
      }
      rig.store.retryFailed()
      coroutineScope {
        val hasher = DeviceHasher(rig.store, phone, MutableStateFlow(1), { 0 })
        val job = launch(Dispatchers.Default) { hasher.run(rig.account) }
        withTimeout(LONG) {
          combine(rig.store.hashCounts(rig.account), hasher.phase) { counts, _ -> counts.waiting == 0 && counts.rechecking == 0 }
            .first { it || !job.isActive || phone.media == MediaAccess.None || rig.store.hashQueue(rig.account, 0, 1, emptySet()).isEmpty() }
        }
        job.cancelAndJoin()
      }
      phone.onHashed = {}
      checkRows(rig.index())
    }

    /** Everything is well again: the index is the phone and every checksum is right. */
    suspend fun settle() {
      phone.media = MediaAccess.Full
      phone.volumes.values.forEach { it.mounted = true }
      phone.files.forEach { it.onDisk = true }
      tell("all is well")
      scan()
      scan()
      hash(disturbed = false)
      scan()
      hash(disturbed = false)
      val index = rig.index()
      assertEquals(
        phone.files.filter { !it.trashed && !it.pending }.map { it.volume to it.name }.sortedBy { "$it" }, index.map { it.volume to it.name }.sortedBy { "$it" },
      )
      for (row in index.filter { it.folder == "Camera" }) {
        val file = phone.files.single { it.name == row.name }
        assertEquals("${row.name} is hashed", "hashed", row.state)
        if (!silent(file)) assertEquals(row.name, hex(file.content), row.checksum)
      }
    }
  }
}
