package de.opennoodle.gallery.core.backup

import de.opennoodle.gallery.core.api.BackupCursor
import de.opennoodle.gallery.core.api.BackupFacts
import de.opennoodle.gallery.core.device.Phone
import de.opennoodle.gallery.core.model.Session
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.coroutines.CoroutineContext

/** What runs while no screen of the app is up, over an Android with its habits. */
class BackgroundBackupTest : BackupTest() {
  private val system get() = install.system

  /** Android looks whether something can begin, until [condition]. */
  private suspend fun ticking(what: String, condition: suspend () -> Boolean) = until(what) {
    system.tick()
    condition()
  }

  private suspend fun App.settled() {
    delay(700)
    until("nothing runs") { background.running.value.isEmpty() }
    delay(300)
    system.sweep()
  }

  private suspend fun App.runs() = journal.runs(account, 50)

  /** What Android has: a one-off job that has ended stays in the list only until the next tick sweeps it, and is not there. */
  private fun kinds() = system.jobs.filterValues { !it.isOver }.keys.toSet()

  @Test
  fun `a photo taken with the app closed is uploaded by what watches for it, which is there again afterwards`() = app {
    setUp(me)
    begin()
    until("armed") { RunKind.NewPhotos in kinds() }
    val first = system.jobs.getValue(RunKind.NewPhotos)
    phone.add("a.jpg")
    system.photo()
    ticking("uploaded") { names() == listOf("a.jpg") }
    settled()
    assertNotNull(system.jobs[RunKind.NewPhotos])
    assertTrue("put again", system.jobs.getValue(RunKind.NewPhotos) !== first)
    phone.add("b.jpg")
    system.photo()
    ticking("the next one") { names().size == 2 }
    assertEquals(setOf(RunKind.Upload), runs().map { it.kind }.toSet())
    until("ended") { runs().all { it.end?.why == RunEnded.Done } }
    assertEquals(2, runs().sumOf { it.uploaded })
  }

  @Test
  fun `a job that breaks on something unforeseen is written down as failed, by what broke, and what watches stays`() = app {
    setUp(me)
    begin()
    until("armed") { RunKind.NewPhotos in kinds() }
    var broken = true
    onStep = { if (broken && it == "upload: before") throw IllegalStateException("unforeseen") }
    phone.add("a.jpg")
    system.photo()
    // Another upload run may already be under way by the time this one is read.
    ticking("it failed") { runs().any { it.kind == RunKind.Upload && it.end?.why == RunEnded.Failed } }
    assertEquals(RunEnd(RunEnded.Failed, "IllegalStateException"), runs().first { it.kind == RunKind.Upload && it.end?.why == RunEnded.Failed }.end)
    broken = false
    settled()
    assertTrue("still watched: ${kinds()}", RunKind.NewPhotos in kinds())
  }

  @Test
  fun `the job that uploads is there before the app is left, and goes on without a gap`() = app {
    repeat(30) { phone.add("$it.jpg") }
    setUp(me)
    index()
    syncs()
    val holds = CountDownLatch(1)
    cloud.before = {
      if (it.isUpload()) {
        holds.awaitLong()
        Thread.sleep(20)
      }
      null
    }
    show(true)
    begin(visible = true)
    // Begun is not enough: it looks at the phone and the network first, and left before it holds the uploader, the upload stops.
    ticking("the job holds the uploader") { RunReason.Job in engine.heldFor.value }
    holds.countDown()
    until("some") { names().size in 1..20 }
    val before = uploads().size
    show(false)
    var gap = 0
    while (names().size < 30) {
      delay(10)
      if (engine.uploading.value.isEmpty()) gap++ else gap = 0
      assertTrue("nothing is on its way after ${names().size} of which $before before", gap < 20)
    }
    settled()
    assertEquals(1, system.begun.count { it == RunKind.Upload })
    assertEquals(30, uploads().count { it.created })
  }

  private suspend fun App.idle() {
    until("idle") {
      system.tick()
      engine.stopped.value == Stop.Done && RunKind.Upload !in kinds() && background.running.value.isEmpty()
    }
    settled()
  }

  @Test
  fun `the job begins with the first upload, when there was nothing to do before`() = app {
    setUp(me)
    syncs()
    show(true)
    begin(visible = true)
    until("armed") { RunKind.NewPhotos in kinds() }
    idle()
    cloud.before = {
      if (it.isUpload()) Thread.sleep(30)
      null
    }
    repeat(30) { phone.add("$it.jpg") }
    index()
    ticking("the job runs") { RunKind.Upload in background.running.value }
    assertTrue("while it uploads: ${names().size}", names().size < 30)
    show(false)
    ticking("all") { names().size == 30 }
  }

