package de.opennoodle.gallery.core.backup

import de.opennoodle.gallery.core.api.AlbumSelection
import de.opennoodle.gallery.core.device.Phone
import de.opennoodle.gallery.testing.conformance.LONG
import de.opennoodle.gallery.testing.conformance.LONGEST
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
import java.util.SplittableRandom
import java.util.concurrent.TimeUnit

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
    var faults = 0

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
    }

    fun happensToPhone() {
      val file = phone.files.filter { !it.trashed }.takeIf { it.isNotEmpty() }?.any()
      if (file == null || chance(40)) return add()
      when (random.nextInt(8)) {
        0 -> phone.edit(file, content())
        1 -> phone.editWithinSecond(file, file.content.replace('n', 'm'))
        2 -> phone.delete(file)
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
      when (random.nextInt(6)) {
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
      if (chance(70)) app.scan()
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
      app.signIn(user)
      app.turn(true)
      if (user == me) app.choose(camera)
      app.choose(holiday)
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
            episode(app)
          }
        }
      } catch (e: Killed) {
        log += e.message!!
      } catch (_: ClassCastException) {
        // The session ended between two lines of this test.
      } catch (e: JournalException) {
        if (!app.isDead) throw e
      } catch (e: Exception) {
        if (!app.isDead) throw e
      } finally {
        app.close()
      }
      if (!app.isDead) install.crash()
    }
    calm()
    me.quota = null
    you.quota = null
    // Time passes, and nothing is in the way any more.
    repeat(8) { round ->
      install.clock += Backoff.LONGEST
      App(install, cloud.address, limits = UploadLimits(parallel = 3, settlesMillis = LONG)).use { app ->
        if (round == 0 || !app.signedIn()) app.setUp(me, camera, holiday)
        withTimeout(LONGEST) {
          app.index()
          app.run()
          if (round == 7) check(app)
        }
      }
      install.crash()
    }
  }

  private suspend fun World.check(app: App) {
    // No photo is lost.
    val selected = phone.files.filter { !it.trashed && it.onDisk && it.folder in listOf(camera, holiday) && !it.name.endsWith(".tif") }
    for (file in selected) {
      // An edit nobody could see is found when the file is read again (4.5): its bytes of before are there instead.
      val sha1 = Cloud.hex(file.data)
      val stored = Sha1(checkNotNull(app.facts.find(app.key(file))?.sha1) { "not indexed: ${file.name}" }).hex
      val there = cloud.of(me).any { it.sha1 == stored } || (me.id to stored) in cloud.tombstones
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
    val left = app.journal.attempts(app.account).filter { attempt -> attempt.source is Source.Device && app.facts.isWork(app.session, attempt.source.key) }
    assertEquals(emptyList<Attempt>(), left)
    assertEquals(emptyList<PendingFollowup>(), app.journal.followups(app.account).filter { it.what !is Followup.Stack })
    assertEquals(emptyList<Accepted>(), app.journal.accepted(app.account).filter { it.relation != Relation.Other })
  }

  @Test
  fun `whatever happens, every photo arrives, once, whole and for whom it was meant`() {
    val one = System.getProperty("gallery.seed")?.toLong()
    val seeds = if (one != null) listOf(one) else (1L..(System.getProperty("gallery.runs")?.toLong() ?: 60)).toList()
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
