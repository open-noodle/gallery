package de.opennoodle.gallery.core.backup

import de.opennoodle.gallery.core.api.AlbumSelection
import de.opennoodle.gallery.core.api.Backoff
import de.opennoodle.gallery.core.api.BackupCursor
import de.opennoodle.gallery.core.api.BackupFacts
import de.opennoodle.gallery.core.api.HashFailure
import de.opennoodle.gallery.core.api.MediaAccess
import de.opennoodle.gallery.core.api.MediaReadException
import de.opennoodle.gallery.core.device.Phone
import de.opennoodle.gallery.core.device.Phone.Companion.CAMERA
import de.opennoodle.gallery.core.model.Session
import de.opennoodle.gallery.core.model.SessionState
import de.opennoodle.gallery.testing.conformance.LONG
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import mockwebserver3.MockResponse
import mockwebserver3.MockResponseBody
import mockwebserver3.SocketEffect
import okio.BufferedSink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Automatic backup: what goes, when, in what order, and what comes of failures. */
class UploadTest : BackupTest() {
  private val page = { code: Int -> MockResponse.Builder().code(code).addHeader("Content-Type", "text/html").body("<html>").build() }
  private val cut = { MockResponse.Builder().onResponseStart(SocketEffect.CloseSocket()).build() }

  /**
   * Found when a transfer under load ended with its photo still waiting: the server went while the plan was read, so every photo
   * was passed over for it, and the run said that nothing was left instead of what was in the way.
   */
  @Test
  fun `what comes in the way while the plan is read stops the run, and is not taken for nothing to do`() = runBlocking {
    var going: App? = null
    val lateNews = { facts: BackupFacts ->
      object : BackupFacts by facts {
        // After the run has looked whether anything is in the way, before it looks at each photo.
        override suspend fun work(session: Session, after: BackupCursor?, limit: Int) = facts.work(session, after, limit).also { going?.network(NetworkKind.None) }
      }
    }
    App(install, cloud.address, wrapFacts = lateNews).use { app ->
      app.phone.add("a.jpg")
      app.setUp(me)
      app.index()
      app.syncs()
      going = app
      val result = app.run()
      assertEquals(Stop.Blocked(GlobalReason.Offline) to 0, result.stop to result.uploaded)
      going = null
      app.network(NetworkKind.Unmetered)
      assertDone(1, app.run())
    }
  }

  @Test
  fun `new photos are uploaded, the newest first, with all that is sent with them`() = app {
    install.clock = 1_700_000_000_000
    for (name in listOf("old.jpg", "new.jpg", "clip.mp4")) {
      phone.add(name)
      phone.now += 60
    }
    phone.favorite(phone.files[1])
    phone.row = { file -> defaultRow(file).copy(durationMs = if (file.name.endsWith(".mp4")) 1_500 else null) }
    setUp(me)
    assertDone(3, backUp())
    assertEquals(listOf("clip.mp4", "new.jpg", "old.jpg"), names())
    val sent = cloud.of(me).associate { it.name to it.fields }
    val device = sent.getValue("old.jpg").getValue("deviceId")
    assertTrue(device.length > 10)
    assertEquals(
      mapOf(
        "deviceAssetId" to "100", "deviceId" to device, "fileCreatedAt" to "1970-01-01T00:16:40.000Z", "fileModifiedAt" to "1970-01-01T00:16:40.000Z",
        "isFavorite" to "false", "duration" to "0",
      ),
      sent.getValue("old.jpg"),
    )
    assertEquals("true", sent.getValue("new.jpg")["isFavorite"])
    assertEquals("1500", sent.getValue("clip.mp4")["duration"])
    for (asset in cloud.of(me)) assertEquals("the header names the bytes", true, asset.sha1 in cloud.headers)
    assertEquals(3, totals().backedUp)
  }

  @Test
  fun `a second run has nothing to do and asks the server nothing about photos`() = app {
    phone.add("a.jpg")
    setUp(me)
    backUp()
    cloud.requests.clear()
    assertDone(0, backUp())
    assertEquals(emptyList<String>(), cloud.requests.toList())
  }

  @Test
  fun `the order on disk is sending, the bytes, accepted, and then the rest`() = app {
    phone.add("a.jpg")
    setUp(me)
    backUp()
    val order = steps.filter { it in setOf("journal sending: after", "upload: before", "upload: after", "journal accept: before", "journal accept: after", "journal follow-up done: before") }
    assertEquals(
      listOf("journal sending: after", "upload: before", "upload: after", "journal accept: before", "journal accept: after", "journal follow-up done: before"),
      order,
    )
  }

  @Test
  fun `a dead connection is noticed by asking, and the photo goes out again in the same run`() = app {
    phone.add("a.jpg")
    setUp(me)
    onUploads(times = 1) { cut() }
    val result = backUp()
    // Seen once on a busy CI runner, never on a Mac: what the server saw is how it came about.
    assertEquals("${cloud.events.toList()}\n${steps.toList()}", Stop.Done to 1, result.stop to result.uploaded)
    assertEquals(listOf("a.jpg"), names())
    assertEquals("asked before each", 2, cloud.events.count { it is Cloud.Event.Checked })
  }

  @Test
  fun `an answer that got lost is not sent again`() = app {
    phone.add("a.jpg")
    setUp(me)
    var lost = false
    cloud.after = { request, answer -> if (request.isUpload() && !lost) cut().also { lost = true } else answer }
    backUp()
    assertEquals(1, uploads().size)
    assertEquals(1, totals().backedUp)
    assertEquals(emptyList<Attempt>(), journal.attempts(account))
  }