  @Test
  fun `what could not go while the app was open is left to a job`() = app {
    setUp(me)
    syncs()
    show(true)
    begin(visible = true)
    until("armed") { RunKind.NewPhotos in kinds() }
    idle()
    cloud.before = { MockResponse.Builder().code(503).build() }
    phone.add("a.jpg")
    index()
    until("in trouble") { engine.stopped.value is Stop.Blocked }
    settled()
    show(false)
    until("a job") { RunKind.Upload in kinds() }
  }

  @Test
  fun `without a job what is on its way ends with the app, as Android wants it`() = app {
    repeat(30) { phone.add("$it.jpg") }
    setUp(me)
    index()
    syncs()
    cloud.before = {
      if (it.isUpload()) Thread.sleep(30)
      null
    }
    show(true)
    begin(visible = true)
    until("some") { names().size in 1..20 }
    show(false)
    delay(300)
    assertEquals(emptyMap<Source, UploadingFile>(), engine.uploading.value)
    assertNotNull("but it is there and may begin", system.jobs[RunKind.Upload])
    ticking("the rest") { names().size == 30 }
  }

  @Test
  fun `signed out nothing is there, and what runs ends`() = app {
    phone.add("a.jpg")
    setUp(me)
    begin()
    until("armed") { RunKind.Periodic in kinds() }
    until("the alarm") { system.alarmAt != null }
    cloud.before = {
      if (it.isUpload()) Thread.sleep(200)
      null
    }
    ticking("it runs") { engine.uploading.value.isNotEmpty() }
    sessions.signOut()
    until("gone") { kinds().isEmpty() && background.running.value.isEmpty() && system.alarmAt == null }
    system.tick()
    delay(200)
    assertEquals(0, system.begun.count { it == RunKind.Periodic && it in background.running.value })
    assertNull(journal.watch().armedAt)
  }

  @Test
  fun `backup off, checksums and sync go on and nothing is uploaded`() = app {
    phone.add("a.jpg")
    signIn(me)
    choose(Phone.CAMERA)
    cloud.store(me, "other".toByteArray())
    begin()
    until("armed") { kinds() == setOf(RunKind.Periodic, RunKind.Charging) }
    system.period()
    ticking("it ran") { runs().firstOrNull()?.end?.why == RunEnded.Done }
    assertNotNull(facts.find(key(phone.files.single()))?.sha1)
    assertNotNull(sync.status.value.completedAt)
    assertEquals(emptyList<String>(), cloud.requests.filter { it == "POST /api/assets" })
  }

  @Test
  fun `a choice takes effect at once`() = app {
    setUp(me)
    begin()
    until("armed") { system.jobs[RunKind.NewPhotos]?.spec?.photos?.delayMillis == 30_000L }
    journal.choose(account, BackupSettings(true, delaySeconds = 600))
    until("the delay") { system.jobs[RunKind.NewPhotos]?.spec?.photos?.delayMillis == 600_000L }
    val periodic = system.jobs.getValue(RunKind.Periodic)
    phone.add("a.jpg")
    network(NetworkKind.Metered)
    system.photo()
    ticking("waits for an unmetered network") { system.jobs[RunKind.Upload]?.spec?.network == NetworkNeed.Unmetered }
    journal.choose(account, BackupSettings(true, NetworkRules(photosOnMobileData = true)))
    ticking("uploaded") { names().size == 1 }
    assertTrue("its period was not begun anew", system.jobs.getValue(RunKind.Periodic) === periodic)
    turn(false)
    until("off") { RunKind.NewPhotos !in kinds() && RunKind.Upload !in kinds() }
  }

  @Test
  fun `the network goes and comes back, and the rest follows by itself`() = app {
    repeat(10) { phone.add("$it.jpg") }
    setUp(me)
    index()
    syncs()
    begin()
    cloud.before = {
      if (it.isUpload()) Thread.sleep(30)
      null
    }
    ticking("some") { names().size in 2..7 }
    network(NetworkKind.None)
    system.tick()
    settled()
    val there = names().size
    assertTrue("$there", there < 10)
    assertTrue(runs().any { it.end == RunEnd(RunEnded.Stopped, "${Android.CONNECTIVITY}") })
    assertNotNull(system.jobs[RunKind.Upload])
    network(NetworkKind.Unmetered)
    install.clock += 60_000
    ticking("the rest") { names().size == 10 }
    assertEquals(10, uploads().count { it.created })
  }

