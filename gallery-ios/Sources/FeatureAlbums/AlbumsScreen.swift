#if canImport(UIKit)
import CoreAPI
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign
import UIMotion
import UITimeline

/// The album list, as a place of the bar or a page of the Library. Its bar's items are the shell's to add.
public struct AlbumsScreen: View {
  private let albums: AlbumsFeature
  @State private var creating = false
  @State private var deleting: Album?
  @State private var made: RemoteId?
  @State private var width: CGFloat = 0
  @AppStorage("albums.density") private var density = CardDensity.medium
  @Namespace private var space
  @Environment(ShellContext.self) private var shell
  @Environment(\.strings) private var tr
  @Environment(\.scenePhase) private var phase
  private let open: (RemoteId) -> Void

  /// `open` shows an album's page: a new one's too.
  public init(_ albums: AlbumsFeature, open: @escaping (RemoteId) -> Void) {
    self.albums = albums
    self.open = open
  }

  public var body: some View {
    let model = albums.list
    content(model)
      .pageColor()
      .navigationTitle(tr(S.albums))
      // Search is the shell's field at the bottom, which drives the model's query.
      .refreshable { await model.refresh() }
      .toolbar { items(model) }
      .sheet(isPresented: $creating, onDismiss: showMade) { CreateAlbumScreen(albums) { made = $0 } }
      .confirmsDeleting($deleting) { album in delete(album, model) }
      .onAppear { ZoomOrigin.space = space }
      .task(id: phase == .background) { if phase != .background { await model.run() } }
  }

  @ToolbarContentBuilder private func items(_ model: AlbumsModel) -> some ToolbarContent {
    ToolbarItem(placement: .topBarTrailing) { AlbumsMenu(model: model, density: $density) }
    if model.canCreate != .hidden {
      ToolbarItem(placement: .topBarTrailing) {
        Button(tr(S.create_album), systemImage: "plus") { creating = true }
          .disabled(model.canCreate == .offline)
          .accessibilityHint(model.canCreate == .offline ? tr(S.album_needs_server) : "")
          .accessibilityIdentifier("create-album")
      }
    }
  }

  @ViewBuilder private func content(_ model: AlbumsModel) -> some View {
    // While searching, a list that nothing matches stays a list: where it stood comes back with ✕.
    if model.isGrid || (model.content != .albums && !(model.isSearching && model.content == .empty(.noMatch))) {
      ScrollView {
        if !model.all.isEmpty { AlbumFilterRow(model: model).padding(.horizontal, 18).padding(.vertical, 4) }
        if !model.tagChoices.isEmpty { AlbumTagRow(model: model, inset: 18).padding(.vertical, 4) }
        switch model.content {
        case .loading: Waiting()
        case .albums: grid(model)
        case .failed, .empty: EmptyAlbumsView(model: model) { creating = true }.padding(.top, 40)
        }
      }
      .scrollDismissesKeyboard(.interactively)
      .scrollsUnderHeader()
      .listSearching(model.isSearching)
      .pinchesCards($density, id: RemoteId.self)
      .onGeometryChange(for: CGFloat.self) { $0.size.width } action: { width = $0 }
    } else {
      list(model)
    }
  }

  private func grid(_ model: AlbumsModel) -> some View {
    let gap: CGFloat = density == .small ? 10 : 14
    return LazyVGrid(
      columns: Array(repeating: GridItem(.flexible(), spacing: gap, alignment: .top), count: columns), spacing: density == .small ? 14 : 20
    ) {
      ForEach(model.shown) { album in
        AlbumCard(albums: albums, album: album, space: space, density: density) { open(album.id) }
          .contextMenu { actions(album, model) }
          .accessibilityActions { actions(album, model) }
          .pinchableCard(album.id)
      }
    }
    .padding(.horizontal, 18).padding(.vertical, 8)
  }

  /// The medium size is as many as fit 150 points each, two on a phone; the large half as many, the small half as many again.
  private var columns: Int {
    let medium = max(2, Int((width - 36 + 14) / (150 + 14)))
    switch density {
    case .large: return max(1, medium / 2)
    case .medium: return medium
    case .small: return medium + max(1, medium / 2)
    }
  }

  private func list(_ model: AlbumsModel) -> some View {
    List {
      AlbumFilterRow(model: model).listRowSeparator(.hidden).listRowBackground(Color.clear)
      if !model.tagChoices.isEmpty {
        AlbumTagRow(model: model, inset: 20).listRowInsets(EdgeInsets()).listRowSeparator(.hidden).listRowBackground(Color.clear)
      }
      ForEach(model.shown) { album in
        AlbumRow(albums: albums, album: album, space: space, showsPin: true) { open(album.id) }
          .listRowBackground(Color.clear)
          .swipeActions(edge: .trailing) { actions(album, model) }
          .contextMenu { actions(album, model) }
      }
      if model.content == .empty(.noMatch) {
        EmptyAlbumsView(model: model) {}.listRowSeparator(.hidden).listRowBackground(Color.clear).padding(.top, 40)
      }
    }
    .listStyle(.plain)
    .scrollDismissesKeyboard(.interactively)
    .scrollsUnderHeader()
    .listSearching(model.isSearching)
  }

