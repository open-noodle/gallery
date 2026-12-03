import CoreAPI
import CoreModel
import Foundation
import Observation
import UITimeline

/// The photos of a list that has no page of its own to read them: a city's, those of the map in sight, a partner's (24, 27).
/// Reads only while `run` does.
@MainActor @Observable
public final class ListPhotos {
  public enum State: Equatable, Sendable { case loading, ready, failed }

  public private(set) var state = State.loading
  public private(set) var index = TimelineIndex.empty
  /// A list to show. `isOther`: it is not the same list with other photos.
  @ObservationIgnored public var onIndex: (TimelineIndex, _ isOther: Bool) -> Void = { _, _ in }
  @ObservationIgnored private let source: any TimelineSource

  public init(_ source: any TimelineSource) { self.source = source }

  public var isEmpty: Bool { state == .ready && index.size == 0 }

  public func retry() { source.refresh() }

  /// Until it is cancelled.
  public func run() async {
    for await now in source.states() {
      switch now {
      case .loading:
        state = .loading
        // Somebody else's photos, if it was another account's.
        if index.size > 0 { show(.empty, isOther: true) }
      case .failed: state = .failed
      case let .ready(snapshot):
        if state == .ready, snapshot === index.snapshot { continue }
        let old = index
        let next = await Task.detached(priority: .userInitiated) { TimelineIndex(snapshot, after: old) }.value
        if Task.isCancelled { return }
        state = .ready
        show(next, isOther: old.size == 0)
      }
    }
  }

  private func show(_ next: TimelineIndex, isOther: Bool) {
    index = next
    onIndex(next, isOther)
  }
}

#if canImport(UIKit)
import GalleryStrings
import SwiftUI
import UIDesign
import UIMotion

/// Such a list as a grid under whatever the page puts above it. Its photos open as the Photos tab's do.
public struct ListPhotosGrid: View {
  private let source: () -> any TimelineSource
  private let pictures: GridPictures
  private let place: String
  private let made: (ListPhotos) -> Void
  private let open: (RowKey, CGRect, any PhotoPlaces, TimelineModel) -> Void
  /// Made once, whatever the page around it does.
  @State private var photos: ListPhotos?
  @State private var grid: TimelineModel?
  @Environment(GridStage.self) private var stage
  @Environment(\.layoutDirection) private var direction
  @Environment(\.strings) private var tr
  @Environment(\.scenePhase) private var phase

  /// `place` is the shell's place the page stands in, for the grouping row. `made` is told the list once it is read.
  public init(
    _ source: @escaping () -> any TimelineSource, _ pictures: GridPictures, place: String, made: @escaping (ListPhotos) -> Void = { _ in },
    open: @escaping (RowKey, CGRect, any PhotoPlaces, TimelineModel) -> Void
  ) {
    self.source = source
    self.pictures = pictures
    self.place = place
    self.made = made
    self.open = open
  }

  public var body: some View {
    ZStack {
      if let grid, let photos {
        TimelineLayers(grid, head: 8, foot: Approved.Shell.foot, overviewHead: 8, rtl: direction == .rightToLeft)
        switch photos.state {
        case .loading: if photos.index.size == 0 { GridSkeleton(head: 8) }
        case .failed:
          EmptyMessage(
            "exclamationmark.triangle", tr(S.timeline_failed_title), tr(S.timeline_failed_subtitle), action: (tr(S.retry), { photos.retry() })
          )
        case .ready: if photos.isEmpty { EmptyMessage("photo", tr(S.nothing_here_yet), "") }
        }
      }
    }
    .onAppear {
      let photos = photos ?? ListPhotos(source())
      let grid = grid ?? make(photos)
      self.photos = photos
      self.grid = grid
      made(photos)
      stage.appear(grid, in: place)
    }
    .onDisappear { if let grid { stage.disappear(grid, in: place) } }
    .task(id: phase == .background || photos == nil) { if phase != .background { await photos?.run() } }
  }

  private func make(_ photos: ListPhotos) -> TimelineModel {
    let grid = TimelineModel(pictures.thumbs, details: pictures, strings: tr, words: DateText(locale: tr.locale.locale))
    grid.selectable = false
    grid.update(photos.index, fresh: true)
    pictures.listen(grid) { [weak grid] in grid?.detailsChanged() }
    photos.onIndex = { [weak grid] index, isOther in grid?.update(index, fresh: isOther) }
    grid.onOpen = { [weak grid, open] key, rect in
      if let grid, let view = grid.view { open(key, rect, view, grid) }
    }
    return grid
  }
}
#endif