  @Test
  fun `charging only, it waits for the charger`() = app {
    phone.add("a.jpg")
    setUp(me)
    journal.choose(account, BackupSettings(true, chargingOnly = true))
    charging(false)
    index()
    syncs()
    begin()
    ticking("it waits") { system.jobs[RunKind.Upload]?.spec?.charging == true }
    delay(300)
    system.tick()
    delay(300)
    assertEquals(emptyList<String>(), names())
    assertEquals(GlobalReason.NotCharging, status().reason)
    charging(true)
    ticking("uploaded") { names().size == 1 }
  }

  @Test
  fun `a low battery stops what nobody asked for, and not what somebody did`() = app {
    phone.add("a.jpg")
    phone.add("private.jpg", "Pictures/Private/")
    setUp(me)
    index()
    syncs()
    batteryLow(true)
    begin()
    until("waits") { RunKind.Upload in kinds() }
    engine.request(listOf(key(phone.files.last())))
    ticking("the one asked for") { names() == listOf("private.jpg") }
    settled()
    assertEquals(1, names().size)
    batteryLow(false)
    install.clock += 3_600_000
    ticking("both") { names().size == 2 }
  }

  @Test
  fun `what is asked for now is a transfer, and where Android refuses that, a job`() = app {
    phone.add("a.jpg")
    setUp(me)
    show(true)
    begin(visible = true)
    until("armed") { RunKind.Periodic in kinds() }
    assertEquals(BackgroundBackup.Begun.Transfer, background.backUpNow())
    assertNotNull(system.jobs[RunKind.Transfer])
    ticking("uploaded") { names().size == 1 }
    settled()
    assertNull(system.jobs[RunKind.Transfer])
    system.refuseTransfers = true
    assertEquals(BackgroundBackup.Begun.Job, background.backUpNow())
    system.refuseAll = true
    until("the job ran") { system.tick(); RunKind.Upload !in kinds() && background.running.value.isEmpty() }
    assertEquals(BackgroundBackup.Begun.Nothing, background.backUpNow())
    system.refuseAll = false
    system.refuseTransfers = false
    show(false)
    assertEquals("not while the app is hidden", BackgroundBackup.Begun.Job, background.backUpNow())
  }

  @Test
  fun `a transfer takes over from the job, without a gap`() = app {
    repeat(30) { phone.add("$it.jpg") }
    setUp(me)
    index()
    syncs()
    cloud.before = {
      if (it.isUpload()) Thread.sleep(20)
      null
    }
    show(true)
    begin(visible = true)
    ticking("the job runs") { RunKind.Upload in background.running.value && names().size in 1..15 }
    background.backUpNow()
    ticking("the transfer runs alone") { background.running.value == setOf(RunKind.Transfer) }
    assertTrue("${names().size}", names().size < 30)
    show(false)
    ticking("all") { names().size == 30 }
    settled()
    assertEquals(30, uploads().size)
    assertEquals(RunEnd(RunEnded.Done, "a transfer took over"), runs().single { it.kind == RunKind.Upload }.end)
  }

  @Test
  fun `before Android 14 what is asked for now is a service`() = app {
    system.sdk = 33
    phone.add("a.jpg")
    setUp(me)
    show(true)
    begin(visible = true)
    until("armed") { RunKind.Periodic in kinds() }
    assertEquals(BackgroundBackup.Begun.Transfer, background.backUpNow())
    until("uploaded") { names().size == 1 }
    until("the service is gone") { !system.service }
    until("and what would have taken over") { RunKind.Upload !in kinds() }
    assertEquals(RunKind.Service, runs().last().kind)
  }

  /**
   * Closing the app ends its work one by one, the oldest first. What was begun before this has ended for a while when the rest ends, as
   * on a busy machine.
   */
  private fun App.endsSlowly() {
    scope.launch(Dispatchers.Unconfined) { suspendCancellableCoroutine<Unit> { it.invokeOnCancellation { Thread.sleep(500) } } }
  }

