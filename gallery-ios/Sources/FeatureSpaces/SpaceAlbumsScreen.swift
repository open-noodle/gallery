#if canImport(UIKit)
import CoreAPI
import CoreModel
import GalleryImages
import GalleryStrings
import SwiftUI
import UIDesign
import UIMotion
import UITimeline

/// A space's albums at one level, folders above albums. A folder opens the same page one level down; an album opens
/// its page. Both go through the shell's routes.
public struct SpaceAlbumsScreen: View {
  private let spaces: SpacesFeature
  @State private var model: SpaceAlbumsModel
  @State private var naming: Naming?
  @State private var moving: Moving?
  @State private var deleting: SpaceAlbumFolder?
  @State private var unlinking: SpaceAlbum?
  @State private var linking = false
  @State private var closing = CloseWhenGone()
  @Environment(ShellContext.self) private var shell
  @Environment(\.dismiss) private var dismiss
  @Environment(\.strings) private var tr

  public init(_ spaces: SpacesFeature, space: RemoteId, folder: RemoteId? = nil) {
    self.spaces = spaces
    _model = State(initialValue: SpaceAlbumsModel(space, folder: folder, spaces.ports))
  }

  enum Naming: Identifiable {
    case newFolder, newAlbum, rename(SpaceAlbumFolder)
    var id: String { String(describing: self) }
  }

  enum Moving: Identifiable {
    case folder(SpaceAlbumFolder), album(SpaceAlbum)
    var id: String { String(describing: self) }
  }

  public var body: some View {
    content
      .navigationTitle(model.title ?? tr(S.space_albums_page_title))
      .inlineTitle()
      .toolbar { items }
      .sheet(item: $moving) { moving in FolderPicker(model: model, moving: moving) { done($0) } }
      .sheet(isPresented: $linking) { LinkAlbumsScreen(spaces, space: model.space, folder: model.folder) { linked($0) } }
      .alert(naming.map(title) ?? "", isPresented: Binding { naming != nil } set: { if !$0 { naming = nil } }, presenting: naming) { what in
        NameField(what: what) { name($0, what) }
      }
      .confirmationDialog(
        tr(S.space_album_folder_delete), isPresented: Binding { deleting != nil } set: { if !$0 { deleting = nil } }, titleVisibility: .visible,
        presenting: deleting
      ) { folder in
        Button(tr(S.delete), role: .destructive) { act(.deleteFolder) { await model.deleteFolder(folder) } }
        Button(tr(S.cancel), role: .cancel) {}
      } message: { folder in
        Text(tr(S.space_album_folder_delete_confirm, ["name": .text(folder.name)]))
      }
      .confirmationDialog(
        tr(S.space_album_unlink_from_space), isPresented: Binding { unlinking != nil } set: { if !$0 { unlinking = nil } },
        titleVisibility: .visible, presenting: unlinking
      ) { album in
        Button(tr(S.space_album_unlink_action), role: .destructive) { act(.unlink) { SpaceAlbumResult(error: await model.unlink(album)) } }
        Button(tr(S.cancel), role: .cancel) {}
      } message: { _ in
        Text(tr(S.space_album_unlink_confirmation))
      }
      .onAppear { if closing.appeared() { dismiss() } }
      .onDisappear { closing.disappeared() }
      .onChange(of: model.isGone) { _, gone in if gone, closing.gone() { dismiss() } }
      .task { await model.run() }
      // Search is the shell's field, as on every other list; what is typed looks through the whole tree.
      .onChange(of: shell.typed(on: Route.spaceAlbums(model.space, folder: model.folder)), initial: true) { model.query = $1 }
  }

  // MARK: What shows

  @ViewBuilder private var content: some View {
    switch model.shown {
    case .loading: ProgressView().frame(maxWidth: .infinity, maxHeight: .infinity)
    case .failed: EmptyMessage("exclamationmark.triangle", tr(S.spaces_linked_albums_error_load), "").accessibilityIdentifier("space-albums-failed")
    case .spaceEmpty:
      let canLink = model.access(.link) == .allowed
      EmptyMessage("rectangle.stack", tr(S.space_albums_empty), "", action: canLink ? (tr(S.space_albums_empty_editor_cta), { linking = true }) : nil)
        .accessibilityIdentifier("space-albums-empty")
    case .folderEmpty: EmptyMessage("folder", tr(S.space_album_folder_empty), "").accessibilityIdentifier("space-album-folder-empty")
    case .noMatch: EmptyMessage("magnifyingglass", tr(S.space_albums_no_match, ["query": .text(model.query)]), "").accessibilityIdentifier("space-albums-no-match")
    case .level, .hits: grid
    }
  }