  @Test
  fun `a photo that fails waits longer each time and is never in the way of others`() = app {
    phone.add("poison.jpg")
    phone.now += 10
    setUp(me)
    onUploads { if (it.body!!.utf8().contains("poison")) cut() else null }
    val first = backUp()
    assertEquals(Stop.Done, first.stop)
    phone.add("good.jpg")
    assertEquals(1, backUp().uploaded)
    assertEquals(listOf("good.jpg"), names())
    var last = 0L
    repeat(4) {
      val attempt = journal.attempts(account).single()
      assertEquals(AttemptPhase.Checking, attempt.phase)
      val wait = attempt.nextAt - install.clock
      assertTrue("$wait after $last", wait > last)
      last = wait
      assertEquals("before its time nothing is tried", 0, run().failed)
      install.clock = attempt.nextAt
      run()
    }
    cloud.before = { null }
    install.clock += Backoff.LONGEST
    assertDone(1, run())
    assertEquals(emptyList<Attempt>(), journal.attempts(account))
  }

  @Test
  fun `a photo with which the app ends time and again lets the others go`() {
    app {
      phone.add("good.jpg")
      phone.now += 10
      phone.add("deadly.jpg")
      setUp(me)
      index()
      syncs()
      install.crash()
    }
    repeat(3) {
      runBlocking {
        App(install, cloud.address, killAt = { it == "upload: before" }).use { assertTrue(runCatching { it.run() }.exceptionOrNull() is Killed) }
      }
    }
    app {
      run()
      assertEquals(listOf("good.jpg"), names())
      install.clock += Backoff.LONGEST
      run()
      assertEquals(listOf("good.jpg", "deadly.jpg"), names())
    }
  }

  @Test
  fun `a clock that was set back does not stall a photo`() = app {
    phone.add("a.jpg")
    setUp(me)
    onUploads { cut() }
    repeat(6) {
      backUp()
      install.clock = journal.attempts(account).single().nextAt
    }
    run()
    cloud.before = { null }
    assertEquals(0, run().uploaded)
    install.clock -= 400 * Backoff.LONGEST
    assertDone(1, run())
  }

  @Test
  fun `one the server rejects waits for hours, with the server's words`() = app {
    phone.add("a.jpg")
    phone.add("b.jpg")
    setUp(me)
    cloud.after = { request, answer -> if (request.isUpload() && "a.jpg" in request.body!!.utf8()) Cloud.error(400, "File is an Exiv2 metadata blob") else answer }
    assertDone(1, backUp().copy(failed = 0))
    val attempt = journal.attempts(account).single { it.error != null }
    assertEquals(listOf(AttemptError.Rejected, "File is an Exiv2 metadata blob", AttemptPhase.Failed), listOf(attempt.error, attempt.detail, attempt.phase))
    assertTrue(attempt.nextAt - install.clock >= Backoff.REJECTED)
  }

  @Test
  fun `what the server says of a photo is plain text`() = app {
    phone.add("a.jpg")
    setUp(me)
    cloud.after = { request, answer -> if (request.isUpload()) Cloud.error(400, "No\u202E\n\n\n" + "x".repeat(5_000)) else answer }
    backUp()
    val said = journal.attempts(account).single().detail!!
    assertTrue(said, said.startsWith("No\n") && said.length <= 500 && '\u202E' !in said && "\n\n" !in said)
  }

  @Test
  fun `an answer is not read to no end`() = app {
    phone.add("a.jpg")
    setUp(me)
    var sent = 0L
    cloud.after = { request, answer ->
      if (!request.isUpload()) answer
      else MockResponse.Builder().code(201).addHeader("Content-Type", "application/json").body(object : MockResponseBody {
        override val contentLength = -1L
        override fun writeTo(sink: BufferedSink) {
          while (sent < 60_000_000) sink.write(ByteArray(64 * 1024) { 32 }).also { sent += 64 * 1024 }
        }
      }).build()
    }
    backUp()
    assertTrue("$sent", sent in 1..20_000_000)
  }

  @Test
  fun `one without a bottom is none of the server's`() = app {
    phone.add("a.jpg")
    setUp(me)
    cloud.after = { request, answer -> if (request.isUpload()) MockResponse.Builder().code(400).addHeader("Content-Type", "application/json").body("{\"id\":" + "[".repeat(70) + "1" + "]".repeat(70) + ",\"message\":\"x\"}").build() else answer }
    backUp()
    assertTrue(journal.attempts(account).none { it.error == AttemptError.Rejected })
  }

  @Test
  fun `one that a proxy finds too large says so, whatever the proxy's page`() = app {
    phone.add("a.jpg")
    phone.add("b.jpg")
    setUp(me)
    onUploads { if ("a.jpg" in it.body!!.utf8()) page(413) else null }
    assertDone(1, backUp().copy(failed = 0))
    assertEquals(AttemptError.TooLarge, journal.attempts(account).single().error)
    assertEquals(mapOf(AttemptError.TooLarge to 1), totals().failing)
  }

  @Test
  fun `a server that fails at one photo after the other is left alone`() = app {
    repeat(20) { phone.add("$it.jpg") }
    setUp(me)
    onUploads { Cloud.error(500, "Internal server error") }
    val result = backUp()
    assertEquals(Stop.Blocked(GlobalReason.ServerTrouble), result.stop)
    assertEquals(5, result.failed)
    assertEquals(GlobalReason.ServerTrouble, status().reason)
    assertEquals("the same for rejections", AttemptError.Failed, journal.attempts(account).first().error)
    cloud.before = { null }
    assertEquals("the rest goes, those that failed wait", 15 + 5, run().uploaded + run().uploaded + journal.attempts(account).size)
    install.clock += Backoff.LONGEST
    run()
    assertEquals(20, names().size)
  }

