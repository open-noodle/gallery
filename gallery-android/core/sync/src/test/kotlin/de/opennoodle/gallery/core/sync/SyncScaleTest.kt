package de.opennoodle.gallery.core.sync

import com.sun.management.OperatingSystemMXBean
import de.opennoodle.gallery.core.api.LibraryView
import de.opennoodle.gallery.core.db.MainTimeline
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.testing.conformance.SyncServerModel
import de.opennoodle.gallery.testing.conformance.SyncServerModel.Companion.data
import de.opennoodle.gallery.testing.conformance.SyncServerModel.Companion.id
import de.opennoodle.gallery.testing.conformance.SyncServerModel.Companion.line
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import mockwebserver3.MockResponse
import mockwebserver3.MockResponseBody
import mockwebserver3.SocketEffect
import okio.BufferedSink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.lang.management.ManagementFactory
import java.time.Instant
import java.util.Base64
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

/**
 * `mobile/test/infrastructure/repositories/shared_space_scale_test.dart`, through the whole engine, in a process with little
 * memory (core/sync/build.gradle.kts): what is streamed is several times what would fit.
 */
class SyncScaleTest {
  @get:Rule val folder = TemporaryFolder()

  private val start = Instant.parse("2024-01-01T00:00:00Z").toEpochMilli()

  private fun uuid(prefix: Int, i: Int) = UUID(prefix.toLong(), i.toLong()).toString()

  /** As the server writes them, without building JSON: a million of those would be what is measured. */
  private fun asset(type: String, i: Int, owner: String, library: String? = null, prefix: Int = 1): String {
    val at = Instant.ofEpochMilli(start - i * 60_000L)
    val time = at.toString().let { if (it.length == 20) it.dropLast(1) + ".000Z" else it }
    val checksum = Base64.getEncoder().encodeToString("$prefix checksum $i of 20b".toByteArray().copyOf(20))
    return """{"type":"$type","data":{"id":"${uuid(prefix, i)}","ownerId":"$owner","originalFileName":"IMG_$i.jpg","thumbhash":"1QcSHQRnh493V4dIh4eXh1h4kJUI","checksum":"$checksum","fileCreatedAt":"$time","fileModifiedAt":"$time","localDateTime":"$time","type":"IMAGE","deletedAt":null,"isFavorite":false,"visibility":"timeline","duration":null,"livePhotoVideoId":null,"stackId":null,"libraryId":${library?.let { "\"$it\"" }},"width":4032,"height":3024,"isEdited":false,"createdAt":"$time"},"ack":"$type|$prefix-$i"}""" + "\n"
  }

  private fun exif(type: String, i: Int, prefix: Int = 1) =
    """{"type":"$type","data":{"assetId":"${uuid(prefix, i)}","description":"","exifImageWidth":4032,"exifImageHeight":3024,"fileSizeInByte":${3_000_000 + i},"orientation":"1","dateTimeOriginal":"2024-01-01T00:00:00.000Z","modifyDate":"2024-01-01T00:00:00.000Z","timeZone":"UTC","latitude":52.5,"longitude":13.4,"projectionType":null,"city":"Berlin","state":"Berlin","country":"Germany","make":"Apple","model":"iPhone 15","lensModel":"main","fNumber":1.8,"focalLength":6.8,"iso":100,"exposureTime":"1/120","profileDescription":null,"rating":null,"fps":null},"ack":"$type|$prefix-$i"}""" + "\n"

  private fun lazily(sent: AtomicLong, lines: Sequence<String>) = MockResponse.Builder().addHeader("Content-Type", "application/jsonlines+json")
    .body(object : MockResponseBody {
      override val contentLength = -1L
      override fun writeTo(sink: BufferedSink) {
        for (line in lines) {
          sink.writeUtf8(line)
          sent.addAndGet(line.length.toLong())
        }
        sink.flush()
      }
    }).onResponseEnd(SocketEffect.CloseSocket()).build()

  /** Runs at every step of the engine. */
  private var at: suspend (String) -> Unit = {}

  private class Scene(val rig: Rig, val sent: AtomicLong) {
    suspend fun count(table: String) = rig.db.read { long("SELECT count(*) FROM $table") }

    /** Until the last photo is there, as a screen reads it. */
    suspend fun timeline(view: LibraryView = LibraryView.Both): Pair<Int, Long> {
      val from = System.nanoTime()
      val size = rig.db.read { MainTimeline(rig.session.account, view).snapshot(this, 1) }.size
      return size to (System.nanoTime() - from) / 1_000_000
    }
  }

  private fun scene(vararg streams: Sequence<String>, block: suspend Scene.() -> Unit) = runBlocking {
    val sent = AtomicLong()
    SyncServerModel().start().use { server ->
      server.syncRequestTypes = SyncRequest.entries.map { it.name }
      server.streams = SyncServerModel.Script(streams.map { lazily(sent, it) })
      Rig(folder.root, server.address, RemoteId.parse(server.userId)!!, steps = 2_000, faults = { at(it) }).use { Scene(it, sent).block() }
    }
  }

  private val end = sequenceOf(complete())
  private val viewer = id("viewer")
  private val peer = id("peer")
  private val member = line("SharedSpaceMemberV1", data("spaceId" to id("space"), "userId" to viewer, "role" to "viewer", "showInTimeline" to true), "SharedSpaceMemberV1|1")

  /** What the process did, in milliseconds of a processor: what else the machine does is not counted. */
  private suspend fun timed(what: String, block: suspend () -> Unit): Long {
    val from = System.nanoTime()
    val before = process.processCpuTime
    block()
    val cpu = (process.processCpuTime - before) / 1_000_000
    println("[scale] $what: ${(System.nanoTime() - from) / 1_000_000} ms, $cpu ms of work")
    return cpu
  }

