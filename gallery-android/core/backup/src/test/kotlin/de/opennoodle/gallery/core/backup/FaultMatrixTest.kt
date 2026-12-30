package de.opennoodle.gallery.core.backup

import de.opennoodle.gallery.core.api.AlbumSelection
import de.opennoodle.gallery.core.api.Backoff
import de.opennoodle.gallery.core.api.DeviceAlbumId
import de.opennoodle.gallery.core.api.MediaAccess
import de.opennoodle.gallery.core.device.Phone
import de.opennoodle.gallery.core.model.SessionState
import de.opennoodle.gallery.testing.conformance.LONG
import de.opennoodle.gallery.testing.conformance.SyncServerModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import mockwebserver3.MockResponse
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Every fault there is a name for, at every moment of a backup: three uploads at once, a card, a video, an edit in the making. When it
 * is over, every photo is on the server once, whole, and for whom it was meant; nothing on the phone or the server was deleted.
 */
class FaultMatrixTest {
  @get:Rule val folder = TemporaryFolder()

  private enum class Moment(val matches: (RecordedRequest) -> Boolean, val afterwards: Boolean = false) {
    Sync({ it.url.encodedPath.endsWith("/sync/stream") }),
    Check({ it.url.encodedPath.endsWith("/bulk-upload-check") }),
    Checked({ it.url.encodedPath.endsWith("/bulk-upload-check") }, afterwards = true),
    Upload({ it.method == "POST" && it.url.encodedPath == "/api/assets" }),
    Uploaded({ it.method == "POST" && it.url.encodedPath == "/api/assets" }, afterwards = true),
    Stack({ it.method == "POST" && it.url.encodedPath == "/api/stacks" }),
  }

  private class World(val cloud: Cloud, val install: Install, val me: Cloud.User, val you: Cloud.User) {
    lateinit var app: App
    val phone get() = install.phone
    val card get() = phone.files.single { it.volume == Phone.CARD }
    val photo get() = phone.files.first { it.name == "0.jpg" }
    var deletedHere = 0
    val everything = HashSet<String>()

    /** What others took away from the server. */
    val takenAway = HashSet<String>()
  }

  /** [answer]: instead of the answer of the request it happens at. [does]: whatever else. [ends]: how it is over. */
  private class Fault(
    val name: String,
    val answer: ((RecordedRequest) -> MockResponse?)? = null,
    val times: Int = 1,
    val ends: suspend World.() -> Unit = {},
    val does: (World.() -> Unit)? = null,
  )

  private val cut = { _: RecordedRequest -> MockResponse.Builder().onResponseStart(SocketEffect.CloseSocket()).build() }

