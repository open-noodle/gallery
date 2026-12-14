package de.opennoodle.gallery.core.rest.notifications

import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Session
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.UUID

/** A run and the actions of a notification, between the server and the phone. */
class NoticesTest {
  private val zone = ZoneId.of("Europe/Berlin")
  private var now = LocalDateTime.parse("2026-12-14T12:00").atZone(zone).toInstant().toEpochMilli()
  private val me = Session(AccountKey(RemoteId.parse(UUID(3, 3).toString())!!, "here"), 1)
  private var signedIn: Session? = me
  private val server = FakeNotificationServer().apply { registeredAt = now - 86_400_000 }
  private val store = MemoryNoticeStore()
  private var capable = true
  private var permission = DevicePermission.Allowed

  private val shown = LinkedHashMap<String, Notice>()
  private val events = mutableListOf<String>()
  private var wake: Long? = null
  private val poster = object : NoticePoster {
    override fun post(notice: Notice) {
      shown[notice.tag] = notice
      events += "post ${notice.tag}${if (notice.update) " quietly" else ""}"
    }

    override fun withdraw(tag: String) {
      shown.remove(tag)
      events += "withdraw $tag"
    }

    override fun withdrawAll() {
      shown.clear()
      events += "withdraw all"
    }

    override fun wakeAt(at: Long?) {
      wake = at
    }
  }

  private val notices = Notices({ signedIn }, { server }, { store }, poster, { capable }, { permission }, { DeliveryHours() }, { zone }, { now })

  private var next = 0L
  private fun id() = RemoteId.parse(UUID(9, ++next).toString())!!
  private val family = RemoteId.parse(UUID(1, 1).toString())!!

  private fun space(count: Int = 3) = GalleryRow(id(), now - 60_000, "t", null, NoticeTarget.SpaceAssets(family, "Family", listOf("Anna"), 1, count)).also { server.rows += it }
  private fun invite() = GalleryRow(id(), now - 60_000, "t", null, NoticeTarget.Invite(id(), "Book club", "Tom")).also { server.rows += it }

  @Test
  fun `a server without notifications is asked nothing`() = runBlocking {
    capable = false
    space()
    assertEquals(RunOutcome.Unsupported, notices.run())
    assertEquals(emptyList<String>(), server.calls)
    assertEquals(emptyList<String>(), events)
  }

  @Test
  fun `a run checks in, posts what is new and keeps when this device registered`() = runBlocking {
    val row = space()
    assertEquals(RunOutcome.Delivered, notices.run())
    assertEquals(listOf("check-in allowed", "preferences", "unread"), server.calls)
    assertEquals(listOf("post space:$family"), events)
    assertEquals(server.registeredAt, store.read().registeredAt)
    assertEquals(mapOf("space:$family" to setOf(row.id)), store.read().postedIds())
  }

  @Test
  fun `without permission it checks in as denied and posts nothing`() = runBlocking {
    permission = DevicePermission.Denied
    space()
    assertEquals(RunOutcome.Denied, notices.run())
    assertEquals(listOf("check-in denied"), server.calls)
    assertEquals(emptyList<String>(), events)
  }

  @Test
  fun `a server that cannot be reached posts nothing and withdraws nothing`() = runBlocking {
    space()
    notices.run()
    events.clear()
    server.away = true
    assertEquals(RunOutcome.Failed, notices.run())
    assertEquals(emptyList<String>(), events)
  }

  @Test
  fun `what was read elsewhere is withdrawn on the next run`() = runBlocking {
    val row = invite()
    notices.run()
    server.read += row.id
    notices.run()
    assertEquals(listOf("post invite:${row.id}", "withdraw invite:${row.id}"), events)
    assertEquals(emptyMap<String, Set<RemoteId>>(), store.read().postedIds())
  }

  @Test
  fun `opening marks every row behind it read, and a space that is gone is said to be`() = runBlocking {
    val one = space()
    val two = space()
    notices.run()
    assertEquals(Opening.Go(Destination.Space(family)), notices.opened("space:$family", Destination.Space(family)))
    assertEquals(setOf(one.id, two.id), server.read)
    assertTrue("$events", "withdraw space:$family" in events)

    val other = invite()
    notices.run()
    val gone = (other.target as NoticeTarget.Invite).space
    server.missing = setOf(gone)
    assertEquals(Opening.Unavailable, notices.opened("invite:${other.id}", Destination.Space(gone)))
    assertTrue(other.id in server.read)
  }

  @Test
  fun `opened offline goes where it says, and the page itself tells what is not there`() = runBlocking {
    val row = invite()
    notices.run()
    server.away = true
    val target = (row.target as NoticeTarget.Invite).space
    assertEquals(Opening.Go(Destination.Space(target)), notices.opened("invite:${row.id}", Destination.Space(target)))
    assertEquals("kept to be marked read", setOf(row.id), store.read().outboxIds())
  }

  @Test
  fun `a dismissal offline is marked read on the next run`() = runBlocking {
    val row = invite()
    notices.run()
    server.away = true
    notices.dismissed("invite:${row.id}")
    assertEquals(setOf(row.id), store.read().outboxIds())
    server.away = false
    notices.run()
    assertEquals(setOf(row.id), server.read)
    assertEquals(emptySet<RemoteId>(), store.read().outboxIds())
    assertEquals("not posted again", listOf("post invite:${row.id}", "withdraw invite:${row.id}"), events)
  }

  @Test
  fun `turn off is the space for a space's notification and the kind for the others, and mute is a week`() = runBlocking {
    val row = space()
    val asked = invite()
    notices.run()
    notices.turnOff("space:$family")
    notices.turnOff("invite:${asked.id}")
    assertEquals(
      listOf("space $family ${SpaceChange.Off}", "set spaceInvite off"),
      server.calls.filter { it.startsWith("space") || it.startsWith("set") },
    )
    assertEquals(setOf(row.id, asked.id), server.read)

    val again = space()
    notices.run()
    server.calls.clear()
    notices.mute("space:$family")
    assertEquals(listOf("space $family ${SpaceChange.MuteUntil(now + 7 * 86_400_000L)}", "read 1"), server.calls)
    assertTrue(again.id in server.read)
  }

  @Test
  fun `sign-out withdraws everything and forgets the account's ids`() = runBlocking {
    space()
    invite()
    notices.run()
    notices.dismissed(Delivery.SUMMARY)
    notices.signedOut(me.account)
    assertEquals("withdraw all", events.last())
    assertEquals(NoticeState(), store.read())
  }

  @Test
  fun `sign-out withdraws what it posted by name, which Android may not list yet`() = runBlocking {
    space()
    val row = invite()
    notices.run()
    events.clear()
    notices.signedOut(me.account)
    assertEquals(setOf("withdraw space:$family", "withdraw invite:${row.id}"), events.filter { it.startsWith("withdraw ") && it != "withdraw all" }.toSet())
  }

  @Test
  fun `nobody signed in is nothing`() = runBlocking {
    signedIn = null
    assertEquals(RunOutcome.NoSession, notices.run())
    assertEquals(emptyList<String>(), server.calls)
  }
}
