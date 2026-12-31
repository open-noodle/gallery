package de.opennoodle.gallery.core.backup

import de.opennoodle.gallery.core.api.Backoff
import de.opennoodle.gallery.core.api.DeviceFileType
import de.opennoodle.gallery.core.api.TaskId
import de.opennoodle.gallery.core.api.TaskState
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.testing.conformance.SyncServerModel
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import mockwebserver3.MockResponse
import mockwebserver3.SocketEffect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.CountDownLatch

/** What the user asks to upload, and files from other apps (the selection bar and other apps' shares call this). */
class ManualTest : BackupTest() {
  private fun App.keyOf(name: String) = key(phone.files.single { it.name == name })

  private fun App.state(id: de.opennoodle.gallery.core.api.TaskId) = engine.tasks.tasks.value.getValue(id).state

  private fun remote(name: String) = RemoteId.parse(SyncServerModel.id(name))!!

  private fun shared(name: String, content: String, type: DeviceFileType = DeviceFileType.Image): SharedFile {
    val file = folder.newFile().apply { writeText(content) }
    return SharedFile(file.path, name, type, 1_600_000_000_000)
  }

  @Test
  fun `it goes whatever album it is in, with backup off and on mobile data`() = app {
    phone.add("a.jpg", "Pictures/Private/")
    phone.add("b.jpg", "Pictures/Private/")
    signIn(me)
    index()
    conditions.network.value = NetworkKind.Metered
    conditions.batteryLow.value = true
    conditions.foreground.value = false
    val id = engine.request(listOf(keyOf("a.jpg"))).single()
    assertEquals(TaskState.Waiting, state(id))
    val result = run(RunReason.Job)
    assertEquals(Stop.Blocked(GlobalReason.Off) to 1, result.stop to result.uploaded)
    assertEquals(listOf("a.jpg"), names())
    assertEquals(TaskState.Done(RemoteId.parse(cloud.of(me).single().id)), state(id))
    assertEquals(emptyList<ManualRequest>(), journal.manual(account))
  }

  @Test
  fun `one that was never hashed is, and its row has the checksum before the server can answer with it`() = app {
    phone.add("a.jpg", "Pictures/Private/")
    signIn(me)
    scan()
    engine.request(listOf(keyOf("a.jpg")))
    var known = ""
    onStep = { if (it == "upload: before") known = facts.find(keyOf("a.jpg"))!!.sha1!!.let { sha1 -> Sha1(sha1).hex } }
    assertEquals(1, run().uploaded)
    assertEquals(cloud.of(me).single().sha1, known)
  }

  @Test
  fun `it jumps the queue`() = app {
    repeat(15) {
      phone.add("$it.jpg")
      phone.now += 1
    }
    phone.add("asked.jpg", "Pictures/Private/")
    setUp(me)
    index()
    syncs()
    onStep = { if (it == "upload: before" && names().size == 2) engine.request(listOf(keyOf("asked.jpg"), keyOf("0.jpg"))) }
    assertDone(16, run())
    assertEquals(setOf("asked.jpg", "0.jpg"), names().subList(3, 5).toSet())
  }

  @Test
  fun `asked for while it is on its way it is the same upload`() = app {
    phone.add("a.jpg")
    setUp(me)
    index()
    syncs()
    cloud.albums[SyncServerModel.id("album")] = mutableListOf()
    var id: de.opennoodle.gallery.core.api.TaskId? = null
    onStep = {
      if (it == "upload: before" && id == null) id = engine.request(listOf(keyOf("a.jpg")), listOf(Destination.Album(remote("album")))).single()
    }
    assertDone(1, run())
    assertEquals(1, uploads().size)
    assertEquals(TaskState.Done(RemoteId.parse(cloud.of(me).single().id)), state(id!!))
    assertEquals(listOf(cloud.of(me).single().id), cloud.albums.getValue(SyncServerModel.id("album")))
  }

  @Test
  fun `asked for while it waits in the queue it is sent once`() = app {
    phone.add("a.jpg")
    phone.now += 1
    phone.add("b.jpg")
    setUp(me)
    index()
    syncs()
    // Both were asked about on the server, and the newer one is on its way.
    var asked = false
    onStep = {
      if (it == "upload: before" && !asked) {
        asked = true
        engine.request(listOf(keyOf("a.jpg")))
      }
    }
    assertDone(2, run())
    assertEquals(listOf("b.jpg", "a.jpg"), uploads().map { it.name })
  }

