#if canImport(UIKit)
import CoreAPI
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign
import UIKit
import UIMotion
import UITimeline

/// Photos of the timeline, to be chosen from. What is there already carries a gray check. For a cover, one photo of the album.
struct PhotoPickerScreen: View {
  private let albums: AlbumsFeature
  private let chosen: ([AssetRef]) -> Void
  private let isCover: Bool
  @State private var model: PhotoPickerModel
  @State private var grid: TimelineModel
  @State private var isReading = false
  @Environment(\.dismiss) private var dismiss
  @Environment(\.layoutDirection) private var direction
  @Environment(\.strings) private var tr

  init(_ albums: AlbumsFeature, locked: @escaping () async -> Set<RowKey>, chosen: @escaping ([AssetRef]) -> Void) {
    self.albums = albums
    self.chosen = chosen
    isCover = false
    _model = State(initialValue: PhotoPickerModel(albums.ports, locked: locked))
    _grid = State(initialValue: Self.grid(albums))
  }

  /// The album's own photos, one of which becomes its cover.
  init(_ albums: AlbumsFeature, coverOf album: RemoteId, chosen: @escaping (AssetRef) -> Void) {
    self.albums = albums
    self.chosen = { if let one = $0.first { chosen(one) } }
    isCover = true
    _model = State(initialValue: PhotoPickerModel(albums.ports, scope: .album(album)) { [] })
    _grid = State(initialValue: Self.grid(albums))
  }

  private var title: String {
    if isCover { return tr(S.select_album_cover) }
    return grid.selected > 0 ? tr(S.selected_count, ["count": .number(grid.selected)]) : tr(S.select_photos)
  }

  /// A cover is one photo.
  private var canFinish: Bool { isCover ? grid.selected == 1 : grid.selected > 0 }

  private static func grid(_ albums: AlbumsFeature) -> TimelineModel {
    let words = DateText(locale: albums.strings.locale.locale)
    let grid = TimelineModel(albums.pictures.thumbs, details: albums.pictures.tileDetails, strings: albums.strings, words: words)
    grid.picking = true
    // By days, which can be taken as a whole.
    grid.headings = true
    grid.hasPeriods = false
    let settings = albums.ports.settings.value
    grid.badgeRules = BadgeRules(notBackedUp: true, spaces: settings.spaceBadges)
    if let density = TimelineModel.openingDensity(kept: settings.density) { grid.restore(.init(place: nil, density: density, mode: .all)) }
    return grid
  }

  var body: some View {
    NavigationStack {
      GeometryReader { geo in
        ZStack {
          TimelineLayers(
            grid, head: geo.safeAreaInsets.top + 8, foot: geo.safeAreaInsets.bottom + Approved.Shell.foot, rtl: direction == .rightToLeft
          )
          switch model.content {
          case .loading: GridSkeleton(head: geo.safeAreaInsets.top + 8)
          case .photos: EmptyView()
          case .empty: EmptyMessage("photo.on.rectangle.angled", tr(S.timeline_empty_title), "")
          case .failed:
            EmptyMessage(
              "exclamationmark.triangle", tr(S.timeline_failed_title), tr(S.timeline_failed_subtitle), action: (tr(S.retry), { model.retry() }))
          }
        }
      }
      .navigationTitle(title)
      .inlineTitle()
      .toolbar {
        ToolbarItem(placement: .cancellationAction) {
          Button(tr(S.cancel), systemImage: "xmark", role: .cancel) { dismiss() }.keyboardShortcut(.cancelAction)
            .accessibilityIdentifier("cancel-picking")
        }
        ToolbarItem(placement: .confirmationAction) {
          Button(tr(isCover ? S.set_cover_photo : S.add), role: .confirm, action: add).disabled(!canFinish || isReading)
            .accessibilityIdentifier(isCover ? "set-cover" : "add-photos")
        }
      }
    }
    .onAppear {
      model.onIndex = { [grid] index, isOther in grid.update(index, fresh: isOther) }
      albums.pictures.listen(grid) { [weak grid] in grid?.detailsChanged() }
    }
    .onChange(of: model.locked, initial: true) { grid.locked = model.locked }
    .task { await model.run() }
  }

  private func add() {
    let rows = grid.view?.chosen ?? []
    isReading = true
    Task {
      let photos = await model.refs(rows)
      isReading = false
      chosen(photos)
      dismiss()
    }
  }
}

/// Where photos can go: the spaces, when they are there, and the albums. Stays open when nothing was added.
public struct AddToSheet: View {
  private let albums: AlbumsFeature
  private let say: (String) -> Void
  @State private var model: AddToModel
  @State private var creating = false
  @State private var failure: String?
  @Environment(\.dismiss) private var dismiss
  @Environment(\.strings) private var tr

  public init(_ albums: AlbumsFeature, _ request: AddToRequest, say: @escaping (String) -> Void) {
    self.albums = albums
    self.say = say
    _model = State(initialValue: AddToModel(request, albums.ports))
  }