  private var grid: some View {
    ScrollView {
      VStack(alignment: .leading, spacing: 12) {
        Text(model.countLine(tr)).font(.footnote).foregroundStyle(.secondary).accessibilityIdentifier("space-albums-count")
        LazyVGrid(columns: [GridItem(.adaptive(minimum: 150), spacing: 12, alignment: .top)], spacing: 16) {
          if model.shown == .hits {
            ForEach(model.hits, id: \.album.id) { hit in card(hit.album, path: hit.path) }
          } else {
            let level = model.level, summaries = model.summaries
            ForEach(level.folders) { folder in folderCard(folder, summaries[folder.id]) }
            ForEach(level.albums) { album in card(album, path: []) }
          }
        }
      }
      .padding(16)
    }
  }

  private func folderCard(_ folder: SpaceAlbumFolder, _ summary: (count: Int, covers: [SpaceAlbum])?) -> some View {
    NavigationLink(value: Route.spaceAlbums(model.space, folder: folder.id)) {
      VStack(alignment: .leading, spacing: 4) {
        Mosaic(thumbs: spaces.pictures.thumbs, covers: summary?.covers ?? [])
        Label(folder.name, systemImage: "folder").font(.subheadline.weight(.semibold)).lineLimit(2)
        Text(tr(S.space_album_folder_albums_count, ["count": .number(summary?.count ?? 0)])).font(.caption).foregroundStyle(.secondary)
      }
    }
    .buttonStyle(PressStyle())
    .disabled(model.busy.contains(folder.id))
    .contextMenu { folderMenu(folder) }
    .accessibilityElement(children: .combine)
    .accessibilityActions { folderMenu(folder) }
    .accessibilityIdentifier("space-album-folder")
  }

  @ViewBuilder private func folderMenu(_ folder: SpaceAlbumFolder) -> some View {
    let access = model.access(.manageFolders)
    if access != .hidden {
      Group {
        Button(tr(S.space_album_folder_rename), systemImage: "pencil") { naming = .rename(folder) }
        Button(tr(S.space_album_folder_move), systemImage: "folder") { moving = .folder(folder) }
        Button(tr(S.space_album_folder_delete), systemImage: "trash", role: .destructive) { deleting = folder }
      }
      .disabled(access == .offline)
    }
  }

  private func card(_ album: SpaceAlbum, path: [String]) -> some View {
    // Out of the space's photos or out of the viewer's own timeline, as Android marks it.
    let inSpace = model.showsInSpace(album), shown = inSpace && !model.isHiddenFromMyTimeline(album)
    return NavigationLink(value: Route.spaceAlbum(model.space, album: album.id)) {
      VStack(alignment: .leading, spacing: 3) {
        PhotoCover(spaces.pictures.thumbs, album.cover, color: album.coverColor)
          .aspectRatio(1, contentMode: .fit)
          .clipShape(.rect(cornerRadius: Corner.medium, style: .continuous))
          .opacity(shown ? 1 : 0.6)
          .overlay { if !shown { Image(systemName: "eye.slash").font(.title3.weight(.semibold)).foregroundStyle(.white) } }
        Text(album.name).font(.subheadline.weight(.semibold)).lineLimit(2)
        Text(shown ? tr(S.space_album_photo_count, ["count": .number(album.photos)])
          : "\(tr(S.space_album_photo_count, ["count": .number(album.photos)])) · \(tr(S.space_albums_hidden))")
          .font(.caption).foregroundStyle(.secondary).lineLimit(1)
        if !path.isEmpty { Text(path.joined(separator: " › ")).font(.caption).foregroundStyle(.secondary).lineLimit(1) }
      }
    }
    .buttonStyle(PressStyle())
    .disabled(model.busy.contains(album.id))
    .contextMenu { albumMenu(album) }
    .accessibilityElement(children: .combine)
    .accessibilityValue(shown ? "" : tr(inSpace ? S.space_albums_hidden_from_timeline : S.space_albums_hidden_from_space_photos))
    .accessibilityActions { albumMenu(album) }
    .accessibilityIdentifier("space-album")
  }

