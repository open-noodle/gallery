package de.opennoodle.gallery.core.sync

import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.testing.conformance.LONG
import de.opennoodle.gallery.testing.conformance.LONGEST
import de.opennoodle.gallery.testing.conformance.SyncServerModel
import de.opennoodle.gallery.testing.conformance.SyncServerModel.Companion.line
import de.opennoodle.gallery.testing.conformance.SyncServerModel.Companion.lines
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import mockwebserver3.MockResponse
import mockwebserver3.MockResponseBody
import mockwebserver3.SocketEffect
import okio.BufferedSink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Reading `/sync/stream`: lines to runs, whatever the network does to them. */
class SyncStreamTest {
  @get:Rule val folder = TemporaryFolder()

  private fun reading(body: MockResponse, limits: SyncServer.Limits = SyncServer.Limits(), test: suspend (Rig) -> Unit) = runBlocking {
    SyncServerModel().start().use { server ->
      server.streams = SyncServerModel.Script(listOf(body))
      Rig(folder.root, server.address, RemoteId.parse(server.userId)!!, limits = limits).use { rig -> withTimeout(LONGEST) { test(rig) } }
    }
  }

  private suspend fun Rig.runs(): List<Run> = server.stream(listOf(SyncRequest.UsersV1), false).toList()

  private fun Run.text() = "$entity x${changes.size} ${acks.values.joinToString()}"

  /** Every byte of a multi-byte character in its own chunk. */
  private fun inChunks(body: String, size: Int) =
    MockResponse.Builder().addHeader("Content-Type", "application/jsonlines+json").chunkedBody(body, size).build()

  @Test
  fun `lines come out whole, whatever the chunks`() {
    val name = "Ünï Çödé 用户 🙂"
    val body = assetLine(name, 1) + "\n" + line("AssetV2", asset("b"), "AssetV2|2").replace("\n", "\r\n") + complete()
    for (size in listOf(1, 2, 3, 7, 64, 100_000)) {
      folder.delete()
      folder.create()
      reading(inChunks(body, size)) { rig ->
        val runs = rig.runs()
        assertEquals(listOf("AssetV2 x2 AssetV2|2", "SyncCompleteV1 x1 SyncCompleteV1|999"), runs.map { it.text() })
        assertEquals("$name.jpg", (runs[0].changes[0] as Change.Asset).row.name)
      }
    }
  }

  @Test
  fun `a run ends where the type changes, and is acknowledged with its last line`() =
    reading(lines(assetLine("a", 1) + assetLine("b", 2) + assetLine("c", 1, "PartnerAssetV2") + assetLine("d", 3) + complete())) { rig ->
      assertEquals(
        listOf("AssetV2 x2 AssetV2|2", "PartnerAssetV2 x1 PartnerAssetV2|1", "AssetV2 x1 AssetV2|3", "SyncCompleteV1 x1 SyncCompleteV1|999"),
        rig.runs().map { it.text() },
      )
    }

  @Test
  fun `a run ends after so many lines, or so many bytes`() {
    val body = (1..10).joinToString("") { assetLine("a$it", it) }
    reading(lines(body), SyncServer.Limits(lines = 4)) { rig ->
      assertEquals(listOf("AssetV2 x4 AssetV2|4", "AssetV2 x4 AssetV2|8", "AssetV2 x2 AssetV2|10"), rig.runs().map { it.text() })
    }
    folder.delete()
    folder.create()
    reading(lines(body), SyncServer.Limits(bytes = assetLine("a1", 1).length + 10)) { rig ->
      assertEquals(listOf(2, 2, 2, 2, 2), rig.runs().map { it.changes.size })
    }
  }

  @Test
  fun `a line that the end cut off is none`() = reading(lines(assetLine("a", 1) + assetLine("b", 2).dropLast(1))) { rig ->
    assertEquals(listOf("AssetV2 x1 AssetV2|1"), rig.runs().map { it.text() })
  }

  @Test
  fun `an empty stream is no run`() = reading(lines("")) { rig -> assertEquals(emptyList<Run>(), rig.runs()) }

  private suspend fun Rig.collectUntilFailure(): Pair<List<String>, Throwable> {
    val runs = mutableListOf<String>()
    try {
      server.stream(listOf(SyncRequest.UsersV1), false).collect { runs += it.text() }
    } catch (e: Exception) {
      return runs to e
    }
    fail("ended without a failure after $runs")
    error("")
  }