  /** Found on an emulator: Android 11 to 13 begin no service again whose process was killed. */
  @Test
  fun `before Android 14 a job takes over from a service whose process was killed`() {
    system.sdk = 33
    app {
      repeat(10) { phone.add("$it.jpg") }
      setUp(me)
      endsSlowly()
      index()
      syncs()
      val some = CountDownLatch(3)
      val hold = CountDownLatch(1)
      cloud.before = {
        if (it.isUpload()) {
          some.countDown()
          if (some.count == 0L) hold.await(2, TimeUnit.SECONDS)
        }
        null
      }
      show(true)
      begin(visible = true)
      until("armed") { RunKind.Periodic in kinds() }
      background.backUpNow()
      until("in the middle") { some.count == 0L && system.jobs[RunKind.Upload]?.let { it.spec.at > install.clock } == true }
      show(false)
      delay(200)
      assertEquals("the service alone", setOf(RunKind.Service), background.running.value)
      install.crash()
    }
    cloud.before = { null }
    assertTrue(names().size < 10)
    install.clock += 11 * 60_000
    // Nothing else would begin the process.
    assertTrue("${system.jobs[RunKind.Upload]?.spec}", system.jobs.getValue(RunKind.Upload).spec.at <= install.clock)
    app {
      begin()
      ticking("the rest") { names().size == 10 }
      assertEquals(10, uploads().count { it.created })
      settled()
      assertNull(system.jobs[RunKind.Upload])
    }
  }

  @Test
  fun `a transfer stays at it through a server that is away for a moment, and heeds neither charger nor battery`() = app {
    phone.add("a.jpg")
    setUp(me)
    journal.choose(account, BackupSettings(true, chargingOnly = true))
    charging(false)
    batteryLow(true)
    index()
    syncs()
    // Away for a while of the phone's clock, which only the transfer's waits between its tries move. Found flaky while it was away
    // for five requests: the transfer did not wait between its tries at all, so whether it outlasted the server depended on
    // how many of them the screen's uploader had used up, and on which tries failed without asking.
    val back = install.clock + 20_000
    cloud.before = { if (!it.url.encodedPath.endsWith("/ping") && install.clock < back) MockResponse.Builder().code(503).build() else null }
    show(true)
    begin(visible = true)
    until("armed") { RunKind.Periodic in kinds() }
    background.backUpNow()
    // Left before it begins, so that only the transfer is there to send it once the server is back.
    show(false)
    ticking("it runs") { RunKind.Transfer in background.running.value }
    ticking("uploaded") { names().size == 1 }
    assertTrue("it waited for the server", install.clock >= back)
    assertNull("waiting is no pause of the user's", journal.settingsNow(account).pausedUntil)
    assertEquals(listOf(RunKind.Transfer), runs().filter { it.uploaded > 0 || it.end == null }.map { it.kind })
  }

  @Test
  fun `what is too large for a job is given a run that may take long when the app is next opened`() = app {
    // Found in review: a large video that every job stopped in was left to "Back up now", which nobody was told to tap.
    phone.add("big.mp4")
    setUp(me)
    index()
    syncs()
    cutInAJob(after = 6 * 60_000L)
    cutInAJob(after = 6 * 60_000L)
    begin(visible = false)
    until("armed") { RunKind.Periodic in kinds() }
    assertFalse(RunKind.Transfer in kinds())
    show(true)
    until("a transfer") { RunKind.Transfer in kinds() }
    ticking("sent") { names() == listOf("big.mp4") }
  }

  @Test
  fun `what jobs were stopped in and is gone since brings no run that may take long`() = app {
    // Found in review: what jobs had been stopped in was counted for a file deleted since, and every opening of the app began a
    // transfer for nothing.
    val big = phone.add("big.mp4")
    setUp(me)
    index()
    syncs()
    cutInAJob(after = 6 * 60_000L)
    cutInAJob(after = 6 * 60_000L)
    phone.delete(big)
    index()
    assertDone(0, run(RunReason.Job))
    assertEquals(0, journal.tooLargeForJobs(account))
    begin(visible = false)
    until("armed") { RunKind.Periodic in kinds() }
    show(true)
    delay(500)
    assertFalse(RunKind.Transfer in kinds())
  }

  @Test
  fun `turning on a large backup is asking for it, a small one is not`() = app {
    repeat(25) { phone.add("$it.jpg") }
    signIn(me)
    choose(Phone.CAMERA)
    index()
    syncs()
    show(true)
    begin(visible = true)
    until("armed") { RunKind.Periodic in kinds() }
    cloud.before = {
      if (it.isUpload()) Thread.sleep(50)
      null
    }
    turn(true)
    until("a transfer") { RunKind.Transfer in kinds() }
    ticking("all") { names().size == 25 }
    settled()
    turn(false)
    phone.add("one more.jpg")
    scan()
    hash()
    delay(300)
    val puts = system.puts.count { it.kind == RunKind.Transfer }
    turn(true)
    ticking("it too") { names().size == 26 }
    assertEquals(puts, system.puts.count { it.kind == RunKind.Transfer })
  }

