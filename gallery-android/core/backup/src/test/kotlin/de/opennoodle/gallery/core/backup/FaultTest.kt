package de.opennoodle.gallery.core.backup

import de.opennoodle.gallery.core.api.AlbumSelection
import de.opennoodle.gallery.core.api.Backoff
import de.opennoodle.gallery.core.api.MediaAccess
import de.opennoodle.gallery.core.device.Phone
import de.opennoodle.gallery.testing.conformance.LONG
import de.opennoodle.gallery.testing.conformance.LONGEST
import de.opennoodle.gallery.testing.conformance.SyncServerModel
import java.util.SplittableRandom
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockResponse
import mockwebserver3.SocketEffect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Anything that can happen, in any order: the process ends, the server fails, answers get lost, files change, the clock jumps, the
 * quota is full, other users sign in, another app uploads the same photos. When it is over and time passes, every photo is there.
 * `-Pruns=…` for more of it, `-Pseed=…` for one again.
 */
class FaultTest {
  @get:Rule val folder = TemporaryFolder()

  private val camera = Phone.CAMERA
  private val holiday = "DCIM/Holiday/"
  private val private = "Pictures/Private/"

  private inner class World(val seed: Long) {
    val random = SplittableRandom(seed)
    val isGallery = chance(70)
    val cloud = Cloud(isGallery).start()
    val me = cloud.user("me")
    val you = cloud.user("you")
    val install = Install(folder.newFolder())
    val phone get() = install.phone

    /** Every content any file ever had, and what was put on the server by others. */
    val contents = HashSet<String>()
    val others = HashSet<String>()

    /** What each user may have sent: what was in the albums they chose, or what they asked for. */
    val allowed = mapOf("me" to HashSet<String>(), "you" to HashSet())
    val asked = mapOf("me" to HashSet<Phone.File>(), "you" to HashSet())
    val deletions = HashMap<Pair<String, String>, Int>()
    val log = ArrayList<String>()
    var number = 0
    var files = 0
    var faults = 0
    var full = false

    fun chance(percent: Int) = random.nextInt(100) < percent
    fun <T> List<T>.any(): T = this[random.nextInt(size)]

    private fun folderOf(user: String) = if (user == "me") listOf(camera, holiday) else listOf(holiday)

    fun note(file: Phone.File) {
      val sha1 = Cloud.hex(file.data)
      contents += sha1
      for (user in allowed.keys) if (file.folder in folderOf(user) || file in asked.getValue(user)) allowed.getValue(user) += sha1
    }

    fun content() = if (chance(15)) "common ${random.nextInt(3)}" else "content ${number++} ${"x".repeat(random.nextInt(50))}"

    fun add() {
      phone.now += random.nextInt(3)
      val name = if (chance(5)) "${number++}.tif" else if (chance(10)) "${number++}.mp4" else "${number++}.jpg"
      note(phone.add(name, listOf(camera, camera, holiday, private).any(), content()))
      files++
    }

    fun happensToPhone() {
      val file = phone.files.filter { !it.trashed }.takeIf { it.isNotEmpty() }?.any()
      if (file == null || chance(40)) return add()
      when (random.nextInt(11)) {
        8 -> phone.media = listOf(MediaAccess.None, MediaAccess.Partial, MediaAccess.Full, MediaAccess.Full).any().also { file.picked = true }
        9 -> if (chance(50)) phone.location = !phone.location else phone.offload(file, chance(50))
        10 -> if (phone.faults.isEmpty()) phone.faults[file.name] = Phone.broken else phone.faults.clear()
        0 -> phone.edit(file, content())
        1 -> phone.editWithinSecond(file, file.content.replace('n', 'm'))
        2 -> {
          phone.delete(file)
          files--
        }
        3 -> phone.trash(file)
        4 -> phone.favorite(file)
        5 -> phone.rename(file, "renamed ${number++}.jpg")
        6 -> phone.move(file, listOf(camera, holiday).any())
        7 -> if (chance(20)) phone.reset()
      }
      phone.files.forEach(::note)
    }

    fun happensToServer() = synchronized(cloud) {
      val user = if (chance(80)) me else you
      val asset = cloud.of(user).takeIf { it.isNotEmpty() }?.any()
      when (random.nextInt(7)) {
        // Restored from a backup: some of it is gone, and nobody is told.
        6 -> if (chance(30)) {
          val keep = cloud.assets.keys.filter { chance(70) }.toSet()
          for (lost in cloud.assets.values.filter { it.id !in keep }) deletions.merge(lost.owner to lost.sha1, 1, Int::plus)
          cloud.restore { it.id in keep }
          for (one in listOf(me, you)) {
            one.sync.remove("X", SyncServerModel.data()) { _, row -> cloud.assets.keys.none { it in "$row" } }
            one.sync.forgetDeletions()
          }
        }
        0 -> {
          val bytes = (phone.files.takeIf { it.isNotEmpty() && chance(60) }?.any()?.data ?: content().toByteArray())
          val sha1 = Cloud.hex(bytes)
          if (cloud.of(user).none { it.sha1 == sha1 }) {
            others += sha1
            cloud.store(user, bytes)
          }
        }
        1 -> if (asset != null) {
          deletions.merge(asset.owner to asset.sha1, 1, Int::plus)
          cloud.delete(asset)
        }
        2 -> if (asset != null) cloud.change(asset) { trashed = !trashed }
        3 -> if (asset != null && chance(50)) cloud.change(asset) { visibility = listOf("locked", "timeline", "archive").any() }
        4 -> {
          val other = cloud.of(user).filter { it != asset }.takeIf { it.isNotEmpty() }?.any()
          if (isGallery && asset != null && other != null) {
            deletions.merge(other.owner to other.sha1, 1, Int::plus)
            cloud.resolve(asset, other)
          }
        }
        5 -> me.quota = if (chance(50)) null else random.nextLong(2_000)
      }
    }

    /** Answers of the server and of what is between it and the phone. */
    fun faulty() {
      val lock = SplittableRandom(random.nextLong())
      fun roll(percent: Int) = synchronized(lock) { lock.nextInt(100) < percent }
      fun <T> one(of: List<T>) = synchronized(lock) { of[lock.nextInt(of.size)] }
      val cut = { MockResponse.Builder().onResponseStart(SocketEffect.CloseSocket()).build() }
      cloud.before = { request ->
        when {
          !roll(faults) -> null
          else -> one(
            listOf(
              cut, { Cloud.error(500, "Internal server error") }, { MockResponse.Builder().code(one(listOf(502, 503, 504))).build() },
              { MockResponse.Builder().code(429).build() }, { MockResponse.Builder().addHeader("Content-Type", "text/html").body("<html>portal").build() },
              {
                if (request.url.encodedPath == "/api/assets" && roll(50)) Cloud.error(400, "Checksum mismatch")
                else if (request.url.encodedPath == "/api/assets") MockResponse.Builder().code(413).build()
                else cut()
              },
              { Cloud.error(401, "Invalid user token") },
              { Cloud.error(500, "slow").newBuilder().throttleBody(4, 5, TimeUnit.MILLISECONDS).build() },
              { MockResponse.Builder().onRequestBody(SocketEffect.CloseSocket()).build() },
            ),
          )()
        }
      }
      cloud.after = { _, answer ->
        when {
          !roll(faults) -> answer
          roll(70) -> cut()
          else -> answer.newBuilder().headersDelay(one(listOf(1L, 20, 60)), TimeUnit.MILLISECONDS).build()
        }
      }
    }

    fun calm() {
      cloud.before = { null }
      cloud.after = { _, answer -> answer }
    }
  }

