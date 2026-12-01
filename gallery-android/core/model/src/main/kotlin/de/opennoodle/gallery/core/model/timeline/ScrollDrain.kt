package de.opennoodle.gallery.core.model.timeline

import java.time.LocalDate

/*
 * What the timeline does each frame with a pending "view in timeline" scroll request. Same decisions as the Flutter app's
 * `scroll_drain.dart`, which `fixtures/scroll_drain` records and the Kotlin tests replay. Pure: the caller owns frames,
 * attempt counting and the scroll itself.
 */

enum class ScrollDrainAction {
  /** No request, or one addressed to another timeline (it survives for that one). */
  Idle,

  /** Segments loaded, scroll view laid out, a segment matches: scroll and consume the request. */
  Scroll,

  /** Not ready yet: try again next frame. */
  Retry,

  /** The attempt budget is spent: consume the request so a stale one cannot leak into a later timeline. */
  GiveUp,

  /** Overview cards have no tile for the photo: switch the grouping to day and keep retrying. */
  SwitchToDayGrouping,
}

/**
 * [pendingSpaceId] is the space the request names (null for the personal timeline), [timelineSpaceId] the space this
 * timeline shows. A Space timeline sits over the main one, which stays mounted on the same request, so an unscoped drain
 * would let the wrong one consume it.
 */
fun decideScrollDrain(
  hasPending: Boolean,
  segmentsLoaded: Boolean,
  laidOut: Boolean,
  segmentMatched: Boolean,
  isOverviewTimeline: Boolean,
  attempts: Int,
  maxAttempts: Int,
  pendingSpaceId: String? = null,
  timelineSpaceId: String? = null,
): ScrollDrainAction {
  if (!hasPending || pendingSpaceId != timelineSpaceId) return ScrollDrainAction.Idle
  // Scroll comes before the budget so a request that is ready on the last frame still lands. An overview timeline
  // never scrolls: it would stop on a year or month card.
  if (segmentsLoaded && laidOut && segmentMatched && !isOverviewTimeline) return ScrollDrainAction.Scroll
  // The budget comes before the switch, so a grouping write that never lands cannot spin forever.
  if (attempts >= maxAttempts) return ScrollDrainAction.GiveUp
  if (isOverviewTimeline) return ScrollDrainAction.SwitchToDayGrouping
  return ScrollDrainAction.Retry
}

/**
 * The segment to scroll to for [target]: the first on the same day, else the first in the same month (buckets are
 * monthly, dated the first). Null entries are segments that are not time buckets.
 */
fun findMatchingSegmentIndex(segmentDates: List<LocalDate?>, target: LocalDate): Int? {
  val day = segmentDates.indexOfFirst { it != null && it.year == target.year && it.monthValue == target.monthValue && it.dayOfMonth == target.dayOfMonth }
  if (day >= 0) return day
  val month = segmentDates.indexOfFirst { it != null && it.year == target.year && it.monthValue == target.monthValue }
  return if (month >= 0) month else null
}

enum class SegmentKind { Fixed, Overview }

/** True when the segments that were built are year or month cards. Read from them, not from the grouping setting. */
fun segmentsAreOverview(segments: List<SegmentKind>?): Boolean = segments != null && segments.any { it == SegmentKind.Overview }

/** A loaded value that may still be refreshing. [value] stays the previous one while [isLoading]; null before the first. */
class StreamState<out T>(val value: T?, val isLoading: Boolean)

/**
 * The segments a drain may act on. A refreshing stream still holds the previous segments, and scrolling those moves the
 * timeline being left behind, so a refresh counts as not loaded yet.
 */
fun <T> drainableSegments(state: StreamState<T>): T? = if (state.isLoading) null else state.value

enum class ScrollResolveOutcome {
  Proceed,

  /** A newer request replaced the target while the lookup ran. */
  AbandonStale,

  /** The timeline went away while the lookup ran; touching its controller would throw. */
  AbandonUnmounted,
}

/** Whether a resolved target is still safe to act on. Unmounting beats staleness. */
fun decideScrollResolve(stillMounted: Boolean, stillHasClients: Boolean, targetUnchanged: Boolean): ScrollResolveOutcome = when {
  !stillMounted || !stillHasClients -> ScrollResolveOutcome.AbandonUnmounted
  !targetUnchanged -> ScrollResolveOutcome.AbandonStale
  else -> ScrollResolveOutcome.Proceed
}