  private val process = ManagementFactory.getOperatingSystemMXBean() as OperatingSystemMXBean

  @Test
  fun `200,000 photos with their details, in little memory, and a timeline that stays readable meanwhile`() = scene(
    (0 until 200_000).asSequence().map { asset("AssetV2", it, viewer) } + (0 until 200_000).asSequence().map { exif("AssetExifV1", it) } + end,
  ) {
    var reads = 0
    var longest = 0L
    val reader = rig.scope.launch {
      while (true) {
        longest = maxOf(longest, timeline().second)
        reads++
        delay(200)
      }
    }
    val heap = Runtime.getRuntime().maxMemory() / 1_000_000
    timed("first sync of 400,000 lines") { assertTrue(rig.sync() is SyncResult.Complete) }
    reader.cancel()
    println("[scale] ${sent.get() / 1_000_000} MB streamed with a heap of $heap MB; $reads timeline reads meanwhile, the longest $longest ms")
    assertEquals(200_000L, count("remote_asset"))
    assertEquals(200_000L, count("remote_exif"))
    val (size, ms) = timeline()
    println("[scale] timeline of $size in $ms ms")
    assertEquals(200_000, size)
    assertTrue("${sent.get()} bytes through a heap of $heap MB", sent.get() > heap * 1_500_000)
    assertTrue("$reads reads", reads > 3)
  }

  @Test
  fun `a space of half library and half added photos`() = scene(
    sequenceOf(member, line("SharedSpaceLibraryV1", data("spaceId" to id("space"), "libraryId" to id("library"), "createdAt" to NOON), "SharedSpaceLibraryV1|1")) +
      (0 until 50_000).asSequence().map { asset("LibraryAssetCreateV1", it, peer, id("library")) } +
      (50_000 until 100_000).asSequence().map { asset("SharedSpaceAssetCreateV1", it, peer) } +
      (50_000 until 100_000).asSequence().map { line("SharedSpaceToAssetV1", data("spaceId" to id("space"), "assetId" to uuid(1, it)), "SharedSpaceToAssetV1|$it") } + end,
  ) {
    timed("100,000 photos of a space") { assertTrue(rig.sync() is SyncResult.Complete) }
    assertEquals("nothing is pruned", 100_000L, count("remote_asset"))
    val ms = timed("the spaces timeline") { assertEquals(100_000, timeline(LibraryView.Spaces).first) }
    assertTrue("$ms ms", ms < 10_000)
  }

  @Test
  fun `a thousand more after a hundred thousand`() = scene(
    (0 until 100_000).asSequence().map { asset("AssetV2", it, viewer) } + end,
    (100_000 until 101_000).asSequence().map { asset("AssetV2", it, viewer) } + end,
    end,
  ) {
    val first = timed("100,000") { rig.sync() }
    val more = timed("1,000 more") { rig.sync() }
    val nothing = timed("nothing more") { rig.sync() }
    assertEquals(101_000L, count("remote_asset"))
    assertTrue("$more of $first ms", more < first / 5)
    assertTrue("$nothing of $first ms", nothing < first / 5)
  }

  @Test
  fun `a hundred of two hundred libraries are revoked`() = scene(
    (0 until 200).asSequence().flatMap { sequenceOf(library(it), linked(it)) } +
      (0 until 100_000).asSequence().map { asset("LibraryAssetCreateV1", it, peer, uuid(9, it / 500)) } + end,
    (0 until 100).asSequence().map { line("LibraryDeleteV1", data("libraryId" to uuid(9, it)), "LibraryDeleteV1|$it") } + end,
  ) {
    rig.sync()
    assertEquals(100_000L, count("remote_asset"))
    timed("50,000 revoked") { assertTrue(rig.sync() is SyncResult.Complete) }
    assertEquals(50_000L, count("remote_asset"))
    assertEquals(100L, count("library"))
  }

  private fun library(i: Int) = line("LibraryV1", data("id" to uuid(9, i), "name" to "$i", "ownerId" to peer, "createdAt" to NOON, "updatedAt" to NOON), "LibraryV1|$i")

  private fun linked(i: Int) = line("SharedSpaceLibraryV1", data("spaceId" to id("space"), "libraryId" to uuid(9, i), "createdAt" to NOON), "SharedSpaceLibraryV1|$i")

  /** What holds the writer for ten seconds when it is one statement: here others get in between (database spike). */
  @Test
  fun `a reset that brings nothing back lets writers in while it clears`() = scene(
    (0 until 100_000).asSequence().map { asset("AssetV2", it, viewer) } + end,
    sequenceOf(line("SyncResetV1", JsonObject(emptyMap()), "SyncResetV1|0")),
    end,
  ) {
    rig.sync()
    // How much of it is done in one go, with nobody else let in: what there is to do is the same on any machine.
    val left = ArrayList<Long>()
    at = { step ->
      if (step == "swept") {
        rig.db.write { execute("UPDATE device_state SET zone = ?1", "zone ${left.size}") }
        left += count("remote_asset")
      }
    }
    timed("100,000 swept") { assertTrue(rig.sync() is SyncResult.Complete) }
    assertEquals(0L, count("remote_asset"))
    val steps = (listOf(100_000L) + left).zipWithNext { before, after -> before - after }
    println("[scale] ${left.size} other writes meanwhile, the most removed between two of them is ${steps.max()}")
    assertTrue("$steps", steps.max() <= 2_000)
  }
}