  @Test
  fun `a full quota stops all, and room ends that`() = app {
    phone.add("large.jpg", content = "x".repeat(1_000))
    phone.add("small.jpg", content = "y".repeat(10))
    phone.now += 1
    setUp(me)
    me.quota = 100
    phone.add("another large.jpg", content = "z".repeat(1_000))
    val result = backUp()
    assertEquals("what fits goes", listOf("small.jpg"), names())
    assertEquals(Stop.Blocked(GlobalReason.QuotaFull), result.stop)
    assertEquals(setOf(PhotoReason.NoRoom), engine.photos(BackupGroup.Waiting, null, 10).photos.map { it.reason }.toSet())
    phone.add("another small.jpg", content = "y2")
    assertEquals("and goes on to", 1, backUp().uploaded)
    me.quota = 10
    phone.add("tiny.jpg", content = "t")
    assertEquals(Stop.Blocked(GlobalReason.QuotaFull), backUp().stop)
    assertEquals(GlobalReason.QuotaFull, status().reason)
    assertEquals("not a photo's fault", emptyList<AttemptError?>(), journal.attempts(account).mapNotNull { it.error })
    val before = cloud.requests.count { it == "POST /api/assets" }
    assertEquals(Stop.Blocked(GlobalReason.QuotaFull), run().stop)
    assertEquals("asked how much room there is, not with a photo", before, cloud.requests.count { it == "POST /api/assets" })
    me.quota = 1_000_000
    assertEquals(3, run().uploaded)
  }

  @Test
  fun `without a server nothing is sent, and nothing is held against a photo`() = app {
    phone.add("a.jpg")
    setUp(me)
    syncs()
    cloud.before = { cut() }
    assertEquals(Stop.Blocked(GlobalReason.ServerUnreachable), backUp().stop)
    assertEquals(GlobalReason.ServerUnreachable, status().reason)
    assertEquals(emptyList<Attempt>(), journal.attempts(account))
    cloud.before = { null }
    connection.check()
    assertDone(1, run())
  }

  @Test
  fun `a login page in between is not the server`() = app {
    phone.add("a.jpg")
    setUp(me)
    syncs()
    cloud.before = { page(200) }
    assertEquals(Stop.Blocked(GlobalReason.ServerUnreachable), backUp().stop)
    assertEquals(emptyList<Attempt>(), journal.attempts(account).filter { it.phase == AttemptPhase.Failed })
  }

  // What is in the way

  @Test
  fun `backup off uploads nothing, and takes effect on what is on its way`() = app {
    phone.add("a.jpg")
    signIn(me)
    choose(CAMERA)
    assertEquals(Stop.Blocked(GlobalReason.Off), backUp().stop)
    turn(true)
    assertStops(GlobalReason.Off) { turn(false) }
    turn(true)
    assertDone(1, run())
  }

  /**
   * Found by FaultTest (seeds 1800026 and 2600180): the sign-in stops the work of the session before it replaces it. The run waited for
   * that upload for good, and every later run waited for the run.
   */
  @Test
  fun `signing in again to the same account while a photo is on its way ends the run, and the next one goes on`() = app {
    phone.add("a.jpg")
    setUp(me)
    index()
    val there = CompletableDeferred<Unit>()
    val answered = CountDownLatch(1)
    cloud.after = { request, answer ->
      if (request.isUpload()) {
        there.complete(Unit)
        answered.await(LONG, TimeUnit.MILLISECONDS)
      }
      answer
    }
    val running = scope.async { run() }
    there.await()
    var stop: Stop? = null
    onSessionSave = { stop = withTimeoutOrNull(LONG) { running.await() }?.stop }
    signIn(me)
    onSessionSave = {}
    answered.countDown()
    assertEquals(Stop.SessionOver, stop)
    // The server may have it, so it is asked about.
    assertEquals(listOf(AttemptPhase.Checking), journal.attempts(account).map { it.phase })
    assertEquals(Stop.Done, run().stop)
    assertEquals(1, cloud.of(me).size)
    assertEquals(emptyList<Attempt>(), journal.attempts(account))
  }

  @Test
  fun `a network that costs stops what is on its way unless it may`() = app {
    phone.add("a.jpg")
    setUp(me)
    assertStops(GlobalReason.NoUnmeteredNetwork) { conditions.network.value = NetworkKind.Metered }
    turn(true, NetworkRules(photosOnMobileData = true))
    assertDone(1, run())
  }

  @Test
  fun `a local network that is not allowed is in the way only of a server that does not answer`() = app {
    phone.add("a.jpg")
    setUp(me)
    syncs()
    conditions.localNetworkAllowed.value = false
    cloud.before = { page(200) }
    assertEquals(Stop.Blocked(GlobalReason.LocalNetworkNotAllowed), backUp().stop)
    cloud.before = { null }
    // It asks by itself: a VPN may lead there now.
    assertDone(1, backUp())
  }

  /** While a photo is on its way [change] happens. */
  private suspend fun App.assertStops(reason: GlobalReason, change: suspend App.() -> Unit) = coroutineScope {
    index()
    val release = CountDownLatch(1)
    val arrived = CountDownLatch(1)
    cloud.before = { request ->
      if (request.isUpload()) {
        arrived.countDown()
        release.awaitLong()
        cut()
      } else {
        null
      }
    }
    val running = async { run() }
    arrived.awaits()
    change()
    val result = running.await()
    release.countDown()
    cloud.before = { null }
    assertEquals(Stop.Blocked(reason), result.stop)
    val attempt = journal.attempts(account).single()
    assertEquals("the server may have it, and nobody is at fault", listOf(AttemptPhase.Checking, null, 0), listOf(attempt.phase, attempt.error, attempt.tries))
  }

  private suspend fun CountDownLatch.awaits() {
    while (count > 0) delay(5)
  }

