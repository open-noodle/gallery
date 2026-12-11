#if canImport(UIKit)
import CoreAPI
import Foundation
import UITimeline

/// Search results in a page's own grid (search spec 6.3): its selection, viewer, Years, Months and All and its scrubber work on
/// them as on its photos. The page's photos stay until the first answer is read, and come back, the latest of them, at `end`.
@MainActor public final class GridSearch {
  public let grid: TimelineModel
  /// The results shown, or on their way.
  public private(set) var results: SearchResults?
  private var running: Task<Void, Never>?
  /// The page's day headings while relevance results flow as one group.
  private var headings: Bool?
  /// What the page showed, Years or Months, before relevance put it in All; it comes back with dates (search spec 6.3).
  private var shown: TimelineMode?

  public init(_ grid: TimelineModel) { self.grid = grid }

  /// Shows `source`'s results from when they are read; those of the source before stay until then.
  public func show(_ source: SearchTimeline) {
    running?.cancel()
    let results = SearchResults(source)
    results.onIndex = { [grid] index, isOther in grid.cover(index, fresh: isOther) }
    grid.onReach = { [weak results] in results?.reach($0) }
    self.results = results
    running = Task { await results.run() }
    flows(source.plan.sort == .relevance)
  }

  /// The page's own photos again, where they stood at `place` before the search, or from their top.
  public func end(at place: GridPlace? = nil) {
    running?.cancel()
    running = nil
    results = nil
    grid.onReach = nil
    flows(false)
    grid.uncover(at: place)
  }

  /// Results by relevance are in no order of days (search spec 6.3): they flow as one group without day headings, the
  /// scrubber says where in them rather than when, and Years and Months, which would sort them by date, give way to All until
  /// they are sorted by date again.
  private func flows(_ on: Bool) {
    if on {
      if headings == nil { headings = grid.headings }
      grid.headings = false
      grid.ranked = { [weak self] in self?.results?.answer.total }
      if grid.mode != .all, shown == nil {
        shown = grid.mode
        grid.go(.all)
      }
    } else {
      if let kept = headings {
        grid.headings = kept
        headings = nil
      }
      grid.ranked = nil
      if let before = shown {
        shown = nil
        grid.go(before)
      }
    }
  }
}
#endif