  @Test
  fun `a pause holds until it is over, and not what the user asks for`() = app {
    repeat(3) { phone.add("$it.jpg") }
    phone.add("private.jpg", "Pictures/Private/")
    setUp(me)
    index()
    syncs()
    begin()
    until("armed") { RunKind.Upload in kinds() }
    background.pause(install.clock + 3_600_000)
    until("put off") { system.jobs[RunKind.Upload]?.spec?.at == install.clock + 3_600_000 || system.jobs[RunKind.Upload] == null }
    system.tick()
    settled()
    assertEquals(emptyList<String>(), names())
    assertEquals(GlobalReason.Paused, status().reason)
    engine.request(listOf(key(phone.files.last())))
    ticking("the one asked for") { names() == listOf("private.jpg") }
    settled()
    until("the rest is put off") { (system.jobs[RunKind.Upload]?.spec?.at ?: 0) >= install.clock + 3_600_000 }
    install.clock += 3_600_001
    ticking("the rest") { names().size == 4 }
    background.pause(install.clock + 30 * 24 * 3_600_000L)
    assertFalse("a clock that was set back makes no pause of a month", status().reason == GlobalReason.Paused)
  }

  /** Found on an emulator: the photo was hashed after the plan was read and before anybody asked whether anything is being hashed. */
  @Test
  fun `a photo that is hashed while the plan is read is not left to a later job`() = runBlocking {
    val slow = { facts: BackupFacts ->
      object : BackupFacts by facts {
        override suspend fun work(session: Session, after: BackupCursor?, limit: Int) = facts.work(session, after, limit).also { if (limit != UploadQueue.TOP) delay(300) }
      }
    }
    App(install, cloud.address, wrapFacts = slow).use { app ->
      withTimeout(30_000) {
        app.setUp(me)
        app.syncs()
        app.begin()
        until("armed") { RunKind.NewPhotos in kinds() }
        until("it has looked") { system.tick(); RunKind.Upload !in kinds() && app.background.running.value.isEmpty() }
        phone(install).onHashed = { Thread.sleep(150) }
        phone(install).add("a.jpg")
        system.photo()
        ticking("uploaded") { names() == listOf("a.jpg") }
      }
    }
  }

  @Test
  fun `asking for it ends a pause, and what failed is tried at once`() = app {
    phone.add("a.jpg")
    setUp(me)
    index()
    syncs()
    onUploads(times = 1) { Cloud.error(400, "no") }
    run()
    assertEquals(1, journal.attempts(account).size)
    background.pause(install.clock + 3_600_000)
    show(true)
    begin(visible = true)
    until("armed") { RunKind.Periodic in kinds() }
    background.backUpNow()
    ticking("uploaded") { names().size == 1 }
    assertNull(journal.settings(account).first().pausedUntil)
  }

  /** Android 15 and later: the network is there, and not for an app nobody sees, until a moment after its job has begun. */
  @Test
  fun `a job whose network comes a moment late waits for it`() = app {
    phone.add("a.jpg")
    setUp(me)
    index()
    syncs()
    begin()
    conditions.network.value = NetworkKind.None
    ticking("it runs") { RunKind.Upload in background.running.value }
    delay(400)
    assertEquals(emptyList<BackgroundRun>(), runs().filter { it.end != null })
    conditions.network.value = NetworkKind.Unmetered
    ticking("uploaded") { names().size == 1 }
    assertEquals(1, runs().size)
  }

  @Test
  fun `a reboot takes what watches for photos, and the next start puts it back, and looks what was taken meanwhile`() {
    app {
      setUp(me)
      syncs()
      begin()
      until("armed") { RunKind.NewPhotos in kinds() && system.alarmAt != null }
      until("it has looked") { system.tick(); RunKind.Upload !in kinds() && background.running.value.isEmpty() }
    }
    system.reboot()
    phone(install).add("meanwhile.jpg")
    assertEquals(setOf(RunKind.Periodic, RunKind.Charging), kinds())
    assertNull(system.alarmAt)
    app {
      begin()
      background.wokenUp()
      assertTrue(RunKind.NewPhotos in kinds())
      assertNotNull(system.alarmAt)
      assertNull("a reboot is no interruption", background.report().interruption)
      ticking("what nobody was told of") { names() == listOf("meanwhile.jpg") }
    }
  }