  @Test
  fun `videos wait for an unmetered network while photos go`() = app {
    phone.add("a.jpg")
    phone.add("clip.mp4")
    setUp(me)
    turn(true, NetworkRules(photosOnMobileData = true))
    conditions.network.value = NetworkKind.Metered
    assertDone(1, backUp())
    assertEquals(listOf("a.jpg"), names())
    val status = status()
    assertEquals(listOf(null, null, GlobalReason.NoUnmeteredNetwork), listOf(status.reason, status.photos, status.videos))
    conditions.network.value = NetworkKind.Unmetered
    assertDone(1, run())
  }

  @Test
  fun `a low battery stops what runs in the background and nothing else`() = app {
    phone.add("a.jpg")
    phone.now += 1
    phone.add("b.jpg")
    setUp(me)
    conditions.batteryLow.value = true
    conditions.foreground.value = false
    index()
    assertEquals(Stop.Blocked(GlobalReason.BatteryLow), run(RunReason.Job).stop)
    conditions.foreground.value = true
    assertEquals(1, run(RunReason.App, Budget(uploads = 1)).uploaded)
  }

  @Test
  fun `nothing is planned while part of what the server says about the user's photos cannot be read`() = app {
    phone.add("a.jpg")
    phone.add("private.jpg", "Pictures/Private/")
    setUp(me)
    index()
    // Assets of a later server.
    val type = "AssetV9"
    me.sync.put(type, de.opennoodle.gallery.testing.conformance.SyncServerModel.data("id" to me.id))
    assertEquals(Stop.Blocked(GlobalReason.CannotReadServer), run().stop)
    assertEquals(setOf(type), status().held)
    assertNull(status().totals)
    assertEquals(0, cloud.assets.size)
    engine.request(listOf(key(phone.files.last())))
    assertEquals("what the user asks for is asked about and goes", 1, run().uploaded)
  }

  @Test
  fun `nothing is planned before a complete sync`() = app {
    phone.add("a.jpg")
    setUp(me)
    index()
    cloud.before = { if (it.url.encodedPath == "/api/sync/stream") Cloud.error(500, "x") else null }
    assertEquals(Stop.Blocked(GlobalReason.Checking), run().stop)
    assertEquals(GlobalReason.Checking, status().reason)
    assertNull(status().totals)
    assertEquals("not even asked about", 0, cloud.events.size)
    cloud.before = { null }
    assertDone(1, run())
  }

  @Test
  fun `the permission for photos and their location is missing`() = app {
    val photo = phone.add("a.jpg")
    setUp(me)
    index()
    syncs()
    phone.location = false
    device.refresh()
    assertEquals(Stop.Blocked(GlobalReason.NeedsLocation), run().stop.also { assertEquals(GlobalReason.NeedsLocation, status().reason) })
    phone.location = true
    phone.media = MediaAccess.None
    device.refresh()
    assertEquals(Stop.Blocked(GlobalReason.NoPhotoAccess), run().stop)
    phone.media = MediaAccess.Partial
    photo.picked = true
    device.refresh()
    assertDone(1, run())
    assertTrue(status().onlyPicked)
  }

  @Test
  fun `the permission goes away while it is read`() = app {
    phone.add("a.jpg")
    setUp(me)
    index()
    syncs()
    onStep = { if (it == "upload: before") phone.location = false }
    assertEquals(Stop.Blocked(GlobalReason.NeedsLocation), run().stop)
    assertNull(journal.attempts(account).single().error)
    phone.location = true
    onStep = { }
    device.refresh()
    assertDone(1, run())
  }

  @Test
  fun `a full disk stops everything before anything is sent`() = app {
    phone.add("a.jpg")
    setUp(me)
    index()
    syncs()
    run(budget = Budget(uploads = 0))
    cloud.requests.clear()
    journal.fill()
    assertEquals(Stop.Blocked(GlobalReason.DeviceFull), run().stop)
    assertEquals(GlobalReason.DeviceFull, status().reason)
    assertFalse("POST /api/assets" in cloud.requests)
    journal.unfill()
    assertDone(1, run())
  }

  @Test
  fun `a disk that is full by the time the server has it does not lose the answer`() = app {
    phone.add("a.jpg")
    setUp(me)
    index()
    syncs()
    onStep = { if (it == "upload: after") journal.fill() }
    assertEquals(Stop.Blocked(GlobalReason.DeviceFull), run().stop)
    onStep = { }
    journal.unfill()
    run()
    assertEquals(1, uploads().size)
    assertEquals(1, totals().backedUp)
  }

  // Files

  @Test
  fun `a file that was edited before it is sent goes back to the index`() = app {
    val photo = phone.add("a.jpg")
    setUp(me)
    index()
    syncs()
    phone.edit(photo, "edited")
    val result = run()
    assertEquals(0, result.uploaded)
    assertEquals(AttemptError.Changed, journal.attempts(account).single().error)
    assertEquals(emptyList<String>(), cloud.requests.filter { it == "POST /api/assets" })
    install.clock = journal.attempts(account).single().nextAt
    assertDone(1, backUp())
    assertEquals("edited", String(cloud.of(me).single().bytes))
  }

  /** The edit nobody can see before: same second, same size (spike, 7). */
  @Test
  fun `an edit within the second is noticed while it is sent, and no server gets torn bytes`() = app {
    val photo = phone.add("a.jpg", content = "before")
    setUp(me)
    index()
    syncs()
    phone.editWithinSecond(photo, "after!")
    assertEquals(0, run().uploaded)
    assertEquals(emptyList<Any>(), uploads())
    assertEquals(1, journal.attempts(account).single().changes)
    install.clock += Backoff.LONGEST
    assertDone(1, backUp())
    assertEquals("no scan can tell, so the upload did", "after!", String(cloud.of(me).single().bytes))
    assertEquals(1, totals().backedUp)
  }

