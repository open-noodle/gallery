import CoreAPI
import CoreModel
import Foundation
import Observation
import UITimeline

/// The photos of a list that has no page of its own to read them: a city's, those of the map in sight, a partner's.
/// Reads only while `run` does.
@MainActor @Observable
public final class ListPhotos {
  public enum State: Equatable, Sendable { case loading, ready, failed }

  public private(set) var state = State.loading
  public private(set) var index = TimelineIndex.empty
  /// A list to show. `isOther`: it is not the same list with other photos.
  @ObservationIgnored public var onIndex: (TimelineIndex, _ isOther: Bool) -> Void = { _, _ in }
  @ObservationIgnored private let source: any TimelineSource
  /// Shows what `replacing` showed until its own photos are read.
  @ObservationIgnored private var isReplacing = false

  public init(_ source: any TimelineSource) { self.source = source }

  /// The same grid with other photos, as the map's when it moves: those of the last list stay until these are read, so the grid
  /// is never empty between the two.
  public init(_ source: any TimelineSource, replacing last: ListPhotos) {
    self.source = source
    state = last.state
    index = last.index
    isReplacing = true
  }

  public var isEmpty: Bool { state == .ready && index.size == 0 }

  public func retry() { source.refresh() }

  /// Until it is cancelled.
  public func run() async {
    for await now in source.states() {
      switch now {
      case .loading:
        if isReplacing { continue }
        state = .loading
        // Somebody else's photos, if it was another account's.
        if index.size > 0 { show(.empty, isOther: true) }
      case .failed:
        isReplacing = false
        state = .failed
      case let .ready(snapshot):
        if state == .ready, snapshot === index.snapshot { continue }
        let other = isReplacing, old = other ? TimelineIndex.empty : index
        let next = await Task.detached(priority: .userInitiated) { TimelineIndex(snapshot, after: old) }.value
        if Task.isCancelled { return }
        isReplacing = false
        state = .ready
        show(next, isOther: other || old.size == 0)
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
  private let fixedPlace: String?
  private let made: (ListPhotos) -> Void
  private let open: (RowKey, CGRect, any PhotoPlaces, TimelineModel) -> Void
  private let key: AnyHashable?
  /// What it says while it has no photos: a symbol, a title and a line.
  private let empty: (symbol: String, title: String, text: String)?
  /// The bar over a selection. Nil: nothing can be selected but in the list's search.
  private let selectionBar: ((TimelineModel) -> AnyView)?
  /// Made once, whatever the page around it does.
  @State private var photos: ListPhotos?
  @State private var grid: TimelineModel?
  @Environment(GridStage.self) private var stage
  @Environment(\.layoutDirection) private var direction
  @Environment(\.strings) private var tr
  @Environment(\.scenePhase) private var phase
  @Environment(\.shellPlace) private var shellPlace
  @Environment(ShellContext.self) private var shell: ShellContext?

  /// The shell's place the page stands in.
  private var place: String { fixedPlace ?? shellPlace }

  /// `place` is the shell's place the page stands in, for the grouping row and for search, which find its grid there; nil for a
  /// page that opens in any of them, which takes the one it is in. `made` is told the list once it is read. Another
  /// `key` reads another list into the same grid (the map's, as it moves), the last photos shown until the new ones are read.
  public init(
    _ source: @escaping () -> any TimelineSource, _ pictures: GridPictures, place: String?, key: AnyHashable? = nil,
    empty: (symbol: String, title: String, text: String)? = nil, made: @escaping (ListPhotos) -> Void = { _ in },
    selectionBar: ((TimelineModel) -> AnyView)? = nil, open: @escaping (RowKey, CGRect, any PhotoPlaces, TimelineModel) -> Void
  ) {
    self.source = source
    self.key = key
    self.empty = empty
    self.selectionBar = selectionBar
    self.pictures = pictures
    fixedPlace = place
    self.made = made
    self.open = open
  }

  public var body: some View {
    ZStack {
      if let grid, let photos {
        TimelineLayers(grid, head: 8, foot: Approved.Shell.foot, overviewHead: 8, rtl: direction == .rightToLeft)
        // While searching the grid is search's, which says when nothing matches.
        if !grid.isSearching {
          switch photos.state {
          case .loading: if photos.index.size == 0 { GridSkeleton(head: 8) }
          case .failed:
            EmptyMessage(
              "exclamationmark.triangle", tr(S.timeline_failed_title), tr(S.timeline_failed_subtitle), action: (tr(S.retry), { photos.retry() })
            )
          case .ready:
            if photos.isEmpty {
              EmptyMessage(empty?.symbol ?? "photo", empty?.title ?? tr(S.nothing_here_yet), empty?.text ?? "")
                .accessibilityIdentifier("list-empty")
            }
          }
        }
        // While searching, search stands the bar above its field.
        if isSelecting, let selectionBar { selectionBar(grid) }
      }
    }
    .navigationBarBackButtonHidden(isSelecting)
    .toolbarVisibility(isSelecting ? .hidden : .automatic, for: .tabBar)
    .onChange(of: shell?.readOnly ?? false) { _, on in
      guard selectionBar != nil, let grid else { return }
      grid.selectable = !on
      if on { grid.view?.clearSelection() }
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
    .toolbar {
      // While searching, the count of the results where the name was.
      if let search = grid?.searchHeader { ToolbarItem(placement: .principal) { search(.bar(nil)) } }
      if isSelecting, let grid {
        ToolbarItem(placement: .topBarLeading) {
          Button(tr(S.deselect_all), systemImage: "xmark") { grid.view?.clearSelection() }
            .keyboardShortcut(.cancelAction).accessibilityIdentifier("clear-selection")
        }
        ToolbarItem(placement: .principal) {
          Text(tr(S.selected_count, ["count": .number(grid.selected)])).font(.headline).accessibilityAddTraits(.isHeader)
        }
        ToolbarItem(placement: .topBarTrailing) {
          Button(tr(S.all)) { grid.view?.selectAll() }.accessibilityLabel(tr(S.select_all)).accessibilityIdentifier("select-all")
        }
      }
    }
    .onChange(of: key) { replace() }
    .task(id: Running(background: phase == .background, photos: photos.map(ObjectIdentifier.init))) {
      if phase != .background { await photos?.run() }
    }
  }

  /// On a page with a bar of its own for it. While searching, search shows the count and the bar.
  private var isSelecting: Bool { selectionBar != nil && grid?.selecting == true && grid?.searchHeader == nil }

  private struct Running: Hashable {
    let background: Bool
    let photos: ObjectIdentifier?
  }

  private func replace() {
    guard let grid, let last = photos else { return }
    let next = ListPhotos(source(), replacing: last)
    next.onIndex = { [weak grid] index, isOther in grid?.update(index, fresh: isOther) }
    photos = next
    made(next)
  }

  private func make(_ photos: ListPhotos) -> TimelineModel {
    let grid = TimelineModel(pictures.thumbs, details: pictures, strings: tr, words: DateText(locale: tr.locale.locale))
    grid.selectable = selectionBar != nil && shell?.readOnly != true
    grid.update(photos.index, fresh: true)
    pictures.listen(grid) { [weak grid] in grid?.detailsChanged() }
    photos.onIndex = { [weak grid] index, isOther in grid?.update(index, fresh: isOther) }
    grid.onOpen = { [weak grid, open] key, rect in
      if let grid, let view = grid.view { open(key, rect, view, grid) }
    }
    // Made with the grid: the first selection, which makes the bar appear, would pass before its model listens.
    _ = selectionBar?(grid)
    return grid
  }
}
#endif