  private suspend fun World.episode(app: App) {
    if (chance(10)) app.conditions.network.value = NetworkKind.entries.any()
    if (chance(10)) app.conditions.batteryLow.value = chance(50)
    if (app.signedIn()) {
      if (chance(10)) app.turn(chance(60), NetworkRules(chance(50), chance(50)))
      if (chance(8)) app.choose(if (app.account == me.key) camera else holiday, if (chance(50)) AlbumSelection.None else AlbumSelection.Selected)
      if (chance(70) && phone.media != MediaAccess.None) app.scan()
      if (chance(70)) app.hash()
      if (chance(30)) {
        val file = phone.files.filter { !it.trashed }.takeIf { it.isNotEmpty() }?.any()
        if (file != null) {
          asked.getValue(cloud.users.values.single { it.key == app.account }.name) += file
          note(file)
          app.engine.request(listOf(app.key(file)))
        }
      }
      if (chance(5)) app.engine.cancel(app.engine.tasks.tasks.value.keys)
      if (chance(5)) app.engine.retryFailed()
      if (chance(5)) app.engine.verify()
    }
    coroutineScope {
      val running = async { app.run(RunReason.entries.any(), if (chance(20)) Budget(uploads = random.nextInt(3)) else Budget.Unlimited) }
      if (chance(40)) {
        delay(random.nextLong(60))
        when (random.nextInt(5)) {
          0 -> happensToPhone()
          1 -> happensToServer()
          2 -> app.conditions.network.value = NetworkKind.entries.any()
          3 -> running.cancel()
          4 -> if (app.signedIn()) app.turn(chance(50))
        }
      }
      running.join()
    }
    if (chance(10)) app.sessions.signOut()
    if (chance(15)) {
      val user = if (chance(70)) me else you
      // A camera folder nobody chose for is backed up: the other one turns it off. Before the sign-in, so that no death and no
      // run falls between the two: a sign-in that a death cut short left `you` signed in with the camera chosen by default, and
      // its photos went to `you` once backup was on.
      app.choose(camera, if (user == me) AlbumSelection.Selected else AlbumSelection.None, user.key)
      app.choose(holiday, account = user.key)
      app.signIn(user)
      app.turn(true)
    }
  }