  @Test
  fun `a file that keeps changing is tried less and less often, at whatever version it is`() = app {
    val photo = phone.add("a.jpg")
    setUp(me)
    var last = 0L
    repeat(6) { i ->
      index()
      syncs()
      phone.edit(photo, "version $i")
      run()
      val attempt = journal.attempts(account).single()
      assertEquals(i + 1, attempt.changes)
      assertTrue(attempt.nextAt - install.clock > last || last == Backoff.LONGEST)
      last = attempt.nextAt - install.clock
      index()
      assertEquals("another version is no reason to hurry", 0, run().uploaded)
      install.clock = attempt.nextAt
    }
    index()
    assertDone(1, run())
  }

  /** A proxy says these too, and nothing was stored: no opinion about the photo, which is tried again like a broken line. */
  @Test
  fun `a 408 or 429 is no refusal of the photo, and it goes later`() = app {
    setUp(me)
    for (code in listOf(408, 429)) {
      phone.add("$code.jpg")
      onUploads { Cloud.error(code, "not now") }
      assertEquals("$code", 0, backUp().uploaded)
      assertEquals("$code", emptyList<AttemptError>(), journal.attempts(account).mapNotNull { it.error }.filter { it != AttemptError.Failed })
      cloud.before = { null }
      journal.attempts(account).maxOfOrNull { it.nextAt }?.let { install.clock = maxOf(install.clock, it) }
      assertDone(1, backUp())
    }
  }

  @Test
  fun `a checksum mismatch of the server's is the file's change`() = app {
    phone.add("a.jpg")
    setUp(me)
    cloud.after = { request, answer -> if (request.isUpload()) Cloud.error(400, "Checksum mismatch") else answer }
    backUp()
    val attempt = journal.attempts(account).single()
    assertEquals(listOf(AttemptError.Changed, 1), listOf(attempt.error, attempt.changes))
  }

  @Test
  fun `a file deleted while it is sent stops, and is gone from the plan once the index says so`() = app {
    val photo = phone.add("a.jpg")
    setUp(me)
    index()
    syncs()
    phone.onHashed = { phone.delete(it) }
    assertEquals(0, run().uploaded)
    assertEquals(emptyList<Any>(), uploads())
    assertEquals(AttemptError.Gone, journal.attempts(account).single().error)
    scan()
    install.clock += Backoff.LONGEST
    assertDone(0, run())
    assertEquals(0, totals().total)
    assertNotNull(photo)
  }

  @Test
  fun `what the index drops while it is on its way stops at once`() = app {
    phone.add("a.jpg")
    setUp(me)
    index()
    syncs()
    val release = CountDownLatch(1)
    val arrived = CountDownLatch(1)
    onUploads {
      arrived.countDown()
      release.awaitLong()
      cut()
    }
    coroutineScope {
      val running = async { run() }
      arrived.awaits()
      phone.delete(phone.files.single())
      scan()
      assertEquals(0, running.await().uploaded)
      release.countDown()
    }
  }

  @Test
  fun `an album that is deselected lets what is on its way arrive, and nothing more`() = app {
    repeat(3) {
      phone.add("$it.jpg")
      phone.now += 1
    }
    setUp(me)
    index()
    syncs()
    onStep = { if (it == "upload: before" && names().isEmpty()) choose(CAMERA, AlbumSelection.None) }
    assertDone(1, run())
    assertEquals(listOf("2.jpg"), names())
  }

  @Test
  fun `a file that gives no bytes is given up, and does not keep the others waiting`() = app(limits = Impatient()) {
    phone.add("b.jpg")
    phone.now += 10
    phone.add("a.jpg", content = "x".repeat(100_000))
    setUp(me)
    index()
    syncs()
    val release = CountDownLatch(1)
    phone.faults["a.jpg"] = { _ ->
      object : InputStream() {
        override fun read(): Int = throw UnsupportedOperationException()
        override fun read(b: ByteArray, off: Int, len: Int): Int {
          release.awaitLong()
          return -1
        }
      }
    }
    onStep = { if (it == "upload: before") Impatient.started.incrementAndGet() }
    Impatient.started.set(0)
    val result = run()
    assertEquals("while it still gives none", 1, release.count)
    assertEquals(listOf(1, 1), listOf(result.uploaded, result.failed))
    assertEquals(listOf("b.jpg"), names())
    assertEquals(AttemptError.Unreadable, journal.attempts(account).single().error)
    release.countDown()
  }

  /** With the first file. The second gives its bytes, however long a busy machine takes to read them. */
  private class Impatient : UploadLimits(parallel = 1, check = 10, page = 25, settlesMillis = LONG) {
    override val stallMillis get() = if (started.get() <= 1) 300 else LONG

    companion object {
      val started = AtomicInteger()
    }
  }

  @Test
  fun `one that cannot be read is said to be so and is not in the way`() = app {
    phone.add("bad.jpg")
    phone.add("good.jpg")
    setUp(me)
    index()
    syncs()
    phone.faults["bad.jpg"] = Phone.broken
    assertDone(1, run().copy(failed = 0))
    assertEquals(AttemptError.Unreadable, journal.attempts(account).single().error)
    phone.faults.clear()
    install.clock += Backoff.LONGEST
    assertDone(1, run())
  }

