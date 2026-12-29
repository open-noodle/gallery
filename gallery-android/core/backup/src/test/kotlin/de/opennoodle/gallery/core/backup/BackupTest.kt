package de.opennoodle.gallery.core.backup

import de.opennoodle.gallery.core.api.BackupCursor
import de.opennoodle.gallery.testing.conformance.LONG
import de.opennoodle.gallery.testing.conformance.LONGEST
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockResponse
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.rules.TemporaryFolder

/** A phone, a server and the app between them. */
abstract class BackupTest {
  @get:Rule val folder = TemporaryFolder()
  private var opened: Cloud? = null
  open val isGallery = true
  val cloud by lazy { Cloud(isGallery).start().also { opened = it } }
  val me by lazy { cloud.user("me") }
  val install by lazy { Install(folder.newFolder()) }

  @After
  fun stop() {
    opened?.close()
  }

  /** A new process of the app each time; what is in memory of the last is gone. */
  fun app(install: Install = this.install, killAt: (String) -> Boolean = { false }, parallel: Int = 1, limits: UploadLimits = UploadLimits(parallel = parallel, check = 10, page = 25, settlesMillis = LONG), limit: Long = LONGEST, block: suspend App.() -> Unit) = runBlocking {
    App(install, cloud.address, killAt, limits).use { app ->
      try {
        withTimeout(limit) { app.block() }
      } catch (e: Throwable) {
        println(app.logged.joinToString("\n"))
        println(cloud.requests)
        throw e
      }
    }
  }

  fun RecordedRequest.isUpload() = method == "POST" && url.encodedPath == "/api/assets"

  fun RecordedRequest.isCheck() = url.encodedPath.endsWith("/bulk-upload-check")

  /** Instead of handling uploads, [times] times. */
  fun onUploads(times: Int = Int.MAX_VALUE, answer: (RecordedRequest) -> MockResponse?) {
    var left = times
    cloud.before = { if (it.isUpload() && left-- > 0) answer(it) else null }
  }

  /** Android stops a job after about ten minutes, [after] into what it sends, and no upload resumes. */
  suspend fun App.cutInAJob(after: Long) {
    val release = CountDownLatch(1)
    val arrived = CountDownLatch(1)
    onUploads {
      install.clock += after
      arrived.countDown()
      release.await(LONG, TimeUnit.MILLISECONDS)
      MockResponse.Builder().onResponseStart(SocketEffect.CloseSocket()).build()
    }
    coroutineScope {
      val running = launch { run(RunReason.Job) }
      while (arrived.count > 0) delay(5)
      running.cancelAndJoin()
    }
    release.countDown()
    cloud.before = { null }
  }

  fun names(user: Cloud.User = me) = cloud.of(user).map { it.name }

  fun uploads(user: Cloud.User = me) = cloud.events.filterIsInstance<Cloud.Event.Uploaded>().filter { it.user == user.name }

  fun assertDone(uploaded: Int, result: RunResult) = assertEquals(Stop.Done to uploaded, result.stop to result.uploaded)

  /** Blocks whoever answers a request. */
  fun CountDownLatch.awaitLong(): Boolean = await(LONG, TimeUnit.MILLISECONDS)

  suspend fun until(what: String, condition: suspend () -> Boolean) {
    val end = System.nanoTime() + LONG * 1_000_000
    while (!condition()) {
      check(System.nanoTime() < end) { "never: $what" }
      delay(5)
    }
  }

  /** In pages that are as small as they can be. */
  suspend fun App.all(group: BackupGroup, limit: Int = 1): List<BackupPhoto> = buildList {
    var cursor: BackupCursor? = null
    do {
      val page = engine.photos(group, cursor, limit)
      addAll(page.photos)
      cursor = page.next
    } while (cursor != null)
  }

  /** Each list is as long as its count says. */
  suspend fun App.lists(): Map<BackupGroup, List<String>> {
    val totals = totals()
    val lists = BackupGroup.entries.associateWith { group -> all(group).map { it.item.name } }
    val failing = totals.failing.values.sum()
    assertEquals(
      mapOf(
        BackupGroup.Waiting to totals.waiting - failing, BackupGroup.Failed to failing + totals.unreadable, BackupGroup.Confirming to totals.confirming,
        BackupGroup.KeptAsDuplicate to totals.keptAsDuplicate, BackupGroup.NeedsAttention to totals.needsAttention,
        BackupGroup.InServerTrash to totals.inServerTrash, BackupGroup.NotSupported to totals.notSupported, BackupGroup.LeftOut to totals.leftOut,
        BackupGroup.KeptOff to totals.keptOff, BackupGroup.Shared to totals.shared,
      ),
      lists.mapValues { it.value.size },
    )
    return lists.filterValues { it.isNotEmpty() }
  }

  /** Each has to say what it is about, so nothing is left over. */
  suspend fun App.totals() = checkNotNull(status().totals).also {
    assertEquals(
      it.total, it.backedUp + it.inServerTrash + it.confirming + it.keptAsDuplicate + it.needsAttention + it.waiting + it.unreadable + it.heldForAnswer,
    )
  }
}