  /** As Android runs it: nobody calls the uploader but the app itself. */
  private suspend fun World.unseen(app: App) {
    val system = install.system
    app.begin(visible = chance(40))
    repeat(5 + random.nextInt(25)) {
      system.tick()
      delay(10)
      if (chance(15)) when (random.nextInt(9)) {
        0 -> happensToPhone()
        1 -> happensToServer()
        2 -> system.photo()
        3 -> app.network(NetworkKind.entries.any())
        4 -> system.stop(RunKind.entries.any(), random.nextInt(16))
        5 -> app.show(chance(50))
        6 -> system.period()
        7 -> if (app.signedIn()) app.background.backUpNow()
        8 -> if (app.signedIn()) app.background.pause(if (chance(50)) install.clock + random.nextLong(7_200_000) else null)
      }
    }
  }

  private fun App.signedIn() = sessions.state.value is de.opennoodle.gallery.core.model.SessionState.Active

  private fun World.live() = runBlocking {
    repeat(3 + random.nextInt(5)) { add() }
    App(install, cloud.address).use { app ->
      app.setUp(me, camera, holiday)
      app.index()
    }
    install.crash()
    repeat(4 + random.nextInt(5)) {
      faults = listOf(0, 5, 20, 60).any()
      faulty()
      // Where it ends, if it does.
      var left = if (chance(70)) random.nextInt(60) else Int.MAX_VALUE
      val limits = UploadLimits(parallel = 1 + random.nextInt(3), check = 1 + random.nextInt(5), page = 1 + random.nextInt(7), trouble = 3)
      val app = try {
        App(install, cloud.address, killAt = { left-- == 0 }, limits = limits)
      } catch (e: Killed) {
        // A session's end that was cut short is finished when the app starts.
        log += e.message!!
        return@repeat
      }
      try {
        withTimeout(LONGEST) {
          repeat(1 + random.nextInt(4)) {
            repeat(random.nextInt(4)) { happensToPhone() }
            repeat(random.nextInt(3)) { happensToServer() }
            install.clock += listOf(0L, 10_000, 3_600_000, 5 * Backoff.LONGEST, -3 * Backoff.LONGEST).any()
            full = chance(4)
            if (full) app.journal.fill()
            if (chance(35)) unseen(app) else episode(app)
            if (full) app.journal.unfill()
          }
        }
      } catch (e: Killed) {
        log += e.message!!
      } catch (_: ClassCastException) {
        // The session ended between two lines of this test.
      } catch (e: JournalException) {
        if (!app.isDead && !full) throw e
      } catch (e: Exception) {
        if (!app.isDead) throw e
      } finally {
        app.close()
      }
      if (!app.isDead) install.crash()
      when (random.nextInt(6)) {
        0 -> install.system.reboot()
        1 -> install.system.forceStop()
        2 -> install.system.taskManager()
        else -> install.system.killed()
      }
    }
    calm()
    phone.media = MediaAccess.Full
    phone.location = true
    phone.faults.clear()
    phone.files.forEach { phone.offload(it, false) }
    me.quota = null
    you.quota = null
    // Time passes, and nothing is in the way any more.
    repeat(8) { round ->
      install.clock += Backoff.LONGEST
      App(install, cloud.address, limits = UploadLimits(parallel = 3, settlesMillis = LONG)).use { app ->
        if (round == 0 || !app.signedIn()) app.setUp(me, camera, holiday)
        withTimeout(LONGEST) {
          app.engine.pause(null)
          app.index()
          app.run()
          // A server that was restored is found out only by asking.
          app.engine.verify()
          app.run()
          if (round == 7) {
            try {
              check(app)
            } catch (e: AssertionError) {
              // Only a busy CI runner has shown this so far, never a Mac: why the queue passes over what is left is the trace.
              println(why(app))
              throw e
            }
          }
        }
      }
      install.crash()
    }
  }

