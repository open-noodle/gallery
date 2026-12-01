package de.opennoodle.gallery.core.device

import de.opennoodle.gallery.core.api.AccountData
import de.opennoodle.gallery.core.api.AlbumSelection
import de.opennoodle.gallery.core.api.DeviceAccess
import de.opennoodle.gallery.core.api.DeviceAlbumId
import de.opennoodle.gallery.core.api.DeviceSignals
import de.opennoodle.gallery.core.api.FileVersion
import de.opennoodle.gallery.core.api.HashPhase
import de.opennoodle.gallery.core.api.IndexPhase
import de.opennoodle.gallery.core.api.MediaAccess
import de.opennoodle.gallery.core.api.MediaReadException
import de.opennoodle.gallery.core.api.SessionEnd
import de.opennoodle.gallery.core.api.clears
import de.opennoodle.gallery.core.db.linkAlbum
import de.opennoodle.gallery.core.db.wipeRemote
import de.opennoodle.gallery.core.device.Phone.Companion.CARD
import de.opennoodle.gallery.core.device.Phone.Companion.PRIMARY
import de.opennoodle.gallery.core.device.Rig.Companion.hex
import de.opennoodle.gallery.core.device.Rig.Companion.sha1
import de.opennoodle.gallery.core.model.DeviceKey
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Session
import de.opennoodle.gallery.core.model.SessionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.job
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** When the index looks and when the hasher runs (4.5, 4.12), with everything but the phone itself. */
@OptIn(ExperimentalCoroutinesApi::class)
class DeviceIndexTest {
  private class Signals : DeviceSignals {
    override val foreground = MutableStateFlow(false)
    override val resumes = MutableSharedFlow<Unit>()
    val said = MutableSharedFlow<Unit>(extraBufferCapacity = 100)

    /** Runs when somebody begins to watch, before anything is heard. */
    var onWatch: suspend () -> Unit = {}
    override val changes = said.onSubscription {
      onWatch()
      emit(Unit)
    }
    override val screenOn = MutableStateFlow(true)
  }

  private class App(val rig: Rig, scope: CoroutineScope, val signals: Signals = Signals()) {
    val phone = rig.phone
    val session = MutableStateFlow<SessionState>(SessionState.SignedOut)
    val problems = CopyOnWriteArrayList<String>()
    val index = DeviceIndex(scope, phone, rig.store, phone, session, signals, { 7 }, { what, _ -> problems += what })

    fun signIn() {
      session.value = SessionState.Active(Session(rig.account, 1))
    }

    suspend fun open() {
      signals.foreground.value = true
      until { index.index.value.phase == IndexPhase.UpToDate }
    }

    /** The store says so, as it does after every change. */
    suspend fun changed() {
      signals.said.emit(Unit)
    }

    suspend fun until(condition: suspend () -> Boolean) = withTimeout(LONG) { while (!condition()) delay(5) }
  }

  private fun app(screenOn: Boolean = true, block: suspend App.() -> Unit) = rig {
    page = 1_000
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val app = App(this, scope, Signals().also { it.screenOn.value = screenOn })
    app.index.start()
    app.until { app.signals.resumes.subscriptionCount.value > 0 }
    try {
      app.block()
    } finally {
      scope.coroutineContext.job.cancelAndJoin()
    }
  }

  @Test
  fun `opening the app indexes the phone without a server or an account`() = app {
    phone.add("a.jpg")
    phone.add("b.jpg", volume = CARD)
    assertEquals(IndexPhase.Unknown, index.index.value.phase)
    delay(100)
    assertEquals(0, phone.reads)
    open()
    assertEquals(listOf("a.jpg", "b.jpg"), rig.names())
    assertEquals(listOf(7L, 0, emptySet<String>(), DeviceAccess(MediaAccess.Full, true)), index.index.value.let { listOf(it.completedAt, it.skipped, it.missingVolumes, it.access) })
    phone.unmount(CARD)
    changed()
    until { index.index.value.missingVolumes == setOf(CARD) }
  }

  @Test
  fun `a photo taken with the app open is there before it is hashed`() = app {
    signIn()
    open()
    val hashing = CountDownLatch(1)
    phone.faults["new.jpg"] = { hashing.await(LONG, TimeUnit.MILLISECONDS); null }
    phone.add("new.jpg")
    changed()
    until { rig.names() == listOf("new.jpg") }
    assertEquals("pending", rig.row("new.jpg").state)
    hashing.countDown()
    until { rig.row("new.jpg").state == "hashed" }
  }

  /** The app on a clock of its own, in front and idle. */
  private fun inFront(block: suspend TestScope.(App) -> Unit) = timed { rig ->
    rig.page = 1_000
    val app = App(rig, backgroundScope)
    app.index.start()
    app.signals.foreground.value = true
    advanceTimeBy(10_000)
    assertEquals(IndexPhase.UpToDate, app.index.index.value.phase)
    block(app)
  }

  @Test
  fun `a photo taken with the app open is there within two seconds, whenever it last looked`() = inFront { app ->
    app.changed()
    runCurrent()
    app.phone.add("new.jpg")
    app.changed()
    advanceTimeBy(2_000)
    assertEquals(listOf("new.jpg"), app.rig.names())
  }