  @ViewBuilder private func albumMenu(_ album: SpaceAlbum) -> some View {
    let shown = model.showsInSpace(album)
    item(model.access(.showInSpace, album), shown ? S.space_albums_hide_from_space_photos : S.spaces_linked_albums_show_in_timeline, shown ? "eye.slash" : "eye") {
      act(.toggle, shown: !shown) { SpaceAlbumResult(error: await model.toggleShown(album)) }
    }
    let hidden = model.isHiddenFromMyTimeline(album)
    item(
      model.access(.showInMyTimeline, album), hidden ? S.space_albums_show_in_my_timeline : S.space_albums_hide_from_my_timeline,
      hidden ? "calendar" : "calendar.badge.minus"
    ) {
      act(.toggle, shown: hidden) { SpaceAlbumResult(error: await model.toggleMine(album)) }
    }
    item(model.access(.moveAlbum, album), S.space_album_folder_move, "folder") { moving = .album(album) }
    item(model.access(.unlink, album), S.space_album_unlink_from_space, "personalhotspot.slash", .destructive) { unlinking = album }
  }

  @ViewBuilder private func item(_ access: AlbumAccess, _ title: StringKey, _ symbol: String, _ role: ButtonRole? = nil, _ run: @escaping () -> Void) -> some View {
    if access != .hidden {
      Button(tr(title), systemImage: symbol, role: role, action: run).disabled(access == .offline)
    }
  }

  @ToolbarContentBuilder private var items: some ToolbarContent {
    ToolbarItem(placement: .topBarTrailing) { SortMenu(model: model) }
    let folders = model.access(.manageFolders), create = model.access(.createAlbum), link = model.access(.link)
    if folders != .hidden || create != .hidden || link != .hidden, !shell.readOnly {
      ToolbarItem(placement: .topBarTrailing) {
        Menu {
          item(folders, S.space_album_folder_new, "folder.badge.plus") { naming = .newFolder }
          item(create, S.space_album_new, "rectangle.stack.badge.plus") { naming = .newAlbum }
          item(link, S.spaces_linked_albums_link_album, "link.badge.plus") { linking = true }
          if [folders, create, link].contains(.offline) { Text(tr(S.sharing_changes_need_server)) }
        } label: {
          Label(tr(S.add), systemImage: "plus")
        }
        .disabled(model.isBusy)
        .accessibilityIdentifier("space-albums-add")
      }
    }
  }

  // MARK: What is done

  private func title(_ what: Naming) -> String {
    switch what {
    case .newFolder: tr(S.space_album_folder_new)
    case .newAlbum: tr(S.space_album_new)
    case .rename: tr(S.space_album_folder_rename)
    }
  }

  private func name(_ typed: String, _ what: Naming) {
    switch what {
    case .newFolder: act(.createFolder) { await model.createFolder(typed) }
    case .newAlbum: act(.createAlbum) { await model.createAlbum(typed) }
    case let .rename(folder): act(.renameFolder) { await model.renameFolder(folder, to: typed) }
    }
  }

  private func done(_ destination: (Moving, RemoteId?)) {
    switch destination.0 {
    case let .folder(folder): act(.moveFolder) { await model.moveFolder(folder, to: destination.1) }
    case let .album(album): act(.moveAlbum) { await model.moveAlbum(album, to: destination.1) }
    }
  }

  private func linked(_ albums: [RemoteId]) { act(.link, count: albums.count) { await model.link(albums) } }

  /// Says what the server said, never before it has.
  private func act(_ what: SpaceAlbumWords.Act, shown: Bool = true, count: Int = 1, _ run: @escaping () async -> SpaceAlbumResult) {
    Task {
      let result = await run()
      if result.error != nil { Haptics.shared.play(.reject) }
      if let key = SpaceAlbumWords.key(what, result, shown: shown) { shell.say(tr(key, ["count": .number(max(count, result.linked.count))])) }
    }
  }
}

/// Up to four covers of the newest albums below a folder, or a folder where there are none.
private struct Mosaic: View {
  let thumbs: Thumbs
  let covers: [SpaceAlbum]