  /** For each attempt still there, each reason the queue has to leave its photo alone. */
  private suspend fun why(app: App): String = buildString {
    val session = app.session
    val held = heldForAnswer(session, app.facts, app.journal)
    val offered = offeredDeletedOnServer(session, app.facts, app.journal).map { it.device }
    val listed = ArrayList<de.opennoodle.gallery.core.api.BackupItem>()
    var cursor: de.opennoodle.gallery.core.api.BackupCursor? = null
    do {
      val work = app.facts.work(session, cursor, 100) as? de.opennoodle.gallery.core.api.BackupWork.Page ?: break
      listed += work.items
      cursor = work.next
    } while (cursor != null)
    for (attempt in app.journal.attempts(app.account)) {
      val key = (attempt.source as? Source.Device)?.key ?: continue
      val item = listed.firstOrNull { it.device == key }
      appendLine("left: $attempt")
      appendLine("  work: ${app.facts.isWork(session, key)}, listed: ${item != null}, held: ${key in held}, offered: ${key in offered}")
      if (item != null) appendLine("  item: sha1 ${item.sha1?.let { Sha1(it) }}, size ${item.size}, type ${item.type}")
      appendLine("  accepted: ${app.journal.accepted(app.account).filter { it.sha1 == attempt.sha1 }}")
      appendLine("  same bytes: ${listed.filter { it.device != key && attempt.sha1 != null && it.sha1?.contentEquals(attempt.sha1.bytes) == true }.map { it.device }}")
    }
    appendLine("deleted on server: ${app.facts.deletedOnServer(session)?.map { it.device }}")
    appendLine("engine: ${app.logged.takeLast(100).joinToString("\n")}")
  }