  @Test
  fun `asked for while another with its bytes waits in the queue they are sent once`() = app {
    phone.add("a.jpg", content = "same")
    phone.now += 1
    phone.add("b.jpg")
    phone.add("copy.jpg", "Pictures/Private/", content = "same")
    setUp(me)
    index()
    syncs()
    var asked = false
    onStep = {
      if (it == "upload: before" && !asked) {
        asked = true
        engine.request(listOf(keyOf("copy.jpg")))
      }
    }
    assertDone(2, run())
    assertEquals(listOf("b.jpg", "copy.jpg"), uploads().map { it.name })
    assertEquals(emptyList<ManualRequest>(), journal.manual(account))
  }

  @Test
  fun `asked for while it is on its way over a network that now costs, it goes on`() = app {
    phone.add("a.jpg")
    setUp(me)
    index()
    syncs()
    val release = CountDownLatch(1)
    val arrived = CountDownLatch(1)
    cloud.before = { request ->
      if (request.isUpload()) {
        arrived.countDown()
        release.awaitLong()
      }
      null
    }
    coroutineScope {
      val running = async { run() }
      while (arrived.count > 0) delay(5)
      engine.request(listOf(keyOf("a.jpg")))
      conditions.network.value = NetworkKind.Metered
      delay(200)
      release.countDown()
      assertEquals(1, running.await().uploaded)
    }
    assertEquals(1, uploads().size)
  }

  @Test
  fun `what the server has is not sent, and is put where it was to go`() = app {
    phone.add("a.jpg", content = "a")
    phone.add("b.jpg", content = "b")
    phone.add("c.jpg", content = "c")
    cloud.store(me, "a".toByteArray())
    signIn(me)
    index()
    syncs()
    cloud.store(me, "b".toByteArray())
    cloud.change(cloud.store(me, "c".toByteArray())) { trashed = true }
    cloud.spaces[SyncServerModel.id("space")] = mutableListOf()
    val ids = engine.request(phone.files.map { key(it) }, listOf(Destination.Space(remote("space"))))
    run()
    assertEquals(emptyList<Any>(), uploads())
    val assets = cloud.of(me).associateBy { String(it.bytes) }
    assertEquals(listOf("a", "b", "c").map { TaskState.Done(RemoteId.parse(assets.getValue(it).id)) }, ids.map { state(it) })
    assertEquals("not what is in the trash", listOf("a", "b").map { assets.getValue(it).id }.toSet(), cloud.spaces.getValue(SyncServerModel.id("space")).toSet())
  }

  @Test
  fun `adding to an album that is gone does not fail the upload, and one that is busy is tried again`() = app {
    phone.add("a.jpg")
    phone.add("b.jpg")
    signIn(me)
    index()
    syncs()
    val album = SyncServerModel.id("album")
    cloud.albums[album] = mutableListOf()
    engine.request(listOf(keyOf("a.jpg")), listOf(Destination.Album(remote("gone"))))
    engine.request(listOf(keyOf("b.jpg")), listOf(Destination.Album(remote("album"))))
    cloud.before = { if (album in it.url.encodedPath) Cloud.error(503, "x") else null }
    assertEquals(2, run().uploaded)
    val left = journal.followups(account).single { it.what is Followup.Add }
    cloud.before = { null }
    install.clock = left.nextAt
    run()
    assertEquals(1, cloud.albums.getValue(album).size)
  }

  @Test
  fun `one that is gone, unreadable, too large or rejected says so and is not tried again by itself`() = app {
    for (name in listOf("gone.jpg", "bad.jpg", "large.jpg", "rejected.jpg")) phone.add(name)
    signIn(me)
    index()
    syncs()
    phone.faults["bad.jpg"] = de.opennoodle.gallery.core.device.Phone.broken
    val ids = engine.request(phone.files.map { key(it) })
    phone.delete(phone.files.first())
    scan()
    onUploads {
      val body = it.body!!.utf8()
      if ("large" in body) MockResponse.Builder().code(413).build() else if ("rejected" in body) Cloud.error(400, "no") else null
    }
    run()
    assertEquals(
      listOf(AppError.Gone, AppError.Unreachable, AppError.Validation(null), AppError.Validation("no")),
      ids.map { (state(it) as TaskState.Failed).error },
    )
    cloud.before = { null }
    phone.faults.clear()
    cloud.requests.clear()
    run()
    assertEquals(emptyList<String>(), cloud.requests.filter { it == "POST /api/assets" })
    engine.request(listOf(keyOf("rejected.jpg")))
    assertEquals("until it is asked for again, then at once", 1, run().uploaded)
  }

