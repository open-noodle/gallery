import CoreAPI
import CoreModel
import Foundation
import Synchronization

/// A task that ends with its owner, whatever actor the owner is on.
final class Following: Sendable {
  private let task = Mutex<Task<Void, Never>?>(nil)
  func set(_ next: Task<Void, Never>) { task.withLock { $0 = next } }
  deinit { task.withLock { $0?.cancel() } }
}

#if canImport(UIKit)
import GalleryStrings
import SwiftUI
import UIDesign
import UIMotion
import UITimeline

/// What the app gives the folder: its list and pictures for each opening, and the selection's bar.
@MainActor public struct LockedHooks {
  /// A photo was tapped: the viewer opens over the grid, as a locked one (15.8).
  public var open: (RowKey, CGRect, TimelineModel) -> Void = { _, _, _ in }
  public var selectionBar: (TimelineModel) -> AnyView = { _ in AnyView(EmptyView()) }
  /// The folder closed: whatever else of it the app holds goes too.
  public var closed: () -> Void = {}
  /// The folder opened with this grid: what selects in it follows it from the first tap.
  public var opened: (TimelineModel) -> Void = { _ in }
  public init() {}
}

/// The locked folder of one account (30). Its photos and their pictures exist from an opening to the next closing.
@MainActor @Observable
public final class LockedFeature {
  public let model: LockedModel
  public let cover = LockedCover()
  public private(set) var photos: LockedPhotos?
  @ObservationIgnored public var hooks = LockedHooks()
  @ObservationIgnored private let make: @MainActor () -> LockedPhotos
  @ObservationIgnored private let folder: any LockedFolderPort
  @ObservationIgnored private let following = Following()

  /// `photos` makes what an opening shows, each time anew.
  public init(_ model: LockedModel, folder: any LockedFolderPort, photos: @escaping @MainActor () -> LockedPhotos) {
    self.model = model
    self.folder = folder
    make = photos
    model.onPresence = { [weak self] _ in self?.updateCover() }
    following.set(Task { @MainActor [weak self, isOpen = folder.isOpen] in
      for await open in isOpen.values() { self?.opened(open) }
    })
  }

  private func opened(_ open: Bool) {
    if open, photos == nil {
      let made = make()
      photos = made
      hooks.opened(made.grid)
    } else if !open, let photos {
      photos.close()
      self.photos = nil
      hooks.closed()
    }
    updateCover()
  }

  private func updateCover() { cover.isWanted = LockedModel.covers(isOpen: folder.isOpen.value, pageShown: model.isOnScreen) }
}

/// The folder's page in the shell: the question, then its photos.
public struct LockedFolderPage: View {
  private let feature: LockedFeature

  public init(_ feature: LockedFeature) { self.feature = feature }

  public var body: some View {
    LockedPage(feature.model) {
      if let photos = feature.photos { LockedFolderView(feature: feature, photos: photos) }
    }
  }
}

private struct LockedFolderView: View {
  let feature: LockedFeature
  let photos: LockedPhotos
  @Environment(GridStage.self) private var stage
  @Environment(\.shellPlace) private var place
  @Environment(\.layoutDirection) private var direction
  @Environment(\.strings) private var tr

  private var grid: TimelineModel { photos.grid }

  var body: some View {
    GeometryReader { geo in
      ZStack(alignment: .top) {
        TimelineLayers(
          grid, head: geo.safeAreaInsets.top + 10, foot: geo.safeAreaInsets.bottom + Approved.Shell.foot,
          overviewHead: geo.safeAreaInsets.top + 12, rtl: direction == .rightToLeft
        )
        states
        if grid.selecting { feature.hooks.selectionBar(grid) }
      }
    }
    .navigationTitle(grid.selecting ? tr(S.selected_count, ["count": .number(grid.selected)]) : tr(S.locked_folder))
    .navigationBarBackButtonHidden(grid.selecting)
    .toolbar {
      if grid.selecting {
        ToolbarItem(placement: .topBarLeading) {
          Button(tr(S.deselect_all), systemImage: "xmark") { grid.view?.clearSelection() }.keyboardShortcut(.cancelAction)
        }
        ToolbarItem(placement: .topBarTrailing) { Button(tr(S.all)) { grid.view?.selectAll() }.accessibilityLabel(tr(S.select_all)) }
      } else {
        ToolbarItem(placement: .topBarTrailing) { LockedFolderMenu(feature.model) }
      }
    }
    .toolbarVisibility(grid.selecting ? .hidden : .automatic, for: .tabBar)
    .onAppear {
      grid.onOpen = { [weak feature, weak grid] key, rect in
        if let feature, let grid { feature.hooks.open(key, rect, grid) }
      }
      stage.appear(grid, in: place)
    }
    .onDisappear { stage.disappear(grid, in: place) }
    .task { await photos.run() }
  }

  @ViewBuilder private var states: some View {
    switch photos.state {
    case .loading: if grid.index.size == 0 { GridSkeleton(head: 8) }
    case .failed:
      EmptyMessage(
        "exclamationmark.triangle", tr(S.timeline_failed_title), tr(S.timeline_failed_subtitle), action: (tr(S.retry), { photos.retry() })
      )
    case .ready:
      if photos.isEmpty {
        EmptyMessage("lock", tr(S.nothing_here_yet), tr(S.no_locked_photos_message)).accessibilityIdentifier("locked-empty")
      }
    }
  }
}
#endif
