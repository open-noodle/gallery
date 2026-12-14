package de.opennoodle.gallery.core.rest.notifications

import de.opennoodle.gallery.core.model.RemoteId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.UUID

/** Which notifications a run posts, updates, holds and withdraws (`specs/2026-12-14-mobile-notifications-design.md`, "Delivering"). */
class DeliveryTest {
  private val zone = ZoneId.of("Europe/Berlin")
  private fun at(local: String) = LocalDateTime.parse(local).atZone(zone).toInstant().toEpochMilli()
  private val noon = at("2026-12-14T12:00")
  private val registered = at("2026-12-10T09:00")
  private val hours = DeliveryHours()
  private val defaults = NoticePreferences(
    listOf(
      KindPreference("spaceNewAssets", "on", listOf("on", "off"), "on"), KindPreference("spaceInvite", "on", listOf("on", "off"), "on"),
      KindPreference("memory", "weekly", listOf("daily", "weekly", "off"), "weekly"), KindPreference("cleanup", "on", listOf("on", "off"), "off"),
    ),
  )

  private var next = 0L
  private fun id() = RemoteId.parse(UUID(9, ++next).toString())!!
  private val family = RemoteId.parse(UUID(1, 1).toString())!!
  private val holidays = RemoteId.parse(UUID(1, 2).toString())!!

  private fun space(space: RemoteId = family, at: Long = noon - 60_000, count: Int = 3, actor: String = "Anna") =
    GalleryRow(id(), at, "$actor added $count photos", null, NoticeTarget.SpaceAssets(space, "Family", listOf(actor), 1, count))

  private fun invite(at: Long = noon - 60_000) = GalleryRow(id(), at, "invited", null, NoticeTarget.Invite(id(), "Book club", "Tom"))
  private fun memory(at: Long, expires: Long? = null) = GalleryRow(id(), at, "memory", expires, NoticeTarget.Memory(id(), "on_this_day", 3, 12))

  private fun plan(
    rows: List<GalleryRow>, posted: Map<String, Set<RemoteId>> = emptyMap(), now: Long = noon, preferences: NoticePreferences = defaults,
    others: Set<RemoteId> = emptySet(), hours: DeliveryHours = this.hours,
  ) = Delivery.plan(Unread(rows.map { it.id }.toSet() + others, rows), preferences, registered, now, zone, hours, posted)

  @Test
  fun `rows from before this device registered, older than three days or past their end are not posted`() {
    val before = invite(at = registered - 1)
    val old = space(holidays, at = noon - 3 * DAY - 1)
    val ended = memory(at("2026-12-14T08:00"), expires = noon - 1)
    val fresh = invite()
    val plan = plan(listOf(before, old, ended, fresh))
    assertEquals(listOf(listOf(fresh.id)), plan.post.map { notice -> notice.rows.map { it.id } })
  }

  @Test
  fun `a kind turned off is not posted`() {
    val plan = plan(listOf(space(), invite(), memory(at("2026-12-14T08:00"))), preferences = defaults.with(NoticeKind.SpaceNewAssets, "off").with(NoticeKind.Memory, "off"))
    assertEquals(listOf(NoticeKind.SpaceInvite), plan.post.map { it.kind })
  }

  @Test
  fun `a space's rows are one notification, and a later batch updates it silently`() {
    val first = space(count = 3, actor = "Anna")
    val second = space(count = 20, actor = "Tom")
    val plan = plan(listOf(first, second))
    assertEquals(1, plan.post.size)
    val notice = plan.post.single()
    assertEquals("space:$family", notice.tag)
    assertEquals(setOf(first.id, second.id), notice.rows.map { it.id }.toSet())
    assertFalse("the first time it alerts", notice.update)
    assertEquals(mapOf("space:$family" to setOf(first.id, second.id)), plan.posted)

    val third = space(count = 4, actor = "Eve")
    val later = plan(listOf(first, second, third), posted = plan.posted)
    assertEquals(listOf("space:$family"), later.post.map { it.tag })
    assertTrue("the same notification, without a sound", later.post.single().update)
    assertEquals(setOf(first.id, second.id, third.id), later.post.single().rows.map { it.id }.toSet())
  }