  /** The server refuses them ("File is empty"), and five refusals one after the other read as a server in trouble. Hashed by [App.hash], as an earlier build did. */
  @Test
  fun `empty photos are set aside as unreadable and do not end the run as server trouble`() = app {
    val good = (1..10).map { "good$it.jpg" }
    val empty = (1..8).map { "empty$it.jpg" }
    good.forEach { phone.add(it) }
    phone.now += 10
    empty.forEach { phone.add(it, content = "") }
    setUp(me)
    val result = backUp()
    assertEquals(listOf(Stop.Done, 10, 8), listOf(result.stop, result.uploaded, result.failed))
    assertEquals(good.toSet(), names().toSet())
    assertEquals("nothing empty was sent", emptyList<Any>(), cloud.events.filterIsInstance<Cloud.Event.Rejected>())
    assertEquals(null, status().reason)
    assertEquals(empty.toSet(), lists().getValue(BackupGroup.Failed).toSet())
    assertTrue(all(BackupGroup.Failed).all { it.reason == PhotoReason.Unreadable })
    assertEquals("not before its time", 0, run().failed)
    // One of them has bytes now.
    install.clock += Backoff.LONGEST
    phone.edit(phone.files.single { it.name == "empty3.jpg" }, "bytes at last")
    assertDone(1, backUp())
    assertEquals("bytes at last", String(cloud.of(me).single { it.name == "empty3.jpg" }.bytes))
    assertEquals(7, lists().getValue(BackupGroup.Failed).size)
  }

  /** The app's own hasher at work, as in an app that is opened. */
  @Test
  fun `an empty photo the app has not hashed yet is not sent, and is once it has bytes`() = app {
    repeat(8) { phone.add("empty$it.jpg", content = "") }
    phone.add("good.jpg")
    setUp(me)
    device.start()
    device.refresh()
    until("the good one is hashed and the empty ones were tried") {
      device.hashing.first().counts.let { it.hashed == 1 && it.failed == mapOf(HashFailure.Unreadable to 8) }
    }
    syncs()
    assertDone(1, run())
    assertEquals(null, status().reason)
    assertEquals("until the hasher gives them up as unreadable", List(8) { PhotoReason.Hashing }, all(BackupGroup.Waiting).map { it.reason })
    phone.edit(phone.files.single { it.name == "empty3.jpg" }, "bytes at last")
    device.refresh()
    until("it is hashed") { device.hashing.first().counts.hashed == 2 }
    assertDone(1, run())
    assertEquals(setOf("good.jpg", "empty3.jpg"), names().toSet())
    assertEquals("nothing empty was sent", emptyList<Any>(), cloud.events.filterIsInstance<Cloud.Event.Rejected>())
  }

  @Test
  fun `an empty photo that was asked for says that it cannot be read`() = app {
    phone.add("empty.jpg", "Pictures/Private/", content = "")
    signIn(me)
    scan()
    engine.request(listOf(key(phone.files.single())))
    run()
    assertEquals(AttemptError.Unreadable, journal.manual(account).single().error)
    assertEquals(emptyList<Any>(), cloud.events.filterIsInstance<Cloud.Event.Rejected>())
  }

  /** The media store answers with an error now and then (a card taken out, its process restarting): that file waits, the run goes on. */
  @Test
  fun `a media store that fails while one file is looked at again fails that file only`() = app {
    phone.add("a.jpg")
    phone.add("b.jpg")
    setUp(me)
    index()
    syncs()
    var armed = false
    onStep = { if (it == "check: after") armed = true }
    phone.onRead = {
      if (armed) {
        armed = false
        throw MediaReadException("the media store went away")
      }
    }
    val result = run()
    assertEquals(listOf(Stop.Done, 1, 1), listOf(result.stop, result.uploaded, result.failed))
    assertEquals(AttemptError.Unreadable, journal.attempts(account).single().error)
  }

  /** The same for a file the user asked for that has no checksum yet. */
  @Test
  fun `a media store that fails while a requested file is hashed fails that request only`() = app {
    phone.add("a.jpg", "Pictures/Private/")
    signIn(me)
    scan()
    engine.request(listOf(key(phone.files.single())))
    phone.onRead = { throw MediaReadException("the media store went away") }
    run()
    assertEquals(AttemptError.Unreadable, journal.manual(account).single().error)
  }

  @Test
  fun `two files with the same bytes are one upload`() = app(parallel = 3) {
    phone.add("a.jpg", content = "same")
    phone.add("copy.jpg", content = "same")
    phone.add("other.jpg")
    setUp(me)
    assertDone(2, backUp())
    assertEquals(2, uploads().size)
    assertEquals(3, totals().backedUp)
  }

  /**
   * Found by FaultTest under load (seed 1451): a send that a death cut short left its try behind, and the server answered for its
   * bytes through another file by keeping another photo instead. The plan passed over the file from then on, as it does over all
   * whose bytes are answered for, and its try stayed for good.
   */
  @Test
  fun `a send that a death cut short is over once another file with its bytes is answered for by a photo the server keeps instead`() {
    app {
      phone.add("first.jpg", content = "same")
      setUp(me)
      index()
      syncs()
      install.crash()
    }
    runBlocking {
      App(install, cloud.address, killAt = { it == "upload: before" }).use { assertTrue(runCatching { it.run() }.exceptionOrNull() is Killed) }
    }
    // Another app sent the same bytes meanwhile, and the server keeps another photo in their place.
    cloud.resolve(cloud.store(me, "kept".toByteArray()), cloud.store(me, "same".toByteArray()))
    app {
      phone.now += 10
      phone.add("newer.jpg", content = "same")
      index()
      syncs()
      assertDone(0, run())
      assertEquals(emptyList<Attempt>(), journal.attempts(account))
      assertEquals(listOf(Relation.Other), journal.accepted(account).map { it.relation })
    }
  }

  @Test
  fun `a file that was renamed after it was asked for uploads once, and its bytes decide`() = app {
    val photo = phone.add("a.jpg")
    setUp(me)
    index()
    syncs()
    phone.favorite(photo)
    assertDone(1, run())
  }

  @Test
  fun `a store that was rebuilt since it was indexed is looked at again, and not file by file`() = app {
    repeat(40) { phone.add("$it.jpg") }
    setUp(me)
    index()
    syncs()
    phone.reset()
    val result = run()
    assertTrue("$result", result.failed < 12)
    // Under their new ids they are what they were.
    index()
    run()
    assertEquals(40, names().size)
  }

