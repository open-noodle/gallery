package de.opennoodle.gallery.core.backup

import de.opennoodle.gallery.core.api.BackupCursor
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockResponse
import mockwebserver3.RecordedRequest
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
  fun app(install: Install = this.install, killAt: (String) -> Boolean = { false }, parallel: Int = 1, stall: Long = 90_000, limit: Long = 60_000, block: suspend App.() -> Unit) = runBlocking {
    App(install, cloud.address, killAt, UploadLimits(parallel = parallel, check = 10, page = 25, stallMillis = stall)).use { app ->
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

  fun names(user: Cloud.User = me) = cloud.of(user).map { it.name }

  fun uploads(user: Cloud.User = me) = cloud.events.filterIsInstance<Cloud.Event.Uploaded>().filter { it.user == user.name }

  fun assertDone(uploaded: Int, result: RunResult) = assertEquals(Stop.Done to uploaded, result.stop to result.uploaded)

  suspend fun until(what: String, condition: suspend () -> Boolean) {
    val end = System.nanoTime() + 10_000_000_000
    while (!condition()) {
      check(System.nanoTime() < end) { "not in 10 s: $what" }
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
      ),
      lists.mapValues { it.value.size },
    )
    return lists.filterValues { it.isNotEmpty() }
  }

  /** Each has to say what it is about, so nothing is left over. */
  suspend fun App.totals() = checkNotNull(status().totals).also {
    assertEquals(
      it.total, it.backedUp + it.inServerTrash + it.confirming + it.keptAsDuplicate + it.needsAttention + it.waiting + it.unreadable,
    )
  }
}