  private val faults = listOf(
    Fault("cut", cut), Fault("cut again and again", cut, times = 12),
    Fault("cut while the body goes out", { MockResponse.Builder().onRequestBody(SocketEffect.CloseSocket()).build() }),
    Fault("an answer that is cut off", { MockResponse.Builder().body("{\"id\":\"").addHeader("Content-Type", "application/json").build() }),
    Fault("a trickle", { MockResponse.Builder().addHeader("Content-Type", "application/json").body("{\"message\":\"slow\"}").throttleBody(4, 20, TimeUnit.MILLISECONDS).code(500).build() }),
    Fault("late", { MockResponse.Builder().code(503).headersDelay(1_700, TimeUnit.MILLISECONDS).build() }),
    Fault("a portal", { MockResponse.Builder().addHeader("Content-Type", "text/html").body("<html>pay here").build() }, times = 3),
    Fault("a portal's redirect", { MockResponse.Builder().code(302).addHeader("Location", "http://portal.invalid/").build() }),
    Fault("quota", { Cloud.error(400, "Quota has been exceeded!") }),
    Fault("mismatch", { Cloud.error(400, "Checksum mismatch") }),
    Fault("a 401 nobody meant", { Cloud.error(401, "Invalid user token") }),
    Fault("nonsense", { MockResponse.Builder().addHeader("Content-Type", "application/json").body("[[[").build() }),
  ) + listOf(400, 403, 404, 409, 413, 429, 500, 502, 503, 504).map { code -> Fault("$code", { Cloud.error(code, "no") }, times = 2) } + listOf(
    Fault("edited") { synchronized(phone) { phone.edit(photo, "edited once more") } },
    Fault("edited within the second") { phone.editWithinSecond(photo, photo.content.reversed()) },
    Fault("deleted by the user") {
      phone.delete(photo)
      deletedHere++
    },
    Fault("unreadable", ends = { phone.faults.clear() }) { for (file in phone.files) phone.faults[file.name] = Phone.broken },
    Fault("not on the disk", ends = { phone.files.forEach { phone.offload(it, false) } }) { phone.files.forEach { phone.offload(it) } },
    Fault("the card is taken out", ends = { phone.mount(Phone.CARD) }) { phone.unmount(Phone.CARD) },
    Fault("the store is rebuilt") { phone.reset() },
    Fault("permission taken away", ends = { phone.media = MediaAccess.Full }) { phone.media = MediaAccess.None },
    Fault("only picked photos", ends = { phone.media = MediaAccess.Full }) {
      photo.picked = true
      phone.media = MediaAccess.Partial
    },
    Fault("location taken away", ends = { phone.location = true }) { phone.location = false },
    Fault("the disk is full") { runBlocking { app.journal.fill() } },
    Fault("the network goes") { app.network(NetworkKind.None) },
    Fault("the network costs") { app.network(NetworkKind.Metered) },
    Fault("sleep: the network is there and not for us, and the job is stopped") {
      app.network(NetworkKind.None)
      app.install.system.stop(RunKind.Upload, 4)
    },
    Fault("the clock a year on") { install.clock += 365L * 86_400_000 },
    Fault("the clock a year back") { install.clock -= 365L * 86_400_000 },
    Fault("signed out") { runBlocking { app.sessions.signOut() } },
    Fault("another user signs in") {
      runBlocking {
        // A camera folder nobody chose for is backed up: the other one turns them off. Before the sign-in, so that no run falls
        // between the two.
        app.choose(Phone.CAMERA, AlbumSelection.None, you.key)
        app.device.choose(you.key, mapOf(DeviceAlbumId(Phone.CARD, Phone.bucket(Phone.CAMERA)) to AlbumSelection.None))
        app.signIn(you)
        app.turn(true)
      }
    },
    Fault("the server ends the session") { cloud.ended += app.token },
    Fault("turned off") { runBlocking { app.turn(false) } },
    Fault("paused") { runBlocking { app.engine.pause(install.clock + 3_600_000) } },
    Fault("a sync from the start", ends = { app.sync.resync() }) { runBlocking { app.scope.async { app.sync.resync() } } },
    Fault("restored from a backup") {
      // At once, as for the server: an upload of the other two at work in between was otherwise taken away without being counted.
      synchronized(cloud) {
        takenAway += cloud.assets.values.map { it.sha1 }
        cloud.restore { false }
        me.sync.remove("X", SyncServerModel.data()) { _, _ -> true }
        me.sync.forgetDeletions()
      }
    },
    Fault("another app uploads the same") {
      // Looked for and stored at once: an upload of the app in between otherwise left two of it.
      for (file in phone.files) synchronized(cloud) {
        if (cloud.of(me).none { it.sha1 == Cloud.hex(file.data) }) cloud.store(me, file.data, file.name)
      }
    },
    Fault("the quota is used up", ends = { me.quota = null }) { me.quota = cloud.used(me) },
    Fault("the process ends") { app.die("the matrix") },
    Fault("the job is stopped") { app.install.system.stop(RunKind.Upload, Android.QUOTA) },
    Fault("stop in the Task Manager") {
      app.die("the task manager")
      install.system.taskManager()
    },
    Fault("force stop") {
      app.die("force stop")
      install.system.forceStop()
    },
    Fault("a reboot") {
      app.die("a reboot")
      install.system.reboot()
    },
  )

  // On the thread that calls it, not on Dispatchers.Default: an App blocks its thread while it opens, and eight worlds at once on a
  // pool of four (a CI runner's cores) wait on each other for good.
  private fun world(fault: Fault, moment: Moment): Boolean = runBlocking {
    val cloud = Cloud().start()
    cloud.use {
      val world = World(cloud, Install(synchronized(folder) { folder.newFolder() }), cloud.user("me"), cloud.user("you"))
      val phone = world.phone
      fun note() = phone.files.forEach { world.everything += Cloud.hex(it.data) }
      val edited = phone.add("edited.jpg", content = "original")
      note()
      App(world.install, cloud.address).use { app ->
        app.setUp(world.me)
        app.backUp()
        app.run()
        world.install.crash()
      }
      phone.edit(edited, "edited")
      for (i in 0 until 5) phone.add(if (i == 4) "$i.mp4" else "$i.jpg", content = "photo $i")
      phone.add("card.jpg", content = "on the card", volume = Phone.CARD)
      note()
      val left = AtomicInteger(fault.times)
      val happened = AtomicBoolean()
      fun happens(request: RecordedRequest): MockResponse? {
        if (!moment.matches(request) || left.getAndDecrement() <= 0) return null
        if (happened.compareAndSet(false, true)) fault.does?.invoke(world)
        note()
        return fault.answer?.invoke(request)
      }
      cloud.before = { if (moment.afterwards) null else happens(it) }
      cloud.after = { request, answer -> if (moment.afterwards) happens(request) ?: answer else answer }
      val limits = UploadLimits(parallel = 3, check = 4, page = 3, trouble = 3, stallMillis = 300)
      App(world.install, cloud.address, limits = limits).use { app ->
        world.app = app
        try {
          withTimeout(LONG) {
            choose(app)
            app.index()
            app.begin()
            app.settle(world.install) { happened.get() }
          }
        } catch (e: Throwable) {
          if (!app.isDead) throw AssertionError("${fault.name} at $moment: ${e.message}", e)
        }
        if (!app.isDead) {
          runCatching { app.journal.unfill() }
          world.install.crash()
        }
      }
      // It is over, and time passes.
      cloud.before = { null }
      cloud.after = { _, answer -> answer }
      world.install.system.network = NetworkKind.Unmetered
      for (round in 0 until 5) {
        world.install.clock += Backoff.LONGEST
        App(world.install, cloud.address, limits = limits).use { app ->
          world.app = app
          fault.ends(world)
          if ((app.sessions.state.value as? SessionState.Active)?.session?.account != world.me.key) app.signIn(world.me)
          app.turn(true)
          choose(app)
          app.index()
          withTimeout(LONG) {
            // That the server ended the session is found out beside the answer that says so.
            if (app.run().stop == Stop.SessionOver) withTimeoutOrNull(20_000) { app.sessions.state.first { it !is SessionState.Active } }
            app.engine.verify()
            app.run()
          }
          if (round == 4) check(world, app, "${fault.name} at $moment")
        }
        world.install.crash()
      }
      happened.get()
    }
  }