  @Test
  fun `a motion photo is one file`() = app {
    phone.add("motion.jpg", content = "photo and video")
    phone.row = { defaultRow(it).copy(style = de.opennoodle.gallery.core.api.PlaybackStyle.LivePhoto) }
    setUp(me)
    assertDone(1, backUp())
    val asset = cloud.of(me).single()
    assertEquals("photo and video", String(asset.bytes))
    assertEquals(setOf("deviceAssetId", "deviceId", "fileCreatedAt", "fileModifiedAt", "isFavorite", "duration"), asset.fields.keys)
  }

  @Test
  fun `each photo that waits says why`() = app {
    for (name in listOf("backed up", "changing", "large", "rejected", "failing", "next", "duplicate")) phone.add("$name.jpg")
    phone.add("scan.tif")
    cloud.store(me, "bytes of backed up.jpg".toByteArray())
    cloud.resolve(cloud.store(me, "kept".toByteArray()), cloud.store(me, "bytes of duplicate.jpg".toByteArray()))
    setUp(me)
    index()
    syncs()
    phone.edit(phone.files.single { it.name == "changing.jpg" }, "x")
    onUploads { request ->
      val body = request.body!!.utf8()
      when {
        "large" in body -> MockResponse.Builder().code(413).build()
        "rejected" in body -> Cloud.error(400, "no")
        "failing" in body -> Cloud.error(500, "no")
        "next" in body -> Cloud.error(401, "Invalid user token")
        else -> null
      }
    }
    repeat(3) { run() }
    phone.add("unhashed.jpg")
    phone.add("unreadable.jpg")
    scan()
    db.write { execute("UPDATE device_asset SET state = 'unreadable' WHERE name = 'unreadable.jpg'") }
    val reasons = HashMap<String, PhotoReason>()
    for (group in listOf(BackupGroup.Waiting, BackupGroup.Failed)) for (photo in all(group)) {
      assertEquals(null, reasons.put(photo.item.name.substringBefore('.'), photo.reason!!))
    }
    assertEquals(setOf("changing", "large", "rejected", "failing", "next", "unhashed", "unreadable"), reasons.keys)
    assertEquals(
      listOf("Hashing", "Unreadable", "TooLarge", "Rejected", "Failed", "Next"),
      listOf("unhashed", "unreadable", "large", "rejected", "failing", "next").map { reasons.getValue(it)::class.simpleName },
    )
    assertEquals(totals().waiting + totals().unreadable, reasons.size)
  }

  // Types

  @Test
  fun `types the server does not take are outside the totals until its list changes`() = app {
    phone.add("a.jpg")
    phone.add("scan.tif")
    setUp(me)
    assertDone(1, backUp())
    assertEquals(listOf(1, 1), listOf(totals().total, totals().notSupported))
    cloud.types = listOf(".jpg", ".TIF", ".mp4")
    assertDone(0, run())
    app2 { assertDone(1, run()) }
  }

  @Test
  fun `a server that has no list takes everything`() = app {
    cloud.types = null
    phone.add("strange.xyz")
    setUp(me)
    assertDone(1, backUp())
  }

  @Test
  fun `a list that cannot be read keeps the one that is known`() = app {
    phone.add("a.jpg")
    phone.add("scan.tif")
    setUp(me)
    backUp()
    cloud.before = { if (it.url.encodedPath.endsWith("media-types")) Cloud.error(500, "x") else null }
    app2 {
      phone.add("b.jpg")
      assertEquals(1, backUp().uploaded)
      assertEquals(1, totals().notSupported)
    }
  }

  private suspend fun app2(block: suspend App.() -> Unit) {
    install.crash()
    App(install, cloud.address).use { it.block() }
  }

  // Sessions

  @Test
  fun `after another user signs in nothing of the first one's queue is sent`() = app {
    val you = cloud.user("you")
    repeat(3) { phone.add("$it.jpg") }
    phone.add("holiday.jpg", "DCIM/Holiday/")
    setUp(me)
    onUploads { cut() }
    backUp()
    assertTrue(journal.attempts(account).isNotEmpty())
    cloud.before = { null }
    setUp(you, "DCIM/Holiday/")
    // A camera folder nobody chose for is backed up: this one is turned off.
    choose(Phone.CAMERA, AlbumSelection.None)
    assertDone(1, backUp())
    assertEquals(emptyList<String>(), names(me))
    assertEquals(listOf("holiday.jpg"), names(you))
    signIn(me)
    assertEquals("the switch of one that was replaced is off", Stop.Blocked(GlobalReason.Off), run().stop)
    turn(true)
    install.clock += Backoff.LONGEST
    run()
    assertEquals(listOf("0.jpg", "1.jpg", "2.jpg"), names(me).sorted())
    assertEquals(listOf("holiday.jpg"), names(you))
  }

  @Test
  fun `a session that ends while a photo is on its way commits nothing, and the next one asks`() = app {
    phone.add("a.jpg")
    setUp(me)
    index()
    syncs()
    val old = account
    onStep = { if (it == "upload: after") sessions.onUnauthorized(session, fromVerifiedServer = true) }
    assertEquals(Stop.SessionOver, run().stop)
    assertEquals(1, uploads().size)
    assertEquals(emptyList<Accepted>(), journal.accepted(old))
    assertEquals(SessionState.Expired(old), sessions.state.value)
    assertEquals(GlobalReason.SignedOutByServer, status().reason)
    assertTrue("it waits for its user", status().enabled)
    onStep = { }
    signIn(me)
    assertTrue("backup is still on for the same user", journal.settingsNow(account).enabled)
    run()
    assertEquals(1, uploads().size)
    assertEquals(1, totals().backedUp)
  }

