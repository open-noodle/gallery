package de.opennoodle.gallery.core.rest.notifications

import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.rest.Server
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.time.Instant
import java.util.UUID

/** What the app sends and reads, as the API contract fixes it. */
class NotificationServerTest {
  private val me = RemoteId.parse(UUID(3, 3).toString())!!
  private val space = RemoteId.parse(UUID(1, 1).toString())!!
  private val row = RemoteId.parse(UUID(2, 2).toString())!!

  private fun <T> with(answer: (String) -> Pair<Int, String>, block: suspend (NotificationServer, Server) -> T): T = Server(me).use { world ->
    world.answering(answer)
    val server = LiveNotificationServer { world.transport(world.sessions.state.value.let { (it as de.opennoodle.gallery.core.model.SessionState.Active).session }) }
    runBlocking { block(server, world) }
  }

  @Test
  fun `check-in says the platform and the permission and reads when it registered`() = with({ 200 to """{"registeredAt":"2026-12-14T10:00:00.000Z"}""" }) { server, world ->
    assertEquals(Instant.parse("2026-12-14T10:00:00Z").toEpochMilli(), server.checkIn(DevicePermission.Allowed))
    assertEquals(listOf("""POST /gallery/notifications/devices/check-in {"platform":"android","permission":"allowed"}"""), world.calls)
  }

  @Test
  fun `preferences are read, kinds unknown here kept, and a change sends that kind alone`() = with({ call ->
    200 to """{"kinds":[{"kind":"memory","value":"daily","allowedValues":["daily","weekly","off"],"default":"weekly"},{"kind":"storageLow","value":"on","allowedValues":["on","off"],"default":"on"}]}"""
  }) { server, world ->
    val read = server.preferences()
    assertEquals("daily", read.value(NoticeKind.Memory))
    assertEquals(listOf("memory", "storageLow"), read.kinds.map { it.kind })
    assertFalse("not listed is not on", read.isOn(NoticeKind.Cleanup))
    server.setPreference(NoticeKind.Cleanup, "on")
    assertEquals("""PATCH /gallery/notifications/preferences {"values":{"cleanup":"on"}}""", world.calls.last())
  }

  @Test
  fun `unread rows are Custom ones, and every id counts while only Gallery's are read`() = with({
    200 to """[{"id":"$row","createdAt":"2026-12-14T10:00:00.000Z","type":"Custom","title":"t","data":{"gallery":{"v":1,"kind":"cleanup","newCount":3}}},
      {"id":"${UUID(2, 3)}","createdAt":"2026-12-14T10:00:00.000Z","type":"Custom","title":"t","data":{}}]"""
  }) { server, world ->
    val unread = server.unread()
    assertEquals(listOf("GET /notifications?unread=true&type=Custom"), world.calls)
    assertEquals(2, unread.ids.size)
    assertEquals(listOf(row), unread.rows.map { it.id })
  }

  @Test
  fun `marking read is upstream's PUT with the ids and when`() = with({ 204 to "" }) { server, world ->
    server.markRead(listOf(row), Instant.parse("2026-12-14T10:00:00Z").toEpochMilli())
    assertEquals(listOf("""PUT /notifications {"ids":["$row"],"readAt":"2026-12-14T10:00:00Z"}"""), world.calls)
  }

  @Test
  fun `a space's settings are the caller's own row's, and changed through members me preferences`() = with({ call ->
    if (call.startsWith("GET")) 200 to """[{"id":"$space","name":"Family","members":[{"userId":"${UUID(7, 7)}","name":"Anna"},
      {"userId":"$me","name":"Me","notifyNewAssets":true,"notifyMutedUntil":"2026-12-21T10:00:00.000Z"}]},
      {"id":"${UUID(1, 2)}","name":"Old server","members":[]}]"""
    else 200 to "{}"
  }) { server, world ->
    val spaces = server.spaces()
    assertEquals(SpaceNotify(space, "Family", true, Instant.parse("2026-12-21T10:00:00Z").toEpochMilli()), spaces[0])
    assertEquals("absent is on", SpaceNotify(RemoteId.parse(UUID(1, 2).toString())!!, "Old server", true, null), spaces[1])
    server.setSpace(space, SpaceChange.Off)
    server.setSpace(space, SpaceChange.On)
    server.setSpace(space, SpaceChange.MuteUntil(Instant.parse("2026-12-21T10:00:00Z").toEpochMilli()))
    assertEquals(
      listOf(
        """PATCH /shared-spaces/$space/members/me/preferences {"notifyNewAssets":false}""",
        """PATCH /shared-spaces/$space/members/me/preferences {"notifyNewAssets":true,"notifyMutedUntil":null}""",
        """PATCH /shared-spaces/$space/members/me/preferences {"notifyMutedUntil":"2026-12-21T10:00:00Z"}""",
      ),
      world.calls.drop(1),
    )
  }

  @Test
  fun `a target answered 403 or 404 is gone, a server error is no answer`() {
    for ((code, there) in listOf(200 to true, 403 to false, 404 to false)) {
      with({ code to "{}" }) { server, _ -> assertEquals("$code", there, server.exists(Destination.Space(space))) }
    }
    with({ 500 to "{}" }) { server, _ ->
      try {
        server.exists(Destination.Memory(space))
        fail("a server error says nothing")
      } catch (_: AppException) {
      }
    }
    with({ 500 to "{}" }) { server, world ->
      assertTrue("cleanup is always there", server.exists(Destination.Cleanup))
      assertEquals(emptyList<String>(), world.calls)
    }
  }
}
