#if canImport(UIKit)
import CoreAPI
import Foundation
import UITimeline

/// Search results in a page's own grid: its selection, viewer, Years, Months and All and its scrubber work on
/// them as on its photos. The page's photos stay until the first answer is read, and come back, the latest of them, at `end`.
@MainActor public final class GridSearch {
  public let grid: TimelineModel
  /// The results shown, or on their way.
  public private(set) var results: SearchResults?
  private var running: Task<Void, Never>?
  /// The page's day headings while relevance results flow as one group.
  private var headings: Bool?
  /// What the page showed, Years or Months, before relevance put it in All; it comes back with dates.
  private var shown: TimelineMode?
  /// Where the user is, nil at the very top: kept from one answer to the next until they scroll, so a filter that shows another
  /// moment, or nothing, does not lose it.
  private var place: Stand?
  /// Where the results shown opened; nil while the page's own photos are shown.
  private var opened: Opened?
  private struct Opened { let at: Stand? }

  public init(_ grid: TimelineModel) { self.grid = grid }

  /// Where the next results are to open, and how much of them to read first. Nil: from their top.
  func near() -> SearchNear? {
    if let opened {
      let now = grid.stand
      let isUntouched = grid.index.size == 0 || (now.map { $0.isAt(opened.at) } ?? (opened.at == nil))
      if !isUntouched { place = now }
    } else {
      place = grid.stand
    }
    return place.map { SearchNear(day: $0.day, photos: grid.screenful, months: grid.mode == .all ? 1 : grid.mode == .months ? 12 : .max) }
  }

  /// Shows `source`'s results from when they are read, where `near` said; those of the source before stay until then.
  public func show(_ source: SearchTimeline) {
    running?.cancel()
    let results = SearchResults(source)
    results.onIndex = { [weak self, grid] index, isOther in
      grid.cover(index, fresh: isOther, at: isOther && source.opensNear ? self?.place : nil)
      if isOther { self?.opened = Opened(at: grid.stand) }
    }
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
    self.place = nil
    opened = nil
    grid.onReach = nil
    flows(false)
    grid.uncover(at: place)
  }

  /// Results by relevance are in no order of days: they flow as one group without day headings, the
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