  @Test
  fun `after a force stop the next start puts everything back and says since when nothing ran`() {
    app {
      setUp(me)
      begin()
      until("armed") { RunKind.NewPhotos in kinds() && journal.watch().armedAt != null }
    }
    install.clock += 1_000
    system.forceStop()
    val at = install.clock
    phone(install).add("missed.jpg")
    install.clock += 5 * 24 * 3_600_000L
    app {
      begin()
      until("all is back") { kinds().containsAll(setOf(RunKind.NewPhotos, RunKind.Periodic, RunKind.Charging)) }
      assertEquals(Interruption(at, InterruptedBy.ForceStop), background.report().interruption)
      ticking("what was missed") { names() == listOf("missed.jpg") }
      background.interruptionSeen()
    }
    app {
      begin()
      background.wokenUp()
      assertNull("once", background.report().interruption)
    }
  }

  @Test
  fun `stop in the Task Manager ends a transfer, and the triggers go on`() {
    app {
      setUp(me)
      show(true)
      begin(visible = true)
      until("armed") { RunKind.NewPhotos in kinds() && journal.watch().armedAt != null }
      background.backUpNow()
    }
    install.clock += 1_000
    system.taskManager()
    phone(install).add("later.jpg")
    system.photo()
    app {
      begin()
      ticking("uploaded all the same") { names() == listOf("later.jpg") }
      assertNull(background.report().interruption)
    }
  }

  @Test
  fun `a process that ends under a run leaves a run that died, and Android begins it again`() {
    app {
      phone.add("a.jpg")
      setUp(me)
      index()
      syncs()
      cloud.before = {
        if (it.isUpload()) Thread.sleep(500)
        null
      }
      begin()
      ticking("it runs") { engine.uploading.value.isNotEmpty() }
      install.system.exits += Exit(install.clock + 10, ExitReason.LowMemory, "lmk")
      install.crash()
    }
    cloud.before = { null }
    // Also when the clock was set back meanwhile.
    install.clock -= 3_600_000
    app {
      begin()
      ticking("uploaded") { names().size == 1 }
      val died = runs().last()
      assertEquals(RunEnd(RunEnded.Died, "LowMemory: lmk"), died.end)
      assertEquals(1, uploads().count { it.created })
    }
  }

  @Test
  fun `a server that is away is asked less and less often`() = app {
    phone.add("a.jpg")
    setUp(me)
    index()
    syncs()
    cloud.before = { MockResponse.Builder().code(502).build() }
    begin()
    val waits = ArrayList<Long>()
    repeat(5) { round ->
      ticking("run $round") { runs().count { it.kind == RunKind.Upload && it.end?.why == RunEnded.Blocked } > round }
      settled()
      until("next") { system.jobs[RunKind.Upload]?.isRunning == false }
      waits += (system.jobs.getValue(RunKind.Upload).spec.at - install.clock) / 60_000
      install.clock = system.jobs.getValue(RunKind.Upload).spec.at
    }
    assertEquals(listOf(1L, 5, 15, 60, 60), waits)
    cloud.before = { null }
    ticking("uploaded") { names().size == 1 }
  }

  @Test
  fun `why Android stopped it is kept, and where it gives no reason there is none`() = app {
    repeat(6) { phone.add("$it.jpg") }
    setUp(me)
    index()
    syncs()
    val hold = CountDownLatch(1)
    cloud.before = {
      if (it.isUpload()) hold.await(5, TimeUnit.SECONDS)
      null
    }
    begin()
    ticking("it runs") { engine.uploading.value.isNotEmpty() }
    system.stop(RunKind.Upload, Android.QUOTA)
    hold.countDown()
    until("ended") { runs().first().end != null }
    assertEquals(RunEnd(RunEnded.Stopped, "10"), runs().first().end)
    assertNotNull("it comes again", system.jobs[RunKind.Upload])
    install.clock += 31_000
    ticking("the rest") { names().size == 6 }
    assertFalse("11 gives none", background.stopped(RunKind.Transfer, null))
  }

