package de.opennoodle.gallery.core.sync

import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.testing.conformance.LONG
import de.opennoodle.gallery.testing.conformance.LONGEST
import de.opennoodle.gallery.testing.conformance.SyncServerModel
import de.opennoodle.gallery.testing.conformance.SyncServerModel.Companion.line
import de.opennoodle.gallery.testing.conformance.SyncServerModel.Companion.lines
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.MockResponseBody
import okio.BufferedSink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration.Companion.hours

/** What a server could do with its stream and its events. */
class HostileSyncTest {
  @get:Rule val folder = TemporaryFolder()

  private fun reading(body: MockResponse, test: suspend (Rig) -> Unit) = runBlocking {
    SyncServerModel().start().use { server ->
      server.streams = SyncServerModel.Script(listOf(body))
      Rig(folder.newFolder(), server.address, RemoteId.parse(server.userId)!!).use { rig -> withTimeout(LONGEST) { test(rig) } }
    }
  }

  private suspend fun Rig.read(): Pair<List<Run>, Throwable?> {
    val runs = mutableListOf<Run>()
    val failure = runCatching { server.stream(listOf(SyncRequest.UsersV1), false).collect { runs += it } }.exceptionOrNull()
    return runs to failure
  }

  /** What one user of the server wrote into the metadata of a photo, say: it stops nothing else. */
  @Test
  fun `a line without a bottom is held back, and what comes after it is read`() {
    val deep = "[".repeat(50_000) + "]".repeat(50_000)
    val body = assetLine("a", 1) + """{"type":"AssetMetadataV1","data":{"assetId":"x","key":"k","value":{"v":$deep}},"ack":"AssetMetadataV1|1"}""" + "\n" + assetLine("b", 2) + complete()
    reading(lines(body)) { rig ->
      val (runs, failure) = rig.read()
      assertEquals(null, failure)
      assertEquals(listOf("AssetV2" to 1, "AssetV2" to 1, "SyncCompleteV1" to 1), runs.map { "${it.entity}" to it.changes.size })
      assertEquals(setOf("AssetMetadataV1"), runs.last().held)
      assertTrue("nothing of it is acknowledged, nor is the end", runs.none { "AssetMetadataV1" in it.acks } && runs.last().acks.isEmpty())
    }
  }

  @Test
  fun `nor is one that is nothing but depth a crash`() {
    for (line in listOf("[".repeat(100_000), """{"a":""".repeat(50_000), "[".repeat(100) + "]".repeat(100), """{"type":${"[".repeat(100)}${"]".repeat(100)}}""")) {
      reading(lines(assetLine("a", 1) + line + "\n" + assetLine("b", 2))) { rig ->
        val (runs, failure) = rig.read()
        assertTrue("$failure", failure is IOException)
        assertEquals(1, runs.single().changes.size)
      }
    }
  }

  private val sent = AtomicLong()

  /** Fast at first. After that no faster than a client that has decided not to read on can close the connection. */
  private fun endless(code: Int = 200, piece: (Long) -> String) = MockResponse.Builder().code(code).addHeader("Content-Type", "application/jsonlines+json").body(object : MockResponseBody {
    override val contentLength = -1L
    override fun writeTo(sink: BufferedSink) {
      sent.set(0)
      var i = 0L
      while (sent.get() < 100_000_000) piece(i++).let {
        sink.writeUtf8(it)
        if (sent.addAndGet(it.length.toLong()) > 15_000_000) Thread.sleep(50)
      }
    }
  }).build()

  @Test
  fun `the text of a refusal is not read to its end`() = reading(endless(400) { " ".repeat(64_000) }) { rig ->
    val (_, failure) = rig.read()
    assertTrue("$failure", (failure as? AppException)?.error is AppError.Validation)
    assertTrue("${sent.get()}", sent.get() < 20_000_000)
  }

  @Test
  fun `types without end, or with endless names, are no stream`() {
    for (name in listOf<(Long) -> String>({ "Type$it" }, { "T".repeat(5_000_000) })) {
      reading(endless { line(name(it), JsonObject(emptyMap()), "x|$it") }) { rig ->
        val (runs, failure) = rig.read()
        assertTrue("$failure", failure is IOException)
        assertTrue("${sent.get()}", sent.get() < 40_000_000 && runs.isEmpty())
        assertTrue("${rig.logged.sumOf { it.length }}", rig.logged.sumOf { it.length } < 100_000)
      }
    }
  }

  private val plain = JsonObject(mapOf("x" to JsonPrimitive(1)))

  private fun events(test: suspend (SyncServerModel, Rig, MutableList<ServerEvent>) -> Unit) = runBlocking {
    SyncServerModel().start().use { server ->
      Rig(folder.newFolder(), server.address, RemoteId.parse(server.userId)!!).use { rig ->
        val heard = java.util.concurrent.CopyOnWriteArrayList<ServerEvent>()
        rig.scope.launch { EventSocket(rig.connection).events(rig.session).collect { heard += it } }
        withTimeout(LONG) {
          while (heard.isEmpty()) delay(10)
          test(server, rig, heard)
        }
      }
    }
  }

  @Test
  fun `an event without a bottom is none`() = events { server, _, heard ->
    for (text in listOf("42[\"on_x\"," + "[".repeat(50_000) + "]".repeat(50_000) + "]", "42" + "[".repeat(50_000), "42[\"on_y\"," + "[".repeat(80) + "]".repeat(80) + "]")) server.sockets.single().send(text)
    server.emit("on_z", plain)
    while (heard.none { it.name == "on_z" }) delay(10)
    assertEquals(listOf("connect", "on_z"), heard.map { it.name })
  }

  @Test
  fun `greetings and pings without end cost nothing`() = events { server, rig, heard ->
    val before = Thread.getAllStackTraces().size
    repeat(500) { server.sockets.single().send("0{\"pingInterval\":1,\"pingTimeout\":9999999}") }
    server.sockets.single().send("2" + "p".repeat(500_000))
    server.emit("on_z", plain)
    while (heard.none { it.name == "on_z" }) delay(10)
    delay(200)
    assertTrue("one greeting has one answer", server.received.count { it == "40" } <= 2)
    assertTrue("a ping is not sent back at any size", server.received.none { it.length > 1_000 })
    assertTrue(Thread.getAllStackTraces().size < before + 50 && rig.logged.size < 100)
  }

  @Test
  fun `a batch is handed over when it is large, however many more come`() = runBlocking {
    val sizes = java.util.concurrent.CopyOnWriteArrayList<Int>()
    val batcher = Batcher<Int>(1.hours, 2.hours) { sizes += it.size }
    val job = launch(Dispatchers.Default) { batcher.run() }
    withContext(Dispatchers.Default) { repeat(5_000) { batcher.add(it) } }
    withTimeoutOrNull(LONG) { while (sizes.sum() < 1_000) delay(10) }
    job.cancel()
    assertTrue("$sizes", sizes.isNotEmpty() && sizes.max() <= 1_024)
  }
}