  private suspend fun World.check(app: App) {
    // No photo is lost.
    val selected = phone.files.filter { !it.trashed && it.onDisk && it.folder in listOf(camera, holiday) && !it.name.endsWith(".tif") }
    // Deleted for good on the server on purpose, and still on the phone: it waits for the user's answer.
    val held = app.engine.deletedOnServer().filterNot { it.isInTrash }.mapTo(HashSet()) { Sha1(it.sha1).hex }
    for (file in selected) {
      // An edit nobody could see is found when the file is read again: its bytes of before are there instead.
      val sha1 = Cloud.hex(file.data)
      val stored = Sha1(checkNotNull(app.facts.find(app.key(file))?.sha1) { "not indexed: ${file.name}" }).hex
      val there = cloud.of(me).any { it.sha1 == stored } || (me.id to stored) in cloud.tombstones || stored in held
      assertTrue("${file.name} is not on the server ($sha1, $stored)", there)
    }
    val totals = checkNotNull(app.status().totals)
    assertEquals("$totals", 0, totals.waiting + totals.confirming)
    // None came twice as new, unless it was deleted in between.
    val created = cloud.events.filterIsInstance<Cloud.Event.Uploaded>().filter { it.created }.groupingBy { cloud.user(it.user).id to it.sha1 }.eachCount()
    for ((what, times) in created) assertTrue("$what $times", times <= 1 + (deletions[what] ?: 0))
    // Nothing was torn, and nothing was sent that was not asked about since it was sent last.
    val asked = HashMap<Pair<String, String>, Boolean>()
    for (event in cloud.events) when (event) {
      is Cloud.Event.Checked -> asked[event.client to event.sha1] = event.wanted
      is Cloud.Event.Uploaded -> {
        assertEquals("sent without asking: $event", true, asked.remove(event.client to event.sha1))
        assertTrue("bytes that no file ever had: $event", event.sha1 in contents)
        assertTrue("${event.user} never wanted ${event.sha1}", event.sha1 in allowed.getValue(event.user))
      }
      is Cloud.Event.Stacked -> assertEquals(event.ids.size, event.ids.toSet().size)
      is Cloud.Event.Deleted -> throw AssertionError("$event")
      is Cloud.Event.Rejected -> Unit
    }
    for (asset in cloud.assets.values) assertTrue(asset.sha1 in contents || asset.sha1 in others)
    // Nothing is left to do, and nothing of another account was touched.
    // One deleted on the server waits for the user's answer, whatever was under way: a send that a death cut off is asked about once a
    // sync brings it back, if the server took it after all. Before, it showed up here whenever a death fell on that send.
    val answering = heldForAnswer(app.session, app.facts, app.journal)
    val left = app.journal.attempts(app.account).filter { attempt ->
      attempt.source is Source.Device && app.facts.isWork(app.session, attempt.source.key) && attempt.source.key !in answering
    }
    assertEquals(emptyList<Attempt>(), left)
    assertEquals(emptyList<PendingFollowup>(), app.journal.followups(app.account).filter { it.what !is Followup.Stack })
    assertEquals(emptyList<Accepted>(), app.journal.accepted(app.account).filter { it.relation != Relation.Other })
    // What the user did not delete is there still.
    assertEquals(files, phone.files.size)
  }

  @Test
  fun `whatever happens, every photo arrives, once, whole and for whom it was meant`() {
    val one = System.getProperty("gallery.seed")?.toLong()
    val first = System.getProperty("gallery.first")?.toLong() ?: 1L
    val seeds = if (one != null) listOf(one) else List(System.getProperty("gallery.runs")?.toInt() ?: 60) { first + it }
    var uploads = 0
    var deaths = 0
    for (seed in seeds) {
      val world = World(seed)
      try {
        world.live()
      } catch (e: Throwable) {
        throw AssertionError("seed $seed: ${e.message}", e)
      } finally {
        world.cloud.close()
      }
      uploads += world.cloud.events.count { it is Cloud.Event.Uploaded }
      deaths += world.log.size
    }
    println("${seeds.size} worlds, $uploads uploads, $deaths deaths")
    if (one == null) assertTrue("$uploads uploads, $deaths deaths", uploads > 5 * seeds.size && deaths > seeds.size / 2)
  }
}
