// What the timeline does each frame with a pending "view in timeline" scroll request. Same decisions as the Flutter app's
// `scroll_drain.dart`, which `fixtures/scroll_drain` records. Pure: the caller owns frames, attempt counting and the scroll.

public enum ScrollDrainAction: String, Sendable {
  /// No request, or one addressed to another timeline (it survives for that one).
  case idle
  /// Segments loaded, scroll view laid out, a segment matches: scroll and consume the request.
  case scroll
  /// Not ready yet: try again next frame.
  case retry
  /// The attempt budget is spent: consume the request so a stale one cannot reach a later timeline.
  case giveUp
  /// Overview cards have no tile for the photo: switch the grouping to day and keep retrying.
  case switchToDayGrouping
}

public struct ScrollDrain: Sendable {
  public var hasPending: Bool
  public var segmentsLoaded: Bool
  public var laidOut: Bool
  public var segmentMatched: Bool
  public var isOverviewTimeline: Bool
  public var attempts: Int
  public var maxAttempts: Int
  /// The space the request names; nil for the personal timeline.
  public var pendingSpaceId: String?
  /// The space this timeline shows. A space timeline sits over the main one, which stays mounted on the same request.
  public var timelineSpaceId: String?

  public init(
    hasPending: Bool, segmentsLoaded: Bool, laidOut: Bool, segmentMatched: Bool, isOverviewTimeline: Bool,
    attempts: Int, maxAttempts: Int, pendingSpaceId: String? = nil, timelineSpaceId: String? = nil
  ) {
    self.hasPending = hasPending
    self.segmentsLoaded = segmentsLoaded
    self.laidOut = laidOut
    self.segmentMatched = segmentMatched
    self.isOverviewTimeline = isOverviewTimeline
    self.attempts = attempts
    self.maxAttempts = maxAttempts
    self.pendingSpaceId = pendingSpaceId
    self.timelineSpaceId = timelineSpaceId
  }

  public var action: ScrollDrainAction {
    if !hasPending || pendingSpaceId != timelineSpaceId { return .idle }
    // Scroll comes before the budget so a request that is ready on the last frame still lands. An overview timeline
    // never scrolls: it would stop on a year or month card.
    if segmentsLoaded && laidOut && segmentMatched && !isOverviewTimeline { return .scroll }
    // The budget comes before the switch, so a grouping write that never lands cannot spin forever.
    if attempts >= maxAttempts { return .giveUp }
    return isOverviewTimeline ? .switchToDayGrouping : .retry
  }
}

/// A calendar day, without a zone.
public struct CalendarDay: Hashable, Sendable {
  public let year: Int
  public let month: Int
  public let day: Int
  public init(year: Int, month: Int, day: Int) {
    self.year = year
    self.month = month
    self.day = day
  }
}

/// The segment to scroll to: the first on the same day, else the first in the same month (buckets are monthly, dated the
/// first). Nil entries are segments that are not time buckets.
public func matchingSegment(_ dates: [CalendarDay?], target: CalendarDay) -> Int? {
  dates.firstIndex(of: target) ?? dates.firstIndex { $0?.year == target.year && $0?.month == target.month }
}

public enum SegmentKind: String, Sendable { case fixed, overview }

/// True when the segments that were built are year or month cards. Read from them, not from the grouping setting.
public func segmentsAreOverview(_ segments: [SegmentKind]?) -> Bool { segments?.contains(.overview) ?? false }

/// A loaded value that may still be refreshing. `value` stays the previous one while loading; nil before the first.
public struct StreamState<T> {
  public let value: T?
  public let isLoading: Bool
  public init(value: T?, isLoading: Bool) {
    self.value = value
    self.isLoading = isLoading
  }

  /// What a drain may act on. A refreshing stream still holds the previous segments, and scrolling those moves the
  /// timeline being left behind, so a refresh counts as not loaded yet.
  public var drainable: T? { isLoading ? nil : value }
}

public enum ScrollResolveOutcome: String, Sendable {
  case proceed
  /// A newer request replaced the target while the lookup ran.
  case abandonStale
  /// The timeline went away while the lookup ran.
  case abandonUnmounted

  /// Whether a resolved target is still safe to act on. Unmounting beats staleness.
  public init(stillMounted: Bool, stillHasClients: Bool, targetUnchanged: Bool) {
    self = !stillMounted || !stillHasClients ? .abandonUnmounted : targetUnchanged ? .proceed : .abandonStale
  }
}
