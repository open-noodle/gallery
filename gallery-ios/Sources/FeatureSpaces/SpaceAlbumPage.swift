#if canImport(UIKit)
import CoreAPI
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign
import UIMotion
import UITimeline

/// One album of a space, as it is while its page is open: its model, and where its grid stands.
@MainActor @Observable
public final class SpaceAlbumScene {
  public let model: SpaceAlbumPageModel
  public let grid: TimelineModel

  init(_ space: RemoteId, album: RemoteId, _ spaces: SpacesFeature) {
    model = SpaceAlbumPageModel(space, album: album, spaces.ports)
    let words = DateText(locale: spaces.strings.locale.locale)
    grid = TimelineModel(spaces.pictures.thumbs, details: spaces.pictures.tileDetails, strings: spaces.strings, words: words)
    let settings = spaces.ports.settings.value
    grid.headings = settings.dayHeadings
    // Every photo of it is in the space already.
    grid.badgeRules = BadgeRules(notBackedUp: settings.storageIndicator, spaces: false)
    if let density = TimelineModel.openingDensity(kept: settings.density) { grid.restore(.init(place: nil, density: density, mode: .all)) }
    spaces.pictures.listen(self) { [weak grid] in grid?.detailsChanged() }
    model.onIndex = { [weak grid] index, isOther in grid?.update(index, fresh: isOther) }
  }

  public var chosen: Set<RowKey> { grid.view?.chosen ?? [] }
  public func clearSelection() { grid.view?.clearSelection() }
}

/// An album of a space: its photos, adding and removing them, whether it shows in the space's photos, unlinking it.
public struct SpaceAlbumPage: View {
  private let spaces: SpacesFeature
  private let space: RemoteId
  private let album: RemoteId
  @State private var scene: SpaceAlbumScene?

  public init(_ spaces: SpacesFeature, space: RemoteId, album: RemoteId) {
    self.spaces = spaces
    self.space = space
    self.album = album
  }

  public var body: some View {
    ZStack {
      Color(.systemBackground).ignoresSafeArea()
      if let scene { SpaceAlbumContentView(spaces: spaces, scene: scene) }
    }
    .onAppear { if scene == nil { scene = SpaceAlbumScene(space, album: album, spaces) } }
  }
}

private struct SpaceAlbumContentView: View {
  let spaces: SpacesFeature
  let scene: SpaceAlbumScene
  @State private var picking = false
  @State private var unlinking = false
  @State private var closing = CloseWhenGone()
  @Environment(ShellContext.self) private var shell
  @Environment(GridStage.self) private var stage
  @Environment(\.shellPlace) private var place
  @Environment(\.dismiss) private var dismiss
  @Environment(\.horizontalSizeClass) private var width
  @Environment(\.layoutDirection) private var direction
  @Environment(\.strings) private var tr
  @Environment(\.scenePhase) private var phase

  private var model: SpaceAlbumPageModel { scene.model }
  private var grid: TimelineModel { scene.grid }

  var body: some View {
    GeometryReader { geo in
      ZStack(alignment: .top) {
        TimelineLayers(
          grid, head: geo.safeAreaInsets.top + 10, foot: geo.safeAreaInsets.bottom + Approved.Shell.foot + (width == .regular ? GroupingPill.height : 0),
          overviewHead: geo.safeAreaInsets.top + 12, rtl: direction == .rightToLeft
        )
        // While searching the grid is search's, which says when nothing matches.
        if !grid.isSearching { states }
        GroupingPill(grid)
        // While searching, search stands the shared selection bar above its field.
        if grid.selecting, grid.searchHeader == nil {
          if let bar = spaces.hooks.albumSelectionBar { bar(scene) }
        }
      }
    }
    .navigationTitle(title)
    .inlineTitle()
    .navigationBarBackButtonHidden(grid.selecting)
    .toolbar { items }
    .toolbarVisibility(grid.selecting ? .hidden : .automatic, for: .tabBar)
    .fullScreenCover(isPresented: $picking) {
      SpacePhotoPicker(spaces, checksSpaceRules: false, locked: { await model.lockedRows() }) { photos in add(photos) }
    }
    .confirmationDialog(tr(S.space_album_unlink_from_space), isPresented: $unlinking, titleVisibility: .visible) {
      Button(tr(S.space_album_unlink_action), role: .destructive) { unlink() }
      Button(tr(S.cancel), role: .cancel) {}
    } message: {
      Text(tr(S.space_album_unlink_confirmation))
    }
    .onAppear {
      prepare()
      stage.appear(grid, in: place)
      if closing.appeared() { dismiss() }
    }
    .onDisappear {
      closing.disappeared()
      stage.disappear(grid, in: place)
    }
    .onChange(of: shell.readOnly, initial: true) { _, on in
      grid.selectable = !on
      if on { grid.view?.clearSelection() }
    }
    .onChange(of: model.isGone) { _, gone in if gone, closing.gone() { dismiss() } }
    .task(id: phase == .background) { if phase != .background { await model.run() } }
  }