  @Test
  fun `what came whole before the connection broke is kept`() {
    val whole = assetLine("a", 1) + assetLine("b", 2)
    val broken = MockResponse.Builder().addHeader("Content-Type", "application/jsonlines+json").body(whole + "{\"type\":\"Asse" + "x".repeat(100_000))
      .onResponseBody(SocketEffect.CloseSocket()).build()
    reading(broken) { rig ->
      val (runs, failure) = rig.collectUntilFailure()
      assertEquals(listOf("AssetV2 x2 AssetV2|2"), runs)
      assertTrue("$failure", failure is IOException)
    }
  }

  @Test
  fun `a line that is no JSON fails the stream, after what came before it`() {
    for (garbage in listOf("<html>\n", "[1]\n", "{\"type\":\n", "{\"data\":{}}\n", "null\n")) {
      folder.delete()
      folder.create()
      reading(lines(assetLine("a", 1) + garbage + assetLine("b", 2) + complete())) { rig ->
        val (runs, failure) = rig.collectUntilFailure()
        assertEquals(garbage, listOf("AssetV2 x1 AssetV2|1"), runs)
        assertTrue("$failure", failure is IOException)
      }
    }
  }

  @Test
  fun `a line without an end is given up on`() = reading(lines(assetLine("a", 1) + "x".repeat(17_000_000))) { rig ->
    val (runs, failure) = rig.collectUntilFailure()
    assertEquals(listOf("AssetV2 x1 AssetV2|1"), runs)
    assertEquals("an endless line", failure.message)
  }

  @Test
  fun `an answer that is no stream says why`() {
    fun answer(code: Int, body: String, type: String = "application/json") =
      MockResponse.Builder().code(code).addHeader("Content-Type", type).body(body).build()
    val expected = listOf(
      answer(400, """{"message":"Invalid input"}""") to AppError.Validation("Invalid input"),
      answer(403, """{"message":"Sync endpoints cannot be used with API keys"}""") to AppError.Forbidden,
      answer(500, "") to AppError.Unreachable,
      answer(503, "") to AppError.Unreachable,
      answer(200, "<html>Sign in to this Wi-Fi</html>", "text/html") to AppError.Unreachable,
    )
    for ((answer, error) in expected) {
      folder.delete()
      folder.create()
      reading(answer) { rig -> assertEquals(error, (rig.collectUntilFailure().second as AppException).error) }
    }
  }

  // Types and lines that cannot be read

  @Test
  fun `a type of a later server is held back, and only that type`() = reading(
    lines(
      assetLine("a", 1) + line("FutureThingV9", JsonObject(emptyMap()), "FutureThingV9|7") + line("SyncAckV1", JsonObject(emptyMap()), "FutureThingV9|8") +
        line("SyncAckV1", JsonObject(emptyMap()), "PartnerAssetBackfillV2|3") + assetLine("b", 2) + complete(),
    ),
  ) { rig ->
    val runs = rig.runs()
    assertEquals(
      listOf("AssetV2 x1 AssetV2|1", "SyncAckV1 x2 PartnerAssetBackfillV2|3", "AssetV2 x1 AssetV2|2", "SyncCompleteV1 x1 "),
      runs.map { it.text() },
    )
    assertEquals(setOf("FutureThingV9"), runs.last().held)
    assertTrue("${rig.logged}", rig.logged.any { "FutureThingV9" in it })
  }

  @Test
  fun `a line that cannot be read holds its type back from there on, and the rest goes on`() {
    val unreadable = line("AssetV2", JsonObject(asset("x") - "id"), "AssetV2|2")
    reading(lines(assetLine("a", 1) + unreadable + assetLine("b", 3) + line("AssetExifV1", exif("a"), "AssetExifV1|9") + complete())) { rig ->
      assertEquals(
        listOf("AssetV2 x1 AssetV2|1", "AssetV2 x1 ", "AssetExifV1 x1 AssetExifV1|9", "SyncCompleteV1 x1 "), rig.runs().map { it.text() },
      )
    }
  }

  @Test
  fun `checkpoints of several types in a row are all kept, the newest of each`() = reading(
    lines(
      listOf("AlbumUserBackfillV1|1", "PartnerStackBackfillV1|5", "AlbumUserBackfillV1|2")
        .joinToString("") { line("SyncAckV1", JsonObject(emptyMap()), it) },
    ),
  ) { rig -> assertEquals(listOf("PartnerStackBackfillV1|5", "AlbumUserBackfillV1|2"), rig.runs().single().acks.values.toList()) }