  @Test
  fun `what was posted is not posted again`() {
    val rows = listOf(space(), invite())
    val first = plan(rows)
    val again = plan(rows, posted = first.posted)
    assertEquals(emptyList<Notice>(), again.post)
    assertEquals(emptyList<String>(), again.withdraw)
    assertEquals(first.posted, again.posted)
  }

  @Test
  fun `more than five at once are one summary, whose rows are not posted one by one later`() {
    val rows = List(6) { invite() }
    val plan = plan(rows)
    val summary = plan.post.single()
    assertTrue(summary.summary)
    assertEquals(Delivery.SUMMARY, summary.tag)
    assertEquals(6, summary.rows.size)
    assertEquals(emptyList<Notice>(), plan(rows, posted = plan.posted).post)

    val five = List(5) { invite() }
    assertEquals("five are five", 5, plan(five).post.count { !it.summary })
  }

  @Test
  fun `a notification whose rows were all read or are gone is withdrawn, and one with some left is updated`() {
    val one = space(count = 3)
    val two = space(count = 5)
    val asked = invite()
    val first = plan(listOf(one, two, asked))
    // Read on the web: the invitation entirely, one of the space's rows.
    val later = plan(listOf(two), posted = first.posted)
    assertEquals(listOf("invite:${asked.id}"), later.withdraw)
    assertEquals(listOf("space:$family"), later.post.map { it.tag })
    assertTrue(later.post.single().update)
    assertEquals(mapOf("space:$family" to setOf(two.id)), later.posted)
  }

  @Test
  fun `a row of a kind this version does not know keeps nothing of ours up, and is not withdrawn for being unknown`() {
    val asked = invite()
    val first = plan(listOf(asked))
    val unknown = id()
    val later = plan(listOf(asked), posted = first.posted, others = setOf(unknown))
    assertEquals(emptyList<String>(), later.withdraw)
    assertEquals(emptyList<Notice>(), later.post)
  }

  @Test
  fun `outside the delivery hours new ones wait for the window, withdrawals do not`() {
    val asked = invite()
    val first = plan(listOf(asked))
    val night = at("2026-12-14T23:30")
    val fresh = invite(at = night - 60_000)
    val held = plan(listOf(fresh), posted = first.posted, now = night)
    assertEquals(emptyList<Notice>(), held.post)
    assertEquals(listOf("invite:${asked.id}"), held.withdraw)
    assertEquals(at("2026-12-15T08:00"), held.nextAt)
    assertEquals("nothing is kept of what waits", emptyMap<String, Set<RemoteId>>(), held.posted)

    val morning = plan(listOf(fresh), now = at("2026-12-15T08:01"))
    assertEquals(listOf("invite:${fresh.id}"), morning.post.map { it.tag })
    assertNull(morning.nextAt)
  }

  @Test
  fun `a memory comes at the memory hour of its day, or at once when it came later`() {
    val early = memory(at("2026-12-14T01:00"))
    val dawn = plan(listOf(early), now = at("2026-12-14T08:30"))
    assertEquals(emptyList<Notice>(), dawn.post)
    assertEquals(at("2026-12-14T09:00"), dawn.nextAt)
    assertEquals(listOf(NoticeKind.Memory), plan(listOf(early), now = at("2026-12-14T09:00")).post.map { it.kind })

    val late = memory(at("2026-12-14T11:00"))
    assertEquals(listOf(NoticeKind.Memory), plan(listOf(late)).post.map { it.kind })

    val custom = hours.copy(memory = 7 * 60)
    val before = plan(listOf(early), now = at("2026-12-14T07:30"), hours = custom)
    assertEquals("not before the window opens", at("2026-12-14T08:00"), before.nextAt)
  }

  @Test
  fun `the window may wrap midnight, and a window of no length is all day`() {
    val wrap = DeliveryHours(start = 22 * 60, end = 7 * 60)
    assertEquals(at("2026-12-14T23:00"), Delivery.opening(at("2026-12-14T23:00"), zone, wrap))
    assertEquals(at("2026-12-15T06:00"), Delivery.opening(at("2026-12-15T06:00"), zone, wrap))
    assertEquals(at("2026-12-15T22:00"), Delivery.opening(at("2026-12-15T07:00"), zone, wrap))
    val always = DeliveryHours(start = 0, end = 0)
    assertEquals(at("2026-12-15T03:00"), Delivery.opening(at("2026-12-15T03:00"), zone, always))
  }

  private companion object {
    const val DAY = 86_400_000L
  }
}