  private var title: String {
    if grid.selecting { return tr(S.selected_count, ["count": .number(grid.selected)]) }
    return model.current?.name ?? ""
  }

  /// "12 photos · in Family".
  private var underTitle: String {
    guard !grid.selecting, let space = model.spaceValue else { return "" }
    return [tr(S.space_album_photo_count, ["count": .number(model.count)]), tr(S.space_album_in_space, ["space": .text(space.name)])].joined(separator: " · ")
  }

  @ToolbarContentBuilder private var items: some ToolbarContent {
    if let search = grid.searchHeader, !grid.selecting {
      // While searching, the count of the results under the name.
      ToolbarItem(placement: .principal) { search(.bar(title)) }
    } else if !underTitle.isEmpty {
      ToolbarItem(placement: .principal) {
        VStack(spacing: 0) {
          Text(title).font(.headline).lineLimit(1)
          Text(underTitle).font(.footnote).foregroundStyle(.secondary).lineLimit(1)
        }
        .dynamicTypeSize(...DynamicTypeSize.accessibility1)
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(.isHeader)
      }
    }
    if grid.selecting {
      ToolbarItem(placement: .topBarLeading) {
        Button(tr(S.deselect_all), systemImage: "xmark") { grid.view?.clearSelection() }.keyboardShortcut(.cancelAction)
      }
      ToolbarItem(placement: .topBarTrailing) { Button(tr(S.all)) { grid.view?.selectAll() }.accessibilityLabel(tr(S.select_all)) }
    } else if !shell.readOnly {
      if model.access(.addPhotos) != .hidden {
        ToolbarItem(placement: .topBarTrailing) {
          Button(tr(S.add_photos), systemImage: "photo.badge.plus") { picking = true }
            .disabled(model.access(.addPhotos) == .offline || model.isBusy)
            .accessibilityHint(model.access(.addPhotos) == .offline ? tr(S.sharing_changes_need_server) : "")
            .accessibilityIdentifier("space-album-add")
        }
      }
      if model.access(.showInSpace) != .hidden || model.access(.showInMyTimeline) != .hidden || model.access(.unlink) != .hidden
        || shareAlbumLink != nil && model.access(.shareLink) != .hidden {
        ToolbarItem(placement: .topBarTrailing) { menu }
      }
    }
  }

  /// The kebab (`space_album_kebab.widget.dart`), each item with its own gate: the album's owner may unlink without being an editor.
  private var menu: some View {
    Menu {
      button(.showInSpace, model.showsInSpace ? S.space_albums_hide_from_space_photos : S.spaces_linked_albums_show_in_timeline,
             model.showsInSpace ? "eye.slash" : "eye") { toggle() }
      button(
        .showInMyTimeline, model.isHiddenFromMyTimeline ? S.space_albums_show_in_my_timeline : S.space_albums_hide_from_my_timeline,
        model.isHiddenFromMyTimeline ? "calendar" : "calendar.badge.minus"
      ) { toggleMine() }
      if let share = shareAlbumLink {
        button(.shareLink, S.create_shared_link, "link") { share(model.space, model.album, model.spaceValue?.role) }
      }
      button(.unlink, S.space_album_unlink_from_space, "personalhotspot.slash", .destructive) { unlinking = true }
    } label: {
      Label(tr(S.options), systemImage: "ellipsis")
    }
    .disabled(model.current == nil)
    .accessibilityIdentifier("space-album-menu")
  }