  @Test
  fun `signing out turns backup off, and nobody signed in runs nothing`() = app {
    setUp(me)
    val account = account
    sessions.signOut()
    assertFalse(journal.settingsNow(account).enabled)
    assertEquals(Stop.SessionOver, run().stop)
    assertEquals(GlobalReason.SignedOut, status().reason)
  }

  // Running

  @Test
  fun `whoever runs it runs the same uploader`() = app(parallel = 3) {
    repeat(12) { phone.add("$it.jpg") }
    setUp(me)
    index()
    val all = CompletableDeferred<Unit>()
    onStep = { if (it == "upload: before") all.await() }
    val results = coroutineScope {
      val running = List(3) { async(start = CoroutineStart.UNDISPATCHED) { run() } }
      all.complete(Unit)
      running.map { it.await() }
    }
    assertEquals(setOf(12), results.map { it.uploaded }.toSet())
    assertEquals(12, uploads().size)
  }

  @Test
  fun `a budget ends with a promise to go on, and what is on its way arrives`() = app {
    repeat(5) { phone.add("$it.jpg") }
    setUp(me)
    index()
    val first = run(budget = Budget(uploads = 2))
    assertEquals(listOf(Stop.Budget, 2, true), listOf(first.stop, first.uploaded, first.continues))
    assertEquals(Stop.Budget, run(budget = Budget(millis = 0)).stop)
    assertDone(3, run())
  }

  @Test
  fun `one that has had enough leaves the others to it`() = app {
    repeat(6) {
      phone.add("$it.jpg")
      phone.now += 1
    }
    setUp(me)
    index()
    val both = CompletableDeferred<Unit>()
    onStep = { if (it == "upload: before") both.await() }
    coroutineScope {
      val short = async(start = CoroutineStart.UNDISPATCHED) { run(RunReason.Job, Budget(uploads = 2)) }
      val long = async(start = CoroutineStart.UNDISPATCHED) { run(RunReason.App) }
      both.complete(Unit)
      assertEquals(Stop.Budget, short.await().stop)
      assertDone(6, long.await())
    }
  }

  @Test
  fun `cancelling the last one stops what is on its way, and the next run asks first`() = app {
    phone.add("a.jpg")
    setUp(me)
    index()
    syncs()
    val release = CountDownLatch(1)
    val arrived = CountDownLatch(1)
    onUploads {
      arrived.countDown()
      release.awaitLong()
      cut()
    }
    coroutineScope {
      val running = launch { run() }
      arrived.awaits()
      running.cancelAndJoin()
    }
    release.countDown()
    assertEquals(AttemptPhase.Checking, journal.attempts(account).single().phase)
    cloud.before = { null }
    cloud.events.clear()
    assertDone(1, run())
    assertTrue(cloud.events.first() is Cloud.Event.Checked)
  }

  @Test
  fun `what jobs were stopped in twice, long into it, is left to a run that may take long`() = app {
    // Found in review: a large video went from the first byte again in every job and was never done, nor ever failed.
    phone.add("big.mp4")
    setUp(me)
    index()
    syncs()
    cutInAJob(after = 6 * 60_000L)
    cutInAJob(after = 6 * 60_000L)
    cloud.events.clear()
    assertEquals("a job leaves it", 0 to 0, run(RunReason.Job).let { it.uploaded to uploads().size })
    assertEquals(AttemptPhase.Checking, journal.attempts(account).single().phase)
    assertEquals("still left to a long run", 1, journal.tooLargeForJobs(account))
    assertDone(1, run(RunReason.Transfer))
    assertEquals(listOf("big.mp4"), names())
  }

  @Test
  fun `a job stopped early in an upload is no reason to leave it to a long run`() = app {
    // A network that comes and goes stops jobs too: what they send is not too large for them.
    phone.add("a.jpg")
    setUp(me)
    index()
    syncs()
    repeat(3) { cutInAJob(after = 1_000L) }
    assertDone(1, run(RunReason.Job))
  }

  @Test
  fun `a photo taken while it runs goes before the rest`() = app {
    repeat(30) {
      phone.add("old $it.jpg")
      phone.now += 1
    }
    setUp(me)
    index()
    syncs()
    onStep = {
      if (it == "upload: before" && names().size == 2 && phone.files.none { file -> file.name == "new.jpg" }) {
        phone.now += 1_000
        phone.add("new.jpg")
        index()
      }
    }
    assertDone(31, run())
    // Those the server was asked about before are first.
    assertTrue("${names().indexOf("new.jpg")}", names().indexOf("new.jpg") <= 11)
  }

  @Test
  fun `what shows of it`() = app {
    phone.add("a.jpg", content = "x".repeat(2_000_000))
    setUp(me)
    index()
    syncs()
    val row = facts.find(key(phone.files.single()))!!.row
    val seen = ArrayList<TileUpload?>()
    coroutineScope {
      val watching = launch { engine.tiles.collect { seen += it[row] } }
      delay(50)
      var sizes: UploadingFile? = null
      onStep = { if (it == "upload: after") sizes = engine.uploading.value.values.single() }
      run()
      engine.tiles.first { it.isEmpty() }
      until("seen") { seen.isNotEmpty() && seen.last() == null }
      watching.cancelAndJoin()
      assertEquals(listOf("a.jpg", 2_000_000L, 2_000_000L), sizes.let { listOf(it!!.name, it.sent, it.size) })
    }
    val fractions = seen.filterIsInstance<TileUpload.Sending>().map { it.fraction }
    assertEquals(fractions.sorted(), fractions)
    assertNull("sync says it now", seen.last())
    assertEquals(emptyMap<Source, UploadingFile>(), engine.uploading.value)
  }

  private fun defaultRow(file: Phone.File) = Phone().row(file)
}