  @Test
  fun `its own putting again of the watch is not taken for a stop`() = app {
    setUp(me)
    begin()
    until("armed") { RunKind.NewPhotos in kinds() }
    repeat(5) {
      system.photo()
      ticking("it ran") { system.begun.count { kind -> kind == RunKind.NewPhotos } > it }
      settled()
      assertNotNull(system.jobs[RunKind.NewPhotos])
    }
    assertTrue(runs().none { it.end?.why == RunEnded.Stopped })
  }

  @Test
  fun `it is good when all is backed up, and the alarm moves with it`() = app {
    phone.add("a.jpg")
    setUp(me)
    begin()
    until("armed") { system.alarmAt != null }
    val before = system.alarmAt!!
    install.clock += 10 * 3_600_000
    ticking("uploaded") { names().size == 1 }
    ticking("good") { install.clock += 120_000; system.period(); journal.goodAt(account) != null }
    until("the alarm") { system.alarmAt!! > before }
    // A run that is still on its way moves it once more, between the two reads.
    settled()
    assertEquals(journal.goodAt(account), background.report().goodAt)
    assertEquals("three days after the last success", journal.goodAt(account)!! + 72 * 3_600_000L, system.alarmAt)
  }

  @Test
  fun `a photo that cannot be read keeps the backup from being good, so the stale alarm still tells`() = app {
    // Found on iOS: the hasher gave up on a photo, it left what waits, and a run that ended with nothing else to do counted as all
    // backed up. The notice for a backup not whole for days never came, however long the photo stayed off the server.
    phone.add("a.jpg")
    phone.add("b.jpg")
    phone.faults["b.jpg"] = Phone.broken
    setUp(me)
    begin()
    ticking("uploaded") { names() == listOf("a.jpg") }
    settled()
    // What the hasher writes once it gives up; it is tried again much later.
    db.write { execute("UPDATE device_asset SET state = 'unreadable' WHERE name = 'b.jpg'") }
    assertEquals(1, engine.status().totals!!.unreadable)
    assertEquals(0, engine.status().totals!!.waiting)
    val before = runs().count { it.end?.why == RunEnded.Done }
    ticking("a run ended with nothing to do") { install.clock += 120_000; system.period(); runs().count { it.end?.why == RunEnded.Done } > before }
    settled()
    assertNull(journal.goodAt(account))
  }

  @Test
  fun `a session the server ends while nothing uploads is told, before every job goes`() = app {
    // Found in review: a sync in the background met the 401 first, every job and the alarm were taken away, and only the end of an
    // upload ever told of it. Backup stayed off until the app was opened again.
    var told = 0
    phone.add("a.jpg")
    setUp(me)
    index()
    val notifier = object : BackupNotifier {
      override fun onSessionEnded() {
        told++
      }
    }
    val background = BackgroundBackup(scope, engine, sessions, device, sync, conditions, system, notifier, clock = { install.clock })
    system.app = background
    network(NetworkKind.None)
    conditions.foreground.value = false
    background.start()
    until("armed") { journal.watch().armedAt != null }
    assertEquals(0, told)
    sessions.onUnauthorized(session, fromVerifiedServer = true)
    until("told") { told == 1 }
    until("gone") { kinds().isEmpty() && system.alarmAt == null }
    delay(200)
    assertEquals("once", 1, told)
  }

  @Test
  fun `the alarm tells of a backup that has not been whole for three days, and no other`() = app {
    var told: Pair<Long, GlobalReason?>? = null
    phone.add("a.jpg")
    setUp(me)
    index()
    val notifier = object : BackupNotifier {
      override fun onStale(since: Long, reason: GlobalReason?) {
        told = since to reason
      }
    }
    val background = BackgroundBackup(scope, engine, sessions, device, sync, conditions, system, notifier, clock = { install.clock })
    system.app = background
    network(NetworkKind.None)
    conditions.foreground.value = false
    background.start()
    until("armed") { journal.watch().armedAt != null }
    val since = journal.watch().armedAt!!
    assertEquals("the screens count from it too while nothing was whole", since, background.report().armedAt)
    background.alarm()
    assertNull(told)
    install.clock += 73 * 3_600_000L
    background.alarm()
    assertEquals(since to GlobalReason.Offline, told)
    until("never in the past: an hour from now") { system.alarmAt == install.clock + 3_600_000L }
    turn(false)
    told = null
    until("off") { system.alarmAt == null }
    background.alarm()
    assertNull(told)
  }