  @Test
  fun `a connection that fails does not end the request, nor does the end of the process`() {
    app {
      phone.add("a.jpg", "Pictures/Private/")
      signIn(me)
      index()
      syncs()
      engine.request(listOf(keyOf("a.jpg")))
      onUploads { MockResponse.Builder().onResponseStart(SocketEffect.CloseSocket()).build() }
      run()
      install.crash()
    }
    cloud.before = { null }
    install.clock += Backoff.LONGEST
    app {
      run()
      assertEquals(listOf("a.jpg"), names())
      assertEquals(listOf("Done"), engine.tasks.tasks.value.values.map { it.state::class.simpleName })
    }
  }

  @Test
  fun `cancelled it stops, unless backup wants it too`() = app {
    phone.add("private.jpg", "Pictures/Private/")
    phone.add("camera.jpg")
    signIn(me)
    index()
    syncs()
    val ids = engine.request(phone.files.map { key(it) })
    onStep = { if (it == "upload: before") engine.cancel(ids) }
    run()
    assertEquals(emptyList<String>(), names())
    assertEquals(listOf(TaskState.Cancelled, TaskState.Cancelled), ids.map { state(it) })
    onStep = { }
    setUp(me)
    syncs()
    run()
    assertEquals(listOf("camera.jpg"), names())
  }

  @Test
  fun `a shared file uploads as itself and is never taken for a photo of the phone`() = app {
    phone.add("same.jpg", content = "same bytes")
    phone.media = de.opennoodle.gallery.core.api.MediaAccess.None
    signIn(me)
    device.refresh()
    cloud.albums[SyncServerModel.id("album")] = mutableListOf()
    val file = shared("from chat.jpg", "same bytes")
    val id = engine.requestShared(listOf(file), listOf(Destination.Album(remote("album")))).single()
    assertEquals("without any permission", 1, run().uploaded)
    val asset = cloud.of(me).single()
    assertEquals(listOf("from chat.jpg", "same bytes"), listOf(asset.name, String(asset.bytes)))
    assertEquals("2020-09-13T12:26:40.000Z", asset.fields["fileCreatedAt"])
    assertEquals(listOf("false", "0"), listOf(asset.fields["isFavorite"], asset.fields["duration"]))
    assertTrue(asset.fields.getValue("deviceAssetId").startsWith("shared-"))
    assertEquals(TaskState.Done(RemoteId.parse(asset.id)), state(id))
    assertEquals(listOf(asset.id), cloud.albums.getValue(SyncServerModel.id("album")))
    assertEquals("no row of the phone was touched", emptyList<PendingFollowup>(), journal.followups(account))
    assertTrue("the caller deletes it", File(file.path).exists())
    phone.media = de.opennoodle.gallery.core.api.MediaAccess.Full
    index()
    assertNull(facts.find(key(phone.files.single()))!!.previousSha1)
  }

  @Test
  fun `what was asked for and is not over is told after a restart, with what failed, and nothing of another account`() = app {
    signIn(me)
    val waiting = engine.requestShared(listOf(shared("a.jpg", "a"))).single()
    val gone = engine.requestShared(listOf(shared("b.jpg", "b").also { File(it.path).delete() })).single()
    val done = engine.requestShared(listOf(shared("c.jpg", "c"))).single()
    assertEquals(mapOf(waiting to TaskState.Waiting, gone to TaskState.Waiting, done to TaskState.Waiting), engine.requested())
    run()
    assertEquals("only the failed one is left", mapOf(gone to TaskState.Failed(AppError.Gone)), engine.requested())
    signIn(cloud.user("you"))
    assertEquals(emptyMap<TaskId, TaskState>(), engine.requested())
    sessions.signOut()
    assertEquals(emptyMap<TaskId, TaskState>(), engine.requested())
  }

  @Test
  fun `shared files whose copy is gone say so`() = app {
    signIn(me)
    val file = shared("a.jpg", "a").also { File(it.path).delete() }
    val id = engine.requestShared(listOf(file)).single()
    run()
    assertEquals(TaskState.Failed(AppError.Gone), state(id))
  }

  @Test
  fun `a shared file that is empty cannot be read and is not sent`() = app {
    signIn(me)
    engine.requestShared(listOf(shared("empty.jpg", "")))
    run()
    assertEquals(AttemptError.Unreadable, journal.manual(account).single().error)
    assertEquals(emptyList<Any>(), cloud.events.filterIsInstance<Cloud.Event.Rejected>())
  }

  @Test
  fun `the requests of one account are not another's`() = app {
    phone.add("a.jpg")
    signIn(me)
    index()
    syncs()
    engine.request(listOf(keyOf("a.jpg")))
    signIn(cloud.user("you"))
    run()
    assertEquals(0, cloud.assets.size)
    signIn(me)
    run()
    assertEquals(listOf("a.jpg"), names(me))
    assertFalse(journal.manual(account).any())
  }
}