  @Test
  fun `a photo taken while the app was away is there within two seconds of returning`() = inFront { app ->
    app.signals.foreground.value = false
    runCurrent()
    app.phone.add("new.jpg")
    app.changed()
    advanceTimeBy(60_000)
    assertEquals(emptyList<String>(), app.rig.names())
    app.signals.foreground.value = true
    advanceTimeBy(2_000)
    assertEquals(listOf("new.jpg"), app.rig.names())
  }

  /** It takes a moment until the phone tells what changes: what did before is nothing it would tell of. */
  @Test
  fun `a photo taken while the app begins to watch is found`() = inFront { app ->
    app.signals.foreground.value = false
    runCurrent()
    val reads = app.phone.reads
    app.signals.onWatch = {
      delay(300)
      assertEquals("not before it watches", reads, app.phone.reads)
      app.phone.add("new.jpg")
    }
    app.signals.foreground.value = true
    advanceTimeBy(2_000)
    assertEquals(listOf("new.jpg"), app.rig.names())
  }

  @Test
  fun `a burst is a few scans, and its last photo is found`() = inFront { app ->
    val reads = app.phone.reads
    for (i in 1..40) {
      app.phone.add("$i.jpg")
      app.changed()
      advanceTimeBy(5)
    }
    advanceTimeBy(600)
    assertEquals(40, app.rig.names().size)
    assertTrue("${app.phone.reads - reads}", app.phone.reads - reads < 4 * 8)
  }

  @Test
  fun `nothing is asked on a timer`() = app {
    phone.add("a.jpg")
    signIn()
    open()
    until { index.hashing.first { it.phase == HashPhase.UpToDate }; rig.row("a.jpg").state == "hashed" }
    // What that woke comes to an end.
    until {
      val before = phone.reads to phone.opened
      delay(1_500)
      before == phone.reads to phone.opened
    }
  }

  @Test
  fun `permission given or taken in a dialog counts when the app is in front again`() = app {
    phone.add("a.jpg").picked = true
    phone.add("b.jpg")
    phone.media = MediaAccess.None
    signals.foreground.value = true
    until { index.index.value.phase == IndexPhase.NoAccess }
    for ((media, names) in listOf(MediaAccess.Partial to listOf("a.jpg"), MediaAccess.Full to listOf("a.jpg", "b.jpg"), MediaAccess.None to listOf("a.jpg", "b.jpg"))) {
      phone.media = media
      signals.resumes.emit(Unit)
      until { index.access.value.media == media && rig.names() == names && index.index.value.access.media == media }
    }
    // What was known when access ended stays known.
    until { index.index.value.phase == IndexPhase.NoAccess && index.index.value.completedAt == 7L }
    phone.media = MediaAccess.Partial
    phone.files.forEach { it.picked = true }
    index.refresh()
    assertEquals(listOf("a.jpg", "b.jpg"), rig.names())
  }

  @Test
  fun `a store that cannot be read is an error that is told, kept and tried again`() = app {
    val broken = AtomicInteger(2)
    phone.add("a.jpg")
    phone.onRead = { if (broken.get() > 0 && broken.decrementAndGet() >= 0) throw MediaReadException("starting up") }
    signals.foreground.value = true
    until { index.index.value.phase is IndexPhase.Failed }
    assertEquals(null, index.index.value.completedAt)
    assertTrue("$problems", "starting up" in problems.first())
    until { rig.names() == listOf("a.jpg") }
  }

  @Test
  fun `hashing is for whoever is signed in, and stops when nobody is`() = app {
    for (i in 1..3) phone.add("$i.jpg")
    open()
    assertEquals(HashPhase.SignedOut, index.hashing.first().phase)
    delay(200)
    assertEquals(0, phone.opened)
    signIn()
    until { index.hashing.first { it.phase == HashPhase.UpToDate }.counts.hashed == 3 }
    for (ended in listOf(SessionState.SignedOut, SessionState.Expired(rig.account))) {
      session.value = ended
      until { index.hashing.first { it.phase == HashPhase.SignedOut }.counts.hashed == 0 }
      val opened = phone.opened
      phone.add("while $ended.jpg")
      changed()
      until { rig.names().any { "$ended" in it } }
      delay(200)
      assertEquals(opened, phone.opened)
      signIn()
      until { rig.index().all { it.state == "hashed" } }
    }
  }

  @Test
  fun `without the permission for originals hashing waits and says so`() = app {
    phone.add("a.jpg")
    phone.location = false
    signIn()
    open()
    until { index.hashing.first { it.phase == HashPhase.NeedsMediaLocation }.counts.waiting == 1 }
    assertEquals(0, phone.opened)
    phone.location = true
    signals.resumes.emit(Unit)
    until { rig.row("a.jpg").state == "hashed" }
    phone.media = MediaAccess.None
    signals.resumes.emit(Unit)
    until { index.hashing.first().phase == HashPhase.NoAccess }
  }