  @Test
  fun `the alarm tells of it too when it is what starts the app`() = app {
    var told = 0
    phone.add("a.jpg")
    setUp(me)
    index()
    network(NetworkKind.None)
    conditions.foreground.value = false
    val notifier = object : BackupNotifier {
      override fun onStale(since: Long, reason: GlobalReason?) {
        told++
      }
    }
    fun process(scope: CoroutineScope) = BackgroundBackup(scope, engine, sessions, device, sync, conditions, system, notifier, clock = { install.clock }).also { system.app = it }
    process(scope).start()
    until("armed") { journal.watch().armedAt != null }
    install.clock += 73 * 3_600_000L
    // Of what the start launches only the first goes on, so nothing has read yet what was chosen.
    val slow = OnlyTheFirst()
    try {
      val started = process(scope + slow)
      started.start()
      started.alarm()
      assertEquals(1, told)
    } finally {
      slow.open()
    }
  }

  @OptIn(ExperimentalCoroutinesApi::class)
  private class OnlyTheFirst : CoroutineDispatcher() {
    private var first: Job? = null
    private var held: MutableList<Pair<CoroutineContext, Runnable>>? = mutableListOf()

    @Synchronized override fun dispatch(context: CoroutineContext, block: Runnable) {
      val job = context[Job]
      if (first == null) first = job
      val waiting = held
      if (waiting == null || generateSequence(job) { it.parent }.any { it === first }) Dispatchers.Default.dispatch(context, block) else waiting += context to block
    }

    @Synchronized fun open() {
      held?.forEach { (context, block) -> Dispatchers.Default.dispatch(context, block) }
      held = null
    }
  }

  @Test
  fun `a backup turned on days after signing in is not stale from the sign-in`() = app {
    // Found in review: with nothing ever whole, "nothing backed up for three days" counted from the sign-in, and was said of a
    // backup turned on a moment ago.
    var told: Long? = null
    phone.add("a.jpg")
    signIn(me)
    choose(Phone.CAMERA)
    index()
    val notifier = object : BackupNotifier {
      override fun onStale(since: Long, reason: GlobalReason?) {
        told = since
      }
    }
    val background = BackgroundBackup(scope, engine, sessions, device, sync, conditions, system, notifier, clock = { install.clock })
    system.app = background
    network(NetworkKind.None)
    conditions.foreground.value = false
    background.start()
    until("armed") { journal.watch().armedAt != null }
    install.clock += 4 * 24 * 3_600_000L
    turn(true)
    val on = install.clock
    until("an alarm") { system.alarmAt != null }
    assertEquals("the screens count from it", on, background.report().armedAt)
    background.alarm()
    assertNull(told)
    install.clock += 73 * 3_600_000L
    background.alarm()
    assertEquals(on, told)
  }

  /** Found on an emulator: whatever else made the app look at its jobs took the one away that waited for a network. */
  @Test
  fun `a job that waits for photos nobody has looked at stays, whatever happens meanwhile`() {
    app {
      setUp(me)
      syncs()
      begin()
      until("armed") { RunKind.NewPhotos in kinds() }
      until("it has looked") { system.tick(); RunKind.Upload !in kinds() && background.running.value.isEmpty() }
    }
    system.network = NetworkKind.Metered
    phone(install).add("a.jpg")
    system.photo()
    app {
      begin()
      ticking("it waits") { system.jobs[RunKind.Upload]?.spec?.network == NetworkNeed.Unmetered && background.running.value.isEmpty() }
      journal.choose(account, BackupSettings(true, delaySeconds = 5))
      delay(300)
      background.wokenUp()
      assertNotNull(system.jobs[RunKind.Upload])
    }
    app {
      begin()
      background.wokenUp()
      delay(300)
      assertNotNull("in the next process too", system.jobs[RunKind.Upload])
      assertEquals(0, status().totals!!.waiting)
      network(NetworkKind.Unmetered)
      ticking("uploaded") { names() == listOf("a.jpg") }
      settled()
      assertNull("and is gone when it has looked", system.jobs[RunKind.Upload])
    }
  }

  @Test
  fun `the jobs of one account are not those of the next`() = app {
    val you = cloud.user("you")
    phone.add("a.jpg")
    setUp(me)
    begin()
    until("armed") { RunKind.NewPhotos in kinds() }
    signIn(you)
    until("yours") { journal.settings(account).first().enabled.not() && kinds() == setOf(RunKind.Periodic, RunKind.Charging) }
    system.photo()
    system.tick()
    settled()
    assertEquals(emptyList<String>(), names(me) + names(you))
  }

  private fun phone(install: Install) = install.phone
}
