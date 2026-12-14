package de.opennoodle.gallery.core.rest.notifications

import de.opennoodle.gallery.core.model.RemoteId
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId

/** Device-local minutes of the day: when notifications may come, and when a memory does. [start] == [end] is all day. */
data class DeliveryHours(val start: Int = 8 * 60, val end: Int = 21 * 60, val memory: Int = 9 * 60) {
  fun contains(minute: Int): Boolean = when {
    start == end -> true
    start < end -> minute in start until end
    else -> minute >= start || minute < end
  }
}

/**
 * One notification on the phone. [tag] says which: a space's new photos all go under one, so that a later batch updates it. [rows] are
 * every row behind it, all marked read when it is opened or dismissed. [summary] is the one that stands for many. [update]: it is
 * there already and changes without a sound.
 */
data class Notice(val tag: String, val rows: List<GalleryRow>, val update: Boolean = false, val summary: Boolean = false) {
  val kind: NoticeKind? get() = if (summary) null else rows.firstOrNull()?.kind
}

/** What a run does: [post] and [withdraw] on the phone, [posted] kept for the next one, and when to look again for what waits. */
data class Plan(val post: List<Notice>, val withdraw: List<String>, val posted: Map<String, Set<RemoteId>>, val nextAt: Long?)

/** Which rows become which notifications, and when (`specs/2026-12-14-mobile-notifications-design.md`, "Delivering (phones)"). */
object Delivery {
  const val SUMMARY = "summary"

  /** No flood after days offline: more than this many new notifications at once are one summary. */
  const val MOST = 5

  /** Rows older than this stay in the web's bell. */
  const val FRESH = 3 * 86_400_000L

  fun tagOf(row: GalleryRow): String = when (val target = row.target) {
    is NoticeTarget.SpaceAssets -> "space:${target.space}"
    is NoticeTarget.Invite -> "invite:${row.id}"
    is NoticeTarget.Memory -> "memory:${row.id}"
    is NoticeTarget.Cleanup -> "cleanup:${row.id}"
  }

  fun plan(
    unread: Unread, preferences: NoticePreferences, registeredAt: Long, now: Long, zone: ZoneId, hours: DeliveryHours, posted: Map<String, Set<RemoteId>>,
  ): Plan {
    val byId = unread.rows.associateBy { it.id }
    val withdraw = mutableListOf<String>()
    val kept = LinkedHashMap<String, Set<RemoteId>>()
    val post = mutableListOf<Notice>()
    // What is up: gone when none of its rows is unread any more, and told again, quietly, when some are.
    val changed = mutableSetOf<String>()
    for ((tag, ids) in posted) {
      val left = ids.filterTo(LinkedHashSet()) { it in unread.ids }
      if (left.isEmpty()) {
        withdraw += tag
        continue
      }
      kept[tag] = left
      if (left != ids) changed += tag
    }
    val shown = kept.values.flatten().toSet()
    var nextAt: Long? = null
    val due = LinkedHashMap<String, MutableList<GalleryRow>>()
    for (row in unread.rows) {
      if (row.id in shown || !qualifies(row, preferences, registeredAt, now)) continue
      val at = opening(if (row.kind == NoticeKind.Memory) memoryAt(row.createdAt, zone, hours) else now, zone, hours)
      if (at > now) {
        nextAt = minOf(nextAt ?: at, at)
        continue
      }
      due.getOrPut(tagOf(row)) { mutableListOf() } += row
    }
    // A space already up takes its new rows in; what stays new may be too many at once.
    for ((tag, rows) in due.entries.filter { it.key in kept && it.key != SUMMARY }) {
      kept[tag] = kept.getValue(tag) + rows.map { it.id }
      changed += tag
      due.remove(tag)
    }
    for (tag in changed) post += Notice(tag, kept.getValue(tag).mapNotNull(byId::get), update = true, summary = tag == SUMMARY)
    if (due.size > MOST) {
      val rows = due.values.flatten()
      val all = kept[SUMMARY].orEmpty() + rows.map { it.id }
      val update = SUMMARY in kept
      kept[SUMMARY] = all
      post.removeAll { it.tag == SUMMARY }
      post += Notice(SUMMARY, all.mapNotNull(byId::get), update = update, summary = true)
    } else {
      for ((tag, rows) in due) {
        kept[tag] = rows.mapTo(LinkedHashSet()) { it.id }
        post += Notice(tag, rows)
      }
    }
    return Plan(post, withdraw, kept, nextAt)
  }

  private fun qualifies(row: GalleryRow, preferences: NoticePreferences, registeredAt: Long, now: Long): Boolean =
    row.createdAt >= registeredAt && now - row.createdAt <= FRESH && (row.expiresAt == null || row.expiresAt > now) && preferences.isOn(row.kind)

  /** The memory hour of the day it came, or when it came where that was later. */
  private fun memoryAt(created: Long, zone: ZoneId, hours: DeliveryHours): Long {
    val day = Instant.ofEpochMilli(created).atZone(zone).toLocalDate()
    val at = day.atTime(LocalTime.of(hours.memory / 60, hours.memory % 60)).atZone(zone).toInstant().toEpochMilli()
    return maxOf(at, created)
  }

  /** The first moment at or after [at] within [hours]. */
  fun opening(at: Long, zone: ZoneId, hours: DeliveryHours): Long {
    val local = Instant.ofEpochMilli(at).atZone(zone)
    if (hours.contains(local.hour * 60 + local.minute)) return at
    val start = LocalTime.of(hours.start / 60, hours.start % 60)
    val today = local.toLocalDate().atTime(start).atZone(zone)
    return (if (today.toInstant().toEpochMilli() > at) today else local.toLocalDate().plusDays(1).atTime(start).atZone(zone)).toInstant().toEpochMilli()
  }
}
