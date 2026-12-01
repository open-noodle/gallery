package de.opennoodle.gallery.core.sync

import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.TimelineState
import de.opennoodle.gallery.core.db.DatabaseTimelines
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.testing.conformance.LONG
import de.opennoodle.gallery.testing.conformance.SyncServerModel
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockResponse
import mockwebserver3.MockResponseBody
import mockwebserver3.SocketEffect
import okio.BufferedSink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.Instant
import java.time.ZoneId
import java.util.Base64
import java.util.UUID

/** An open timeline while a first sync fills it (4.3): it keeps up without keeping a core busy. Run by `scaleTest`. */
class TimelineSyncScaleTest {
  @get:Rule val folder = TemporaryFolder()

  private val photos = 100_000
  private val start = Instant.parse("2024-01-01T00:00:00.000Z").toEpochMilli()

  private fun asset(i: Int, owner: String): String {
    val at = Instant.ofEpochMilli(start - i * 60_000L).toString().let { if (it.length == 20) it.dropLast(1) + ".000Z" else it }
    val checksum = Base64.getEncoder().encodeToString("checksum $i of 20 bytes".toByteArray().copyOf(20))
    return """{"type":"AssetV2","data":{"id":"${UUID(1, i.toLong())}","ownerId":"$owner","originalFileName":"$i.jpg","thumbhash":"1QcSHQRnh493V4dIh4eXh1h4kJUI","checksum":"$checksum","fileCreatedAt":"$at","fileModifiedAt":"$at","localDateTime":"$at","type":"IMAGE","deletedAt":null,"isFavorite":false,"visibility":"timeline","duration":null,"livePhotoVideoId":null,"stackId":null,"libraryId":null,"width":4,"height":3,"isEdited":false,"createdAt":"$at"},"ack":"AssetV2|$i"}""" + "\n"
  }

  private fun stream(owner: String) = MockResponse.Builder().addHeader("Content-Type", "application/jsonlines+json").body(object : MockResponseBody {
    override val contentLength = -1L
    override fun writeTo(sink: BufferedSink) {
      for (i in 0 until photos) sink.writeUtf8(asset(i, owner))
      sink.writeUtf8(complete())
      sink.flush()
    }
  }).onResponseEnd(SocketEffect.CloseSocket()).build()

  @Test
  fun `a first sync of 100,000 photos is shown as it comes, a few times a second at most`() = runBlocking {
    SyncServerModel().start().use { server ->
      server.syncRequestTypes = SyncRequest.entries.map { it.name }
      server.streams = SyncServerModel.Script(listOf(stream(server.userId)))
      Rig(folder.root, server.address, RemoteId.parse(server.userId)!!, steps = 500).use { rig ->
        rig.session
        val source = DatabaseTimelines(rig.scope, rig.db, rig.sessions.state, MutableStateFlow(ZoneId.of("UTC"))).open(TimelineScope.Main())!!
        val shown = mutableListOf<Pair<Long, Int>>()
        val screen = rig.scope.launch(start = CoroutineStart.UNDISPATCHED) {
          source.state.filterIsInstance<TimelineState.Ready>().collect { shown += System.nanoTime() to it.snapshot.size }
        }
        val commits = rig.db.version.value
        val from = System.nanoTime()
        assertTrue(rig.sync() is SyncResult.Complete)
        val ms = (System.nanoTime() - from) / 1_000_000
        withTimeout(LONG) { source.state.filterIsInstance<TimelineState.Ready>().first { it.snapshot.size == photos } }
        screen.cancelAndJoin()
        println("[scale] $photos photos in $ms ms, ${rig.db.version.value - commits} commits, shown ${shown.size} times: ${shown.map { it.second }}")
        assertEquals("it only grows", shown.map { it.second }.sorted(), shown.map { it.second })
        assertTrue("it is shown while it comes", shown.size >= 4)
        assertTrue("${shown.size} builds in $ms ms", shown.size <= ms / 200 + 2)
        assertTrue("fewer than there were commits", shown.size < rig.db.version.value - commits)
      }
    }
  }
}