  var body: some View {
    Color.clear
      .aspectRatio(1, contentMode: .fit)
      .overlay {
        if covers.isEmpty {
          Image(systemName: "folder.fill").font(.system(size: 44)).foregroundStyle(.tint.opacity(0.6))
        } else {
          Grid(horizontalSpacing: 2, verticalSpacing: 2) {
            GridRow { cell(0); cell(1) }
            GridRow { cell(2); cell(3) }
          }
        }
      }
      .background(.fill.tertiary)
      .clipShape(.rect(cornerRadius: Corner.medium, style: .continuous))
      .accessibilityHidden(true)
  }

  @ViewBuilder private func cell(_ i: Int) -> some View {
    if i < covers.count {
      PhotoCover(thumbs, covers[i].cover, color: covers[i].coverColor).frame(maxWidth: .infinity, maxHeight: .infinity).clipped()
    } else {
      Color.clear.frame(maxWidth: .infinity, maxHeight: .infinity)
    }
  }
}

private struct NameField: View {
  let what: SpaceAlbumsScreen.Naming
  let done: (String) -> Void
  @State private var text = ""
  @Environment(\.strings) private var tr

  var body: some View {
    TextField(tr(S.space_album_folder_name_label), text: $text)
      .onAppear { if case let .rename(folder) = what { text = folder.name } }
      .onChange(of: text) { if text.utf16.count > SpaceFolderLimits.name { text = String(text.prefix(SpaceFolderLimits.name)) } }
    Button(tr(S.cancel), role: .cancel) {}
    // A blank name is nothing to do (`_promptFolderName`).
    Button(isRename ? tr(S.save) : tr(S.create)) { if spaceFolderName(text) != nil { done(text) } }
  }

  private var isRename: Bool { if case .rename = what { true } else { false } }
}

private struct SortMenu: View {
  let model: SpaceAlbumsModel
  @Environment(\.strings) private var tr

  var body: some View {
    let sort = model.sort
    Menu {
      ForEach(SpaceAlbumSortMode.allCases, id: \.self) { mode in
        Button {
          model.choose(mode)
        } label: {
          if mode == sort.mode {
            Label(tr(mode.title), systemImage: mode.order(reverse: sort.reverse) == .asc ? "arrow.up" : "arrow.down")
          } else {
            Text(tr(mode.title))
          }
        }
        .accessibilityAddTraits(mode == sort.mode ? .isSelected : [])
      }
    } label: {
      Label(tr(S.sort_by_label, ["label": .text(tr(sort.mode.title))]), systemImage: "line.3.horizontal.decrease")
    }
    .accessibilityIdentifier("space-albums-sort")
  }
}

/// Where to move a folder or an album: the top and every folder, indented by depth, not into itself (`space_album_folder_picker.widget.dart`).
private struct FolderPicker: View {
  let model: SpaceAlbumsModel
  let moving: SpaceAlbumsScreen.Moving
  let done: ((SpaceAlbumsScreen.Moving, RemoteId?)) -> Void
  @Environment(\.dismiss) private var dismiss
  @Environment(\.strings) private var tr

  var body: some View {
    NavigationStack {
      List {
        ForEach(Array(model.destinations(moving: movedFolder).enumerated()), id: \.offset) { _, place in
          Button {
            done((moving, place.folder?.id))
            dismiss()
          } label: {
            HStack {
              Label(place.folder?.name ?? tr(S.space_album_folder_root), systemImage: place.folder == nil ? "square.stack" : "folder")
                .padding(.leading, CGFloat(place.depth) * 16)
              Spacer()
              if place.folder?.id == current { Image(systemName: "checkmark").foregroundStyle(.tint) }
            }
          }
          .disabled(place.folder?.id == current)
          .accessibilityAddTraits(place.folder?.id == current ? .isSelected : [])
        }
      }
      .pageColor()
      .navigationTitle(tr(S.space_album_folder_move))
      .inlineTitle()
      .toolbar { CancelButton { dismiss() } }
    }
  }

  private var movedFolder: RemoteId? { if case let .folder(folder) = moving { folder.id } else { nil } }

  /// Where it is now.
  private var current: RemoteId? {
    switch moving {
    case let .folder(folder): folder.parent
    case let .album(album): album.folder
    }
  }
}

/// The viewer's albums to link, several at once (`space_link_album.page.dart`).
struct LinkAlbumsScreen: View {
  @State private var model: LinkAlbumsModel
  private let spaces: SpacesFeature
  private let done: ([RemoteId]) -> Void
  @Environment(\.dismiss) private var dismiss
  @Environment(\.strings) private var tr