  @Test
  fun `choosing an album hashes it, as the account's choice`() = app {
    phone.add("a.jpg", "Pictures/Trip/")
    signIn()
    open()
    val album = index.albums(rig.account).first().single()
    assertEquals(listOf("Trip", 1, AlbumSelection.None, false), listOf(album.name, album.count, album.selection, album.isShown))
    index.choose(rig.account, mapOf(album.id to AlbumSelection.Selected))
    until { rig.row("a.jpg").state == "hashed" }
    assertEquals(AlbumSelection.None, index.albums(null).first().single().selection)
    assertEquals(DeviceAlbumId(PRIMARY, Phone.bucket("Pictures/Trip/")), album.id)
  }

  @Test
  fun `choices, links and checksums survive every end of a session and wait for their account`() = app {
    val other = Session(rig.account.copy(userId = RemoteId(2, 2)), 2)
    val trip = DeviceAlbumId(PRIMARY, Phone.bucket("Pictures/Trip/"))
    phone.add("0.jpg", "Pictures/Trip/")
    signIn()
    open()
    index.choose(rig.account, mapOf(trip to AlbumSelection.Selected))
    rig.db.write { linkAlbum(rig.account, trip.volume, trip.bucketId, RemoteId(9, 9)) }
    suspend fun links() = rig.db.read { long("SELECT count(*) FROM device_album_link") }
    for ((i, reason) in SessionEnd.entries.withIndex()) {
      until { rig.index().all { it.state == "hashed" } }
      assertEquals("$reason", emptySet<AccountData>(), reason.clears.intersect(setOf(AccountData.AlbumChoices, AccountData.DeviceAlbumLinks, AccountData.Hashes)))
      session.value = when (reason) {
        SessionEnd.SignedOut -> SessionState.SignedOut
        SessionEnd.Expired -> SessionState.Expired(rig.account)
        SessionEnd.Replaced -> SessionState.Active(other)
      }
      // What a hook may do with this database.
      if (AccountData.RemoteTables in reason.clears) rig.db.write { wipeRemote() }
      phone.add("${i + 1}.jpg", "Pictures/Trip/")
      changed()
      until { rig.names().size == i + 2 }
      delay(200)
      // Nobody who is signed in now chose it.
      assertEquals("$reason", "pending", rig.row("${i + 1}.jpg").state)
      assertEquals("$reason", AlbumSelection.None, index.albums(other.account).first().single().selection)
      assertEquals("$reason", AlbumSelection.Selected, index.albums(rig.account).first().single().selection)
      assertEquals("$reason", 1L, links())
      signIn()
    }
    until { rig.index().all { it.state == "hashed" } }
  }

  @Test
  fun `a file the index is behind on is looked at, without waiting for the store to say so`() = app {
    phone.add("a.jpg")
    open()
    phone.edit(phone.files.single(), "edited")
    signIn()
    until { rig.row("a.jpg").size == 6L }
    index.retryFailed()
    until { rig.row("a.jpg").checksum == hex("edited") }
  }

  @Test
  fun `the uploader reads the version there is now and stores what it sent`() = app {
    val file = phone.add("a.jpg")
    open()
    val key = DeviceKey(PRIMARY, "$PRIMARY-1", file.id)
    val version = index.currentVersion(key)!!
    assertEquals(FileVersion("bytes of a.jpg".length.toLong(), 1_000_000, file.generation), version)
    assertTrue(index.storeChecksum(key, version, sha1("bytes of a.jpg")))
    assertEquals(hex("bytes of a.jpg"), rig.row("a.jpg").checksum)
    index.rememberUploaded(key, sha1("bytes of a.jpg"))
    assertEquals(hex("bytes of a.jpg"), rig.row("a.jpg").previous)
    assertFalse(index.storeChecksum(key, version.copy(size = 1), sha1("x")))
    assertNull(index.currentVersion(key.copy(storeVersion = "older")))
    phone.offload(file)
    assertNull(index.currentVersion(key))
    phone.delete(file)
    assertNull(index.currentVersion(key))
  }

  @Test
  fun `the screen decides how many files are read at once`() = app(screenOn = false) {
    val running = AtomicInteger()
    val most = AtomicInteger()
    val screen = CountDownLatch(1)
    val four = CountDownLatch(4)
    for (i in 1..30) {
      phone.add("$i.jpg")
      phone.faults["$i.jpg"] = {
        most.accumulateAndGet(running.incrementAndGet(), ::maxOf)
        Thread.sleep(30)
        // Some while it is off, the rest when it is on: the first of those wait for each other.
        if (phone.opened > 5) {
          screen.await(LONG, TimeUnit.MILLISECONDS)
          four.countDown()
          four.await(LONG, TimeUnit.MILLISECONDS)
        }
        running.decrementAndGet()
        null
      }
    }
    open()
    signIn()
    until { phone.opened > 5 }
    delay(200)
    assertEquals(1, most.get())
    signals.screenOn.value = true
    screen.countDown()
    until { rig.index().all { it.state == "hashed" } }
    assertEquals(4, most.get())
  }
}