  @ViewBuilder private func actions(_ album: Album, _ model: AlbumsModel) -> some View {
    if model.access(.delete, album) != .hidden {
      Button(tr(S.delete_album), systemImage: "trash", role: .destructive) { deleting = album }
        .disabled(model.access(.delete, album) == .offline)
    }
  }

  private func delete(_ album: Album, _ model: AlbumsModel) {
    Task {
      let done = await model.delete(album)
      if !done { Haptics.shared.play(.reject) }
      shell.say(tr(done ? S.album_deleted : S.album_viewer_appbar_share_err_delete))
    }
  }

  /// After the form has gone, or the page would open under it.
  private func showMade() {
    if let made { open(made) }
    made = nil
  }
}

extension View {
  /// What is deleted is the album: its photos stay, and that is said.
  func confirmsDeleting(_ album: Binding<Album?>, _ delete: @escaping (Album) -> Void) -> some View { modifier(ConfirmDeleting(album: album, delete: delete)) }
}

private struct ConfirmDeleting: ViewModifier {
  @Binding var album: Album?
  let delete: (Album) -> Void
  @Environment(\.strings) private var tr

  func body(content: Content) -> some View {
    content.confirmationDialog(
      tr(S.delete_album), isPresented: Binding { album != nil } set: { if !$0 { album = nil } }, titleVisibility: .visible,
      presenting: album
    ) { album in
      Button(tr(S.delete_album), role: .destructive) { delete(album) }
      Button(tr(S.cancel), role: .cancel) {}
    } message: { album in
      Text(
        [
          tr(S.album_delete_confirmation, ["album": .text(album.name)]), album.isShared ? tr(S.album_delete_confirmation_description) : nil,
          tr(S.album_delete_photos_stay),
        ].compactMap { $0 }.joined(separator: " "))
    }
  }
}

/// All, shared with me, my albums.
private struct AlbumFilterRow: View {
  let model: AlbumsModel
  @Environment(\.strings) private var tr

  var body: some View {
    FilterRow(
      tr(S.filter), selection: Binding { model.filter } set: { model.filter = $0 }, values: AlbumFilter.allCases,
      identifier: "album-filter"
    ) { tr($0.label) }
  }
}

/// The user's tags that find an album, in one line. The one that is on, tapped again, is off.
private struct AlbumTagRow: View {
  let model: AlbumsModel
  let inset: CGFloat
  @Environment(\.strings) private var tr
  @Environment(\.accent) private var accent
  @Environment(\.colorScheme) private var scheme

  var body: some View {
    ScrollViewReader { reader in
      ScrollView(.horizontal, showsIndicators: false) {
        HStack(spacing: 8) {
          ForEach(model.tagChoices) { tag in
            let isOn = model.tag == tag.id
            TagChip(tag.value, isOn: isOn) { model.tag = isOn ? nil : tag.id }
              .foregroundStyle(isOn ? Color.on(rgb: accent.rgb(scheme)) : .primary)
              .accessibilityAddTraits(isOn ? .isSelected : [])
          }
        }
        .padding(.horizontal, inset)
      }
      // The one that is on is in sight: after a tap on it in an album too.
      .onChange(of: model.tag, initial: true) { _, tag in if let tag { reader.scrollTo(tag) } }
    }
    .accessibilityElement(children: .contain)
    .accessibilityLabel(tr(S.filter_albums_by_tag))
    .accessibilityIdentifier("album-tag-filter")
  }
}

private struct AlbumsMenu: View {
  let model: AlbumsModel
  @Binding var density: CardDensity
  @Environment(\.strings) private var tr

  var body: some View {
    Menu {
      Picker(tr(S.display_options), selection: Binding { model.isGrid } set: { model.showGrid($0) }) {
        Label(tr(S.cleanup_mode_grid), systemImage: "square.grid.2x2").tag(true)
        Label(tr(S.list), systemImage: "list.bullet").tag(false)
      }
      .pickerStyle(.inline)
      // What a pinch does, for whoever cannot pinch. A list has one size.
      if model.isGrid { CardDensityPicker($density) }
      Section(tr(S.sort_albums_by)) {
        ForEach(AlbumSortMode.allCases, id: \.self) { mode in
          // The one that is chosen says which way; tapped again, it turns around.
          Button {
            model.choose(mode)
          } label: {
            if mode == model.sort.mode {
              Label(tr(mode.label), systemImage: model.sort.order == .asc ? "arrow.up" : "arrow.down")
            } else {
              Text(tr(mode.label))
            }
          }
          .accessibilityAddTraits(mode == model.sort.mode ? .isSelected : [])
        }
      }
    } label: {
      Label(tr(S.display_options), systemImage: "line.3.horizontal.decrease")
    }
    .accessibilityIdentifier("album-options")
  }
}

