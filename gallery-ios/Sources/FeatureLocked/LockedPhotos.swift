#if canImport(UIKit)
import CoreAPI
import CoreModel
import Foundation
import GalleryImages
import GalleryStrings
import Observation
import UITimeline

/// The pictures of one opening of the folder: kept in no file, and all of them dropped when it closes (30).
@MainActor public protocol LockedPicturing: AnyObject {
  var thumbs: Thumbs { get }
  var tileDetails: (any TimelineDetails)? { get }
  func listen(_ owner: AnyObject, _ changed: @escaping () -> Void)
  /// Nothing it fetched stays.
  func drop()
}

/// What is in the folder while it is open. Made at each opening, with its own list and pictures, and closed with it.
@MainActor @Observable
public final class LockedPhotos {
  public enum State: Equatable, Sendable { case loading, ready, failed }

  public private(set) var state = State.loading
  public let grid: TimelineModel
  @ObservationIgnored private let source: any TimelineSource
  @ObservationIgnored private(set) var pictures: (any LockedPicturing)?

  public init(_ source: any TimelineSource, _ pictures: any LockedPicturing, strings: Strings, words: DateText) {
    self.source = source
    self.pictures = pictures
    grid = TimelineModel(pictures.thumbs, details: pictures.tileDetails, strings: strings, words: words)
    // Trash and locked folder: no marks, no Years and Months (spec 5).
    grid.badges = false
    grid.hasPeriods = false
    pictures.listen(self) { [weak grid] in grid?.detailsChanged() }
  }

  public var isEmpty: Bool { state == .ready && grid.index.size == 0 }

  public func retry() { source.refresh() }

  /// Until it is cancelled.
  public func run() async {
    for await now in source.states() {
      switch now {
      case .loading: state = .loading
      case .failed: state = .failed
      case let .ready(snapshot):
        if state == .ready, snapshot === grid.index.snapshot { continue }
        let old = grid.index
        let next = await Task.detached(priority: .userInitiated) { TimelineIndex(snapshot, after: old) }.value
        if Task.isCancelled { return }
        state = .ready
        grid.update(next, fresh: old.size == 0)
      }
    }
  }

  /// The folder closed: nothing of it stays on screen or in memory.
  public func close() {
    grid.view?.clearSelection()
    grid.update(.empty, fresh: true)
    pictures?.drop()
    pictures = nil
  }
}
#endif