  private suspend fun choose(app: App) {
    app.choose(Phone.CAMERA)
    app.device.choose(app.account, mapOf(DeviceAlbumId(Phone.CARD, Phone.bucket(Phone.CAMERA)) to AlbumSelection.Selected))
  }

  /**
   * Until everything is on the server, or nothing changes any more. Before the fault [happened], quiet says little: on a slow disk
   * the first job begins only after a while. Then it is waited for longer.
   */
  private suspend fun App.settle(install: Install, happened: () -> Boolean) {
    var quiet = 0
    var before: Any? = null
    while (quiet < (if (happened()) 12 else 400) && !isDead) {
      install.system.tick()
      delay(25)
      val now = engine.uploading.value.size to background.running.value
      if (now == before && now.first == 0 && now.second.isEmpty()) quiet++ else quiet = 0
      before = now
    }
  }

  private suspend fun check(world: World, app: App, what: String) {
    val cloud = world.cloud
    val mine = cloud.of(world.me)
    for (file in world.phone.files) {
      // An edit within the second, of what was sent already, is found when the file is read again: its bytes of before are there.
      val stored = Sha1(checkNotNull(app.facts.find(app.key(file))?.sha1) { "$what: ${file.name} is not indexed" }).hex
      if (!what.startsWith("edited within")) assertEquals("$what: ${file.name}", Cloud.hex(file.data), stored)
      assertEquals("$what: ${file.name} is not there once", 1, mine.count { it.sha1 == stored })
    }
    assertEquals("$what: photos of the phone", 7 - world.deletedHere, world.phone.files.size)
    assertTrue("$what: for another user", cloud.of(world.you).isEmpty())
    assertTrue("$what: deleted on the server", cloud.events.none { it is Cloud.Event.Deleted })
    for (asset in mine) assertTrue("$what: torn", asset.sha1 in world.everything && asset.sha1 == Cloud.hex(asset.bytes))
    val created = cloud.events.filterIsInstance<Cloud.Event.Uploaded>().filter { it.created }.groupingBy { it.sha1 }.eachCount()
    for ((sha1, times) in created) assertTrue("$what: sent as new $times times", times <= if (sha1 in world.takenAway) 2 else 1)
    val asked = HashMap<Pair<String, String>, Boolean>()
    for (event in cloud.events) when (event) {
      is Cloud.Event.Checked -> asked[event.client to event.sha1] = event.wanted
      is Cloud.Event.Uploaded -> assertEquals("$what: sent without asking", true, asked.remove(event.client to event.sha1))
      else -> Unit
    }
    val totals = checkNotNull(app.status().totals)
    assertEquals("$what: $totals", 0, totals.waiting + totals.confirming)
    assertEquals(what, world.phone.files.size, totals.backedUp)
  }

  @Test
  fun `every fault at every moment, and every photo arrives once`() = runBlocking(Dispatchers.Default) {
    val only = System.getProperty("gallery.fault")
    // Each fault at two moments; all of them each night (-Pruns) and when one is asked for.
    val all = only != null || System.getProperty("gallery.runs") != null
    val cells = faults.withIndex().filter { only == null || it.value.name == only }.flatMap { (i, fault) ->
      Moment.entries.filter { all || it.ordinal % 3 == i % 3 }.map { fault to it }
    }
    val permits = Semaphore(8)
    val failed = ConcurrentLinkedQueue<Throwable>()
    val reached = coroutineScope {
      cells.map { (fault, moment) ->
        async(Dispatchers.IO) {
          permits.withPermit {
            try {
              world(fault, moment)
            } catch (e: Throwable) {
              failed += AssertionError("${fault.name} at $moment: ${e.message}", e)
              true
            }
          }
        }
      }.awaitAll()
    }
    failed.firstOrNull()?.let { first -> throw AssertionError("${failed.size} failed:\n" + failed.joinToString("\n") { it.message.orEmpty() }, first) }
    println("${cells.size} cells, ${reached.count { it }} of which happened")
    // A fault that never happened proves nothing.
    if (only == null) assertEquals(cells.filterIndexed { i, _ -> !reached[i] }.map { (fault, moment) -> "${fault.name} at $moment" }, emptyList<String>())
  }
}