  // Pace

  /** Writes as fast as it is let, and counts. */
  private fun endless(written: AtomicInteger, stopped: CountDownLatch) = MockResponse.Builder().addHeader("Content-Type", "application/jsonlines+json")
    .body(object : MockResponseBody {
      override val contentLength = -1L
      override fun writeTo(sink: BufferedSink) {
        try {
          while (true) {
            sink.writeUtf8(assetLine("a", written.incrementAndGet()))
            sink.flush()
          }
        } catch (_: IOException) {
          stopped.countDown()
        }
      }
    }).build()

  @Test
  fun `nothing is read ahead of a slow database, and the server waits`() {
    val written = AtomicInteger()
    reading(endless(written, CountDownLatch(1)), SyncServer.Limits(lines = 100)) { rig ->
      val job = rig.scope.launch { rig.server.stream(listOf(SyncRequest.UsersV1), false).collect { delay(Long.MAX_VALUE) } }
      // What fits in socket buffers, and then nothing more. A pause of the machine's is no end: two seconds without a line are.
      var before = -1
      withTimeout(LONG) {
        while (before != written.get() || before <= 100) {
          before = written.get()
          delay(2_000)
        }
      }
      job.cancelAndJoin()
    }
  }

  @Test
  fun `cancelling ends the call at once, also between two lines`() {
    val stopped = CountDownLatch(1)
    reading(endless(AtomicInteger(), stopped), SyncServer.Limits(lines = 10)) { rig ->
      val first = CompletableDeferred<Unit>()
      val job = rig.scope.launch { rig.server.stream(listOf(SyncRequest.UsersV1), false).collect { first.complete(Unit) } }
      first.await()
      job.cancelAndJoin()
      assertTrue("the server noticed", stopped.await(LONG, TimeUnit.MILLISECONDS))
    }
    folder.delete()
    folder.create()
    // Headers and a line, then silence.
    val over = CountDownLatch(1)
    val silent = CountDownLatch(1)
    reading(silentAfter(assetLine("a", 1), over, silent = silent)) { rig ->
      val job = rig.scope.launch(Dispatchers.Default) { rig.server.stream(listOf(SyncRequest.UsersV1), false).collect { } }
      assertTrue("it has said all it will", runInterruptible(Dispatchers.IO) { silent.await(LONG, TimeUnit.MILLISECONDS) })
      delay(500)
      withTimeout(LONG) { job.cancelAndJoin() }
      over.countDown()
    }
  }

  private fun silentAfter(body: String, until: CountDownLatch = CountDownLatch(1), then: String = "", silent: CountDownLatch = CountDownLatch(1)) =
    MockResponse.Builder().addHeader("Content-Type", "application/jsonlines+json").body(object : MockResponseBody {
      override val contentLength = -1L
      override fun writeTo(sink: BufferedSink) {
        sink.writeUtf8(body)
        sink.flush()
        silent.countDown()
        until.await(LONGEST, TimeUnit.MILLISECONDS)
        sink.writeUtf8(then)
        sink.flush()
      }
    }).onResponseEnd(SocketEffect.CloseSocket()).build()

  @Test
  fun `a server that thinks long is waited for while it answers otherwise`() {
    val done = CountDownLatch(1)
    reading(silentAfter(assetLine("a", 1), done, complete()), SyncServer.Limits(doubtAfter = 100)) { rig ->
      rig.scope.launch {
        delay(1_500)
        done.countDown()
      }
      assertEquals(listOf("AssetV2 x1 AssetV2|1", "SyncCompleteV1 x1 SyncCompleteV1|999"), rig.runs().map { it.text() })
    }
  }

  @Test
  fun `a server that is gone is given up on`() = runBlocking {
    val over = CountDownLatch(1)
    SyncServerModel().start().use { server ->
      server.streams = SyncServerModel.Script(listOf(silentAfter(assetLine("a", 1), over)))
      Rig(folder.root, server.address, RemoteId.parse(server.userId)!!, limits = SyncServer.Limits(doubtAfter = 100)).use { rig ->
        rig.server.version()
        server.ping = { MockResponse.Builder().code(502).build() }
        val (runs, failure) = try {
          withTimeout(LONG) { rig.collectUntilFailure() }
        } finally {
          over.countDown()
        }
        assertEquals(listOf("AssetV2 x1 AssetV2|1"), runs)
        assertTrue("$failure", failure is IOException)
      }
    }
  }
}