  public var body: some View {
    NavigationStack {
      List {
        if !model.status.context.isOnline { Section { Notice(tr(S.album_needs_server)) } }
        if let failure { Section { Notice(failure, .problem) } }
        if hasSpaces, let section = albums.hooks.spacesSection { section(model.request, model.query) { finish($0) } }
        Section {
          if model.query.isEmpty {
            Button(tr(S.common_create_new_album), systemImage: "plus") { creating = true }
              .disabled(!model.canAdd).accessibilityIdentifier("new-album")
          }
          if model.albums == nil, !model.hasFailed { ProgressView().frame(maxWidth: .infinity) }
          if model.hasFailed { Notice(tr(S.failed_to_load_albums), .problem) }
          ForEach(model.shown) { album in
            HStack {
              AlbumRow(albums: albums, album: album) { add(album) }
              if model.adding == album.id { ProgressView() }
            }
            .disabled(!model.canAdd)
          }
          if model.albums != nil, model.shown.isEmpty, !model.query.isEmpty { Text(tr(S.album_search_not_found)).foregroundStyle(.secondary) }
        } header: {
          if hasSpaces, albums.hooks.spacesSection != nil { Text(tr(S.albums)).textCase(nil) }
        }
      }
      .formWidth()
      .pageColor()
      .searchable(text: $model.query, prompt: tr(hasSpaces ? S.search_albums_and_spaces : S.search_albums))
      .navigationTitle(tr(hasSpaces ? S.add_to_album_or_space : S.add_to_album))
      .inlineTitle()
      .toolbar {
        ToolbarItem(placement: .cancellationAction) {
          Button(tr(S.cancel), systemImage: "xmark", role: .cancel) { dismiss() }.accessibilityIdentifier("cancel-add-to")
        }
      }
    }
    .presentationDetents([.medium, .large])
    .interactiveDismissDisabled(model.adding != nil)
    .task { await model.run() }
    .sheet(isPresented: $creating) {
      NewAlbumSheet(albums, photos: model.request.photos) { name, uploading in
        finish(uploading == 0 ? tr(S.add_to_album_bottom_sheet_added, ["album": .text(name)]) : tr(S.album_uploads_first, ["count": .number(uploading)]))
      }
    }
  }

  private var hasSpaces: Bool { albums.hooks.spacesSection != nil && model.request.picker != .albumsOnly }

  private func add(_ album: Album) {
    failure = nil
    Task {
      guard let message = await model.add(to: album) else { return }
      let text = message.text(tr, album: album.name)
      if message.isDone { finish(text) } else {
        Haptics.shared.play(.reject)
        failure = text
      }
    }
  }

  private func finish(_ text: String) {
    Haptics.shared.play(.confirm)
    say(text)
    model.request.done()
    dismiss()
  }
}

/// A new album for photos that were chosen already: only its name is asked for (`new_album_name_modal.widget.dart`).
private struct NewAlbumSheet: View {
  private let albums: AlbumsFeature
  private let made: (_ name: String, _ uploading: Int) -> Void
  @State private var model: CreateAlbumModel
  @State private var failure: String?
  @FocusState private var isNaming: Bool
  @Environment(\.dismiss) private var dismiss
  @Environment(\.strings) private var tr

  init(_ albums: AlbumsFeature, photos: [AssetRef], made: @escaping (String, Int) -> Void) {
    self.albums = albums
    self.made = made
    _model = State(initialValue: CreateAlbumModel(albums.ports, photos: photos))
  }

  var body: some View {
    NavigationStack {
      Form {
        if let failure { Notice(failure, .problem) }
        TextField(tr(S.album_name), text: $model.name).focused($isNaming).accessibilityIdentifier("album-name")
      }
      .pageColor()
      .navigationTitle(tr(S.new_album))
      .inlineTitle()
      .toolbar {
        CancelButton { dismiss() }
        ToolbarItem(placement: .confirmationAction) {
          if model.isCreating { ProgressView() } else {
            Button(tr(S.create), role: .confirm, action: create).disabled(!model.canCreate).accessibilityIdentifier("create")
          }
        }
      }
    }
    .presentationDetents([.height(220), .medium])
    .interactiveDismissDisabled(model.isCreating)
    .task { await model.run() }
    .onAppear { isNaming = true }
  }

  private func create() {
    failure = nil
    let name = model.name.trimmed, device = model.photos.filter { $0.remote == nil }.count
    Task {
      guard let result = await model.create() else { return }
      guard result.error == nil, result.notUploading == 0 else {
        Haptics.shared.play(.reject)
        failure = tr(result.error == nil ? S.add_to_album_bottom_sheet_some_local_assets : S.errors_failed_to_create_album)
        return
      }
      dismiss()
      made(name, device)
    }
  }
}

/// The picker over whatever is on screen, the viewer included: for those who have no view to hang a sheet on.
@MainActor
public final class AddToPresenter {
  private let albums: AlbumsFeature
  private let window: () -> UIWindow?
  private let say: (String) -> Void
  private let accent: () -> Accent

  public init(_ albums: AlbumsFeature, window: @escaping () -> UIWindow?, accent: @escaping () -> Accent, say: @escaping (String) -> Void) {
    self.albums = albums
    self.window = window
    self.accent = accent
    self.say = say
  }

  public func present(_ request: AddToRequest) {
    var top = window()?.rootViewController
    while let next = top?.presentedViewController, !next.isBeingDismissed { top = next }
    let sheet = AddToSheet(albums, request, say: say)
      .environment(\.strings, albums.strings).environment(\.accent, accent()).tint(accent().color)
      .environment(\.locale, albums.strings.locale.locale)
    let host = UIHostingController(rootView: sheet)
    host.modalPresentationStyle = .pageSheet
    host.sheetPresentationController?.detents = [.medium(), .large()]
    host.sheetPresentationController?.prefersGrabberVisible = true
    top?.present(host, animated: !UIAccessibility.isReduceMotionEnabled)
  }
}
#endif