  init(_ spaces: SpacesFeature, space: RemoteId, folder: RemoteId?, done: @escaping ([RemoteId]) -> Void) {
    self.spaces = spaces
    self.done = done
    _model = State(initialValue: LinkAlbumsModel(space, folder: folder, spaces.ports))
  }

  var body: some View {
    NavigationStack {
      Group {
        if model.failed {
          EmptyMessage("exclamationmark.triangle", tr(S.spaces_linked_albums_error_load), "", action: (tr(S.retry), { Task { await model.load() } }))
        } else if model.candidates == nil {
          ProgressView()
        } else if model.shown.isEmpty {
          EmptyMessage("rectangle.stack", tr(S.spaces_linked_albums_no_albums), "").accessibilityIdentifier("link-album-empty")
        } else {
          List(model.shown) { album in row(album) }.pageColor()
        }
      }
      .searchable(text: $model.query, prompt: tr(S.search_albums))
      .navigationTitle(tr(S.space_link_album_page_title))
      .inlineTitle()
      .toolbar {
        CancelButton { dismiss() }
        ToolbarItem(placement: .confirmationAction) {
          Button(
            model.chosen.isEmpty ? tr(S.link) : tr(S.space_link_album_confirm_count, ["count": .number(model.chosen.count)]), role: .confirm
          ) {
            done(model.chosen)
            dismiss()
          }
          .disabled(model.chosen.isEmpty)
          .accessibilityIdentifier("link-album-confirm")
        }
      }
    }
    .task { await model.load() }
  }

  private func row(_ album: Album) -> some View {
    let isChosen = model.chosen.contains(album.id)
    return Button {
      model.toggle(album.id)
    } label: {
      HStack(spacing: 12) {
        PhotoCover(spaces.pictures.thumbs, album.cover, color: album.coverColor).frame(width: 52, height: 52).clipShape(.rect(cornerRadius: Corner.small))
        VStack(alignment: .leading) {
          Text(album.name).font(.body.weight(.medium)).lineLimit(1)
          Text(tr(S.space_album_photo_count, ["count": .number(album.photos)])).font(.caption).foregroundStyle(.secondary)
        }
        Spacer()
        Image(systemName: isChosen ? "checkmark.circle.fill" : "circle").foregroundStyle(isChosen ? AnyShapeStyle(.tint) : AnyShapeStyle(.secondary))
      }
      .contentShape(.rect)
    }
    .buttonStyle(.plain)
    .accessibilityAddTraits(isChosen ? .isSelected : [])
    .accessibilityIdentifier("link-album-row")
  }
}

/// A space to link an album to, from the album's own page (`space_link_picker.widget.dart`).
public struct LinkToSpaceScreen: View {
  @State private var model: LinkToSpaceModel
  @Environment(ShellContext.self) private var shell
  @Environment(\.dismiss) private var dismiss
  @Environment(\.strings) private var tr

  public init(_ spaces: SpacesFeature, album: RemoteId) {
    _model = State(initialValue: LinkToSpaceModel(album, spaces.ports))
  }

  public var body: some View {
    NavigationStack {
      Group {
        switch model.state {
        case .loading: ProgressView()
        case .failed: EmptyMessage("exclamationmark.triangle", tr(S.failed_to_load_spaces), "")
        case .ready:
          if model.spaces.isEmpty {
            EmptyMessage("person.2", tr(S.spaces_no_writable_spaces), "")
          } else {
            List(model.spaces) { space in
              Button(space.name, systemImage: "person.2") { link(space) }
                .disabled(model.isBusy || !model.status.context.isOnline)
                .accessibilityHint(model.status.context.isOnline ? "" : tr(S.sharing_changes_need_server))
            }
            .pageColor()
          }
        }
      }
      .navigationTitle(tr(S.link_album_to_space))
      .inlineTitle()
      .toolbar { CancelButton { dismiss() } }
    }
    .task { await model.run() }
  }

  /// Closes when the server has done it, and stays with a message when it has not.
  private func link(_ space: Space) {
    Task {
      if await model.link(to: space) != nil {
        Haptics.shared.play(.reject)
        shell.say(tr(S.spaces_linked_albums_error_link))
        return
      }
      shell.say(tr(S.album_linked_to_space, ["space": .text(space.name)]))
      dismiss()
    }
  }
}
#endif