/// What takes a moment shows nothing first, rather than two things.
struct Waiting: View {
  @State private var isLate = false

  var body: some View {
    ProgressView()
      .opacity(isLate ? 1 : 0)
      .frame(maxWidth: .infinity)
      .padding(.top, 80)
      .task {
        try? await Task.sleep(for: .seconds(Motion.slow))
        isLate = !Task.isCancelled
      }
  }
}

private struct EmptyAlbumsView: View {
  let model: AlbumsModel
  let create: () -> Void
  @Environment(\.strings) private var tr

  var body: some View {
    switch model.content {
    case .failed:
      EmptyMessage("exclamationmark.triangle", tr(S.failed_to_load_albums), tr(S.timeline_failed_subtitle)).accessibilityIdentifier("empty-failed")
    case let .empty(why):
      Group {
        switch why {
        case .arriving: EmptyMessage("rectangle.stack", tr(S.timeline_arriving_title), "")
        case .unreachable: EmptyMessage("icloud.slash", tr(S.timeline_unreachable_title), "")
        case .none:
          EmptyMessage(
            "rectangle.stack", tr(S.no_albums_yet), tr(S.no_albums_message),
            action: model.canCreate == .allowed ? (tr(S.create_album), create) : nil
          )
        case .noMatch:
          EmptyMessage(
            "magnifyingglass", tr(S.album_search_not_found), "", action: (tr(S.all_albums), { model.clearSearch() })
          )
        }
      }
      .accessibilityIdentifier("empty-\(why)")
    case .loading, .albums: EmptyView()
    }
  }
}

/// The page grows out of it.
struct AlbumCard: View {
  let albums: AlbumsFeature
  let album: Album
  let space: Namespace.ID?
  var density = CardDensity.medium
  let open: () -> Void

  var body: some View {
    let corner = density == .small ? Corner.medium : Corner.large
    Button {
      if !Fingers.several { open() }
    } label: {
      VStack(alignment: .leading, spacing: 1) {
        PhotoCover(albums.pictures.thumbs, album.cover, color: album.coverColor, density == .large ? .large : .small)
          .aspectRatio(density == .large ? 4 / 3 : 1, contentMode: .fit)
          .clipShape(.rect(cornerRadius: corner, style: .continuous))
          .overlay(alignment: .topTrailing) { if album.isPinned { PinBadge().padding(6) } }
          .zoomSource(album.id, in: space, radius: corner)
        switch density {
        case .large:
          Text(album.name).font(.title3.weight(.semibold)).lineLimit(2).multilineTextAlignment(.leading).padding(.top, 8)
          Text(albums.line(album)).font(.subheadline).foregroundStyle(.secondary).lineLimit(2).multilineTextAlignment(.leading)
        case .medium:
          Text(album.name).font(.subheadline.weight(.semibold)).lineLimit(2).multilineTextAlignment(.leading).padding(.top, 6)
          Text(albums.line(album)).font(.footnote).foregroundStyle(.secondary).lineLimit(2).multilineTextAlignment(.leading)
        case .small:
          // Three to a row: its name only; the rest is said, not drawn.
          Text(album.name).font(.caption.weight(.semibold)).lineLimit(1).padding(.top, 4)
        }
      }
      .frame(maxWidth: .infinity, alignment: .leading)
      .contentShape(.rect(cornerRadius: corner))
    }
    .buttonStyle(PressStyle())
    .accessibilityElement(children: .combine)
    // After the name, as the list's pin is.
    .accessibilityValue([density == .small ? albums.line(album) : nil, album.isPinned ? albums.strings(S.pinned_album) : nil].compactMap { $0 }.joined(separator: ", "))
    .accessibilityIdentifier("album")
  }
}

/// A pinned album's mark on its cover (`album_tile.dart`): an accent pin in a small circle of the page's colour. Its words are the
/// card's.
struct PinBadge: View {
  private let glyph: CGFloat = 14

  var body: some View {
    Image(systemName: "pin.fill")
      .font(.system(size: glyph, weight: .semibold))
      .foregroundStyle(.tint)
      .frame(width: glyph, height: glyph)
      .padding(3)
      .background(Color(.systemBackground), in: .circle)
      .shadow(color: .black.opacity(0.2), radius: 2, y: 1)
      .accessibilityHidden(true)
  }
}

extension AlbumRow {
  /// An album as UITimeline's shared row, its page growing out of the cover in `space`. `showsPin`: the album list's, where a
  /// pinned one has its pin after the name.
  init(albums: AlbumsFeature, album: Album, space: Namespace.ID? = nil, showsPin: Bool = false, open: @escaping () -> Void) {
    self.init(
      albums.pictures.thumbs, cover: album.cover, color: album.coverColor, name: album.name, line: albums.line(album),
      zoom: album.id, in: space, pinned: showsPin && album.isPinned ? albums.strings(S.pinned_album) : nil, open: open)
  }
}
#endif