  private var shareAlbumLink: ((RemoteId, RemoteId, SpaceRole?) -> Void)? { spaces.hooks.shareAlbumLink }

  @ViewBuilder private func button(
    _ operation: SpaceAlbumOperation, _ title: StringKey, _ symbol: String, _ role: ButtonRole? = nil, _ run: @escaping () -> Void
  ) -> some View {
    let access = model.access(operation)
    if access != .hidden {
      Button(tr(title), systemImage: symbol, role: role, action: run)
        .disabled(access == .offline || model.isBusy)
        .accessibilityHint(access == .offline ? tr(S.sharing_changes_need_server) : "")
    }
  }

  @ViewBuilder private var states: some View {
    switch model.content {
    case .photos, .gone, .arriving: EmptyView()
    case .loading: GridSkeleton(head: Approved.Shell.head, level: grid.level).transition(.opacity)
    case .failed:
      EmptyMessage("exclamationmark.triangle", tr(S.timeline_failed_title), tr(S.timeline_failed_subtitle), action: (tr(S.retry), { model.retry() }))
        .padding(.top, 60)
    case .empty:
      // Who cannot add is not asked to (`space_album_empty_state.widget.dart`).
      let canAdd = model.access(.addPhotos) == .allowed && !shell.readOnly
      EmptyMessage(
        "photo.on.rectangle.angled", tr(S.space_album_empty_title), tr(canAdd ? S.space_album_empty_subtitle : S.space_album_empty_subtitle_viewer),
        action: canAdd ? (tr(S.space_album_add_photos), { picking = true }) : nil
      )
      .padding(.top, 60)
      .accessibilityIdentifier("space-album-empty")
    }
  }

  private func prepare() {
    grid.onOpen = { [spaces, scene] key, rect in if let view = scene.grid.view { spaces.hooks.open(key, rect, view, scene.model.space) } }
    grid.onVanished = { [spaces] gone in spaces.hooks.vanished(gone) }
  }

  private func toggle() {
    let showing = !model.showsInSpace
    Task {
      let error = await model.toggleShown()
      if error != nil { Haptics.shared.play(.reject) }
      if let key = SpaceAlbumWords.key(.toggle, SpaceAlbumResult(error: error), shown: showing) { shell.say(tr(key)) }
    }
  }

  private func toggleMine() {
    let showing = model.isHiddenFromMyTimeline
    Task {
      let error = await model.toggleMine()
      if error != nil { Haptics.shared.play(.reject) }
      if let key = SpaceAlbumWords.key(.toggle, SpaceAlbumResult(error: error), shown: showing) { shell.say(tr(key)) }
    }
  }

  /// The page closes when the server has done it, and stays when it has not.
  private func unlink() {
    Task {
      let error = await model.unlink()
      if error != nil { Haptics.shared.play(.reject) }
      if let key = SpaceAlbumWords.key(.unlink, SpaceAlbumResult(error: error)) { shell.say(tr(key)) }
    }
  }

  private func add(_ photos: [AssetRef]) {
    if photos.isEmpty { return }
    Task {
      let result = await model.add(photos)
      let count = result.added.count + result.uploading.count
      if result.error != nil, count == 0 {
        Haptics.shared.play(.reject)
        shell.say(tr(result.error.map { if case .offline = $0 { S.sharing_changes_need_server } else { S.space_album_add_photos_failed } } ?? S.space_album_add_photos_failed))
      } else if count > 0 {
        Haptics.shared.play(.confirm)
        shell.say(tr(S.space_album_add_photos_success, ["count": .number(count)]))
      }
    }
  }
}
#endif
