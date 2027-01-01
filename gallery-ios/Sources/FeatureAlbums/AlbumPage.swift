#if canImport(UIKit)
import CoreAPI
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign
import UIMotion
import UITimeline

/// One album: its picture and its words on top, its photos under them.
public struct AlbumPage: View {
  private let albums: AlbumsFeature
  private let id: RemoteId
  @State private var scene: AlbumScene?

  public init(_ albums: AlbumsFeature, _ id: RemoteId) {
    self.albums = albums
    self.id = id
  }

  public var body: some View {
    ZStack {
      Color(.systemBackground).ignoresSafeArea()
      if let scene { AlbumPageContentView(albums: albums, scene: scene) }
    }
    // Not where the view is described: that is done again and again.
    .onAppear { if scene == nil { scene = AlbumScene(id, albums) } }
    .modifier(ZoomIn(id: id))
  }
}

private struct ZoomIn: ViewModifier {
  let id: RemoteId
  @State private var space = ZoomOrigin.space
  func body(content: Content) -> some View { content.zoomPage(id, in: space) }
}

private enum AlbumSheet: Identifiable {
  case edit(Album), options, invite, uploads
  var id: String { String(describing: self).prefix { $0 != "(" }.description }
}

private struct AlbumPageContentView: View {
  let albums: AlbumsFeature
  let scene: AlbumScene
  @State private var sheet: AlbumSheet?
  @State private var picking = false
  @State private var choosingCover = false
  @State private var deleting: Album?
  @State private var leaving = false
  /// The cover's words, which it grows for at large text (`HeroLayout`).
  @State private var wordsHeight: CGFloat = 0
  @State private var tagsHeight: CGFloat = 0
  @Environment(ShellContext.self) private var shell
  @Environment(GridStage.self) private var stage
  @Environment(\.shellPlace) private var place
  @Environment(\.dismiss) private var dismiss
  @Environment(\.horizontalSizeClass) private var width
  @Environment(\.layoutDirection) private var direction
  @Environment(\.strings) private var tr
  @Environment(\.scenePhase) private var phase
  @Environment(\.motionPolicy) private var policy

  private var model: AlbumPageModel { scene.model }
  private var grid: TimelineModel { scene.grid }

  var body: some View {
    GeometryReader { geo in
      let top = geo.safeAreaInsets.top
      let hero = model.shownCount > 0
        ? HeroLayout.height(
          base: min(Approved.Hero.height, geo.size.height * 0.62), words: wordsHeight, bar: top, most: geo.size.height * 0.8)
        : 0
      let tags = tagsShown ? tagsHeight : 0
      ZStack(alignment: .top) {
        TimelineLayers(
          grid, head: (hero > 0 ? hero + 4 : top + 10) + tags,
          foot: geo.safeAreaInsets.bottom + Approved.Shell.foot + (width == .regular ? GroupingPill.height : 0) + (summary == nil ? 0 : 56),
          overviewHead: (hero > 0 ? hero + 12 : top + 12) + tags,
          // As high as in Photos, over the cover: under it the scrubber had too little room. Right under the bar, where the month
          // on the photos stays: here the safe area's top is the navigation bar's bottom (see SpacePage).
          scrubHead: top, rtl: direction == .rightToLeft
        )
        if hero > 0, let album = model.album {
          HeroHeader(grid, cover: album.cover, color: album.coverColor, height: hero, bar: top, words: $wordsHeight) { words(album) }
            .ignoresSafeArea()
        }
        // Under the cover, and up with it.
        if tagsShown { tagRow.offset(y: (hero > 0 ? hero : top) - CGFloat(grid.shownY)).ignoresSafeArea() }
        // Over the cover, where it starts.
        TimelineScrubbers(grid)
        // While searching the grid is search's, which says when nothing matches.
        if !grid.isSearching { states(head: (hero > 0 ? hero + 4 : top + 10) + tags) }
        pendingPill
        GroupingPill(grid)
        // While searching, search stands the shared selection bar above its field.
        if grid.selecting, grid.searchHeader == nil {
          if let bar = albums.hooks.selectionBar { bar(scene) } else { AlbumSelectionBar(albums: albums, scene: scene) }
        }
      }
    }
    .navigationTitle(title)
    .inlineTitle()
    .navigationBarBackButtonHidden(grid.selecting)
    .toolbar { items }
    .toolbarVisibility(grid.selecting ? .hidden : .automatic, for: .tabBar)
    .sheet(item: $sheet) { shown(in: $0) }
    .fullScreenCover(isPresented: $picking) {
      PhotoPickerScreen(albums, locked: { await model.lockedRows() }) { photos in add(photos) }
    }
    .fullScreenCover(isPresented: $choosingCover) { PhotoPickerScreen(albums, coverOf: model.id) { setCover($0) } }
    .confirmsDeleting($deleting) { _ in finish(S.album_deleted, S.album_viewer_appbar_share_err_delete) { await model.delete() } }
    .confirmationDialog(tr(S.leave_album), isPresented: $leaving, titleVisibility: .visible) {
      Button(tr(S.leave_album), role: .destructive) { finish(nil, S.shared_album_section_people_action_error) { await model.leave() } }
      Button(tr(S.cancel), role: .cancel) {}
    } message: {
      Text(tr(S.album_leave_confirmation_ios, ["album": .text(model.album?.name ?? "")]))
    }
    .onAppear {
      prepare()
      stage.appear(grid, in: place)
    }
    .onDisappear {
      scene.keep()
      stage.disappear(grid, in: place)
    }
    .onChange(of: shell.readOnly, initial: true) { _, on in
      grid.selectable = !on
      if on { grid.view?.clearSelection() }
    }
    .onChange(of: phase) { if phase == .background { scene.keep() } }
    .onChange(of: model.content) { _, now in if now == .gone { closeGone() } }
    .task(id: phase == .background) { if phase != .background { await model.run() } }
    .task { await tags.read() }
  }

  private var summary: PendingSummary? { PendingSummary(model.pending) }

  // MARK: What is said on top

  private func words(_ album: Album) -> some View {
    VStack(alignment: .leading, spacing: 3) {
      Text(album.name).font(.system(size: 36, weight: .bold)).kerning(-0.8).lineLimit(2).minimumScaleFactor(0.6)
        .accessibilityAddTraits(.isHeader)
      Text([grid.strings(S.memory_assets_count, ["count": .number(model.shownCount)]), albums.dates(album)].compactMap { $0 }.joined(separator: ", "))
        .font(.subheadline.weight(.medium)).opacity(0.88)
      if !album.description.isEmpty { Text(album.description).font(.subheadline).opacity(0.75).lineLimit(2) }
      if album.isShared, let members = model.details?.members { MemberCircles(members.map { albums.person($0.user) }).padding(.top, 8) }
    }
    .dynamicTypeSize(...DynamicTypeSize.accessibility1)
    .accessibilityElement(children: .combine)
    .accessibilityIdentifier("album-header")
  }

  // MARK: Tags

  private var tags: AlbumTagsModel { albums.list.tags }

  /// Without one, "Add tag" in the menu is where they begin.
  private var tagsShown: Bool { !grid.selecting && !tags.on(model.id).isEmpty }

  /// The photo details' chips, for the album: the viewer's own, whoever's album it is.
  private var tagRow: some View {
    ScrollView(.horizontal, showsIndicators: false) {
      HStack(spacing: 8) {
        ForEach(tags.on(model.id)) { tag in
          TagChip(
            tag.value, open: albums.hooks.openTag.map { open in { open(tag) } },
            remove: canTag ? { Task { if !(await tags.change(model.id, remove: [tag.id])) { refused(S.details_tags_error) } } } : nil)
        }
        if canTag {
          Button(tr(S.add_tag), systemImage: "plus") { pickTags() }.labelStyle(.iconOnly).font(.subheadline.weight(.semibold)).padding(6)
        }
      }
      .padding(.horizontal, HeroLayout.inset)
      .padding(.vertical, 8)
    }
    .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { tagsHeight = $0 }
    .accessibilityIdentifier("album-tags")
  }

  private var canTag: Bool { model.status.context.isOnline && !shell.readOnly && albums.hooks.pickTags != nil }

  private func pickTags() {
    let has = Set(tags.on(model.id).map(\.id))
    albums.hooks.pickTags?((tags.now?.tags ?? []).filter { !has.contains($0.id) }) { [tags, id = model.id] chosen, new in
      await tags.change(id, add: chosen, new: new)
    }
  }

  private var title: String {
    if grid.selecting { return tr(S.selected_count, ["count": .number(grid.selected)]) }
    // The cover says the name, while the photos load too.
    if model.content == .photos || model.content == .loading && model.shownCount > 0, grid.shownY < 190 { return "" }
    return model.album?.name ?? ""
  }

  /// Without day headings this is where the time on screen can be read.
  private var under: String {
    guard !grid.selecting, grid.mode == .all, !title.isEmpty, let range = grid.titleRange else { return "" }
    return range.whole
  }

  @ToolbarContentBuilder private var items: some ToolbarContent {
    if let search = grid.searchHeader, !grid.selecting {
      // While searching, the count of the results under the name.
      ToolbarItem(placement: .principal) { search(.bar(title.isEmpty ? nil : title)) }
    } else if !under.isEmpty {
      ToolbarItem(placement: .principal) {
        // Words, not a button: no capsule, and lined up on the left over the whole width between the bar's buttons, so the
        // name and the time under it stay where they are however long the time is.
        VStack(alignment: .leading, spacing: 0) {
          Text(title).font(.headline).lineLimit(1)
          Text(under).font(.footnote.weight(.semibold)).foregroundStyle(.primary.opacity(0.78)).lineLimit(1).minimumScaleFactor(0.8).monospacedDigit()
            .contentTransition(policy.reduced ? .opacity : .numericText(value: Double(grid.titleRange?.day ?? 0)))
        }
        .dynamicTypeSize(...DynamicTypeSize.accessibility1)
        .frame(maxWidth: .infinity, alignment: .leading)
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(.isHeader)
      }
    }
    if grid.selecting {
      ToolbarItem(placement: .topBarLeading) {
        Button(tr(S.deselect_all), systemImage: "xmark") { grid.view?.clearSelection() }
          .keyboardShortcut(.cancelAction).accessibilityIdentifier("clear-selection")
      }
      ToolbarItem(placement: .topBarTrailing) {
        Button(tr(S.all)) { grid.view?.selectAll() }.accessibilityLabel(tr(S.select_all)).accessibilityIdentifier("select-all")
      }
    } else {
      if let open = albums.hooks.activity, let album = model.album, album.isActivityEnabled, album.isShared {
        ToolbarItem(placement: .topBarTrailing) { Button(tr(S.activity), systemImage: "bubble") { open(album.id) } }
      }
      // Adding photos is the one action on the bar, as on a space; everything else is in the menu.
      let add = model.access(.addPhotos)
      if add != .hidden, !shell.readOnly {
        ToolbarItem(placement: .topBarTrailing) {
          Button(tr(S.add_photos), systemImage: "photo.badge.plus") { picking = true }
            .disabled(add == .offline || model.isBusy)
            .accessibilityHint(add == .offline ? tr(S.album_needs_server) : "")
            .accessibilityIdentifier("add-photos")
        }
      }
      if model.album != nil, !shell.readOnly { ToolbarItem(placement: .topBarTrailing) { menu } }
    }
  }

  // MARK: The menu

  private var menu: some View {
    Menu {
      button(.edit, S.edit_album, "pencil") { if let album = model.album { sheet = .edit(album) } }
      button(.addUsers, S.album_viewer_page_share_add_users, "person.badge.plus") { sheet = .invite }
      if tags.now != nil, albums.hooks.pickTags != nil {
        Button(tr(S.add_tag), systemImage: "tag") { pickTags() }
          .disabled(!canTag)
          .accessibilityHint(canTag ? "" : tr(S.album_needs_server))
      }
      button(.changeOrder, S.change_display_order, "arrow.up.arrow.down") { turnAround() }
      if model.content == .photos { button(.setCover, S.change_cover_photo, "photo.badge.checkmark") { choosingCover = true } }
      if let share = albums.hooks.shareLink { button(.shareLink, S.create_shared_link, "link") { share(model.id) } }
      if let link = albums.hooks.linkToSpace { button(.linkToSpace, S.link_album_to_space, "person.2.badge.plus") { link(model.id) } }
      if let slideshow = albums.hooks.slideshow, model.content == .photos {
        Button(tr(S.slideshow), systemImage: "play.rectangle") { slideshow(scene) }
      }
      // Just above Options, where the Flutter app has it (`album_option.widget.dart`).
      let isPinned = model.album?.isPinned == true
      button(.pin, isPinned ? S.unpin_album : S.pin_album, isPinned ? "pin.fill" : "pin") { togglePin() }
      Button(tr(S.options), systemImage: "gearshape") { sheet = .options }
      Section {
        button(.leave, S.leave_album, "rectangle.portrait.and.arrow.right", .destructive) { leaving = true }
        button(.delete, S.delete_album, "trash", .destructive) { deleting = model.album }
      }
    } label: {
      Label(tr(S.show_album_options), systemImage: "ellipsis")
    }
    .accessibilityIdentifier("album-menu")
  }

  @ViewBuilder private func button(
    _ operation: AlbumOperation, _ title: StringKey, _ symbol: String, _ role: ButtonRole? = nil, _ run: @escaping () -> Void
  ) -> some View {
    let access = model.access(operation)
    if access != .hidden {
      Button(tr(title), systemImage: symbol, role: role, action: run)
        .disabled(access == .offline || model.isBusy)
        .accessibilityHint(access == .offline ? tr(S.album_needs_server) : "")
    }
  }

  // MARK: States

  @ViewBuilder private func states(head: CGFloat) -> some View {
    switch model.content {
    case .photos, .gone: EmptyView()
    // Under the cover, at the zoom the photos will come at.
    case .loading: GridSkeleton(head: head, level: grid.level).transition(.opacity)
    case .arriving: message("rectangle.stack", tr(S.timeline_arriving_title), "")
    case .failed:
      message("exclamationmark.triangle", tr(S.timeline_failed_title), tr(S.timeline_failed_subtitle), (tr(S.retry), { model.retry() }))
    case .empty:
      message(
        "photo.on.rectangle.angled", tr(S.space_album_empty_title), model.album?.description ?? "",
        model.access(.addPhotos) == .allowed ? (tr(S.add_photos), { picking = true }) : nil
      )
    }
  }

  private func message(_ symbol: String, _ title: String, _ text: String, _ action: (title: String, run: () -> Void)? = nil) -> some View {
    EmptyMessage(symbol, title, text, action: action).padding(.top, 60).accessibilityIdentifier("album-\(model.content)")
  }

  @ViewBuilder private var pendingPill: some View {
    if let summary, !grid.selecting {
      VStack {
        Spacer()
        PendingPill(summary: summary) { sheet = .uploads }.padding(.bottom, 8 + (width == .regular ? GroupingPill.height : 0))
      }
      .transition(policy.reduced ? .opacity : .move(edge: .bottom).combined(with: .opacity))
    }
  }

  @ViewBuilder private func shown(in sheet: AlbumSheet) -> some View {
    switch sheet {
    case let .edit(album): EditAlbumScreen(EditAlbumModel(album) { await model.edit($0) })
    case .options:
      AlbumOptionsScreen(albums, AlbumOptionsModel(model.id, albums.ports)) {
        self.sheet = nil
        dismiss()
      }
    case .invite: InviteScreen(albums, InviteModel(model.id, albums.ports)) { shell.say(tr(S.users_added_to_album_count, ["count": .number($0)])) }
    case .uploads: PendingUploadsScreen(albums, model)
    }
  }

  // MARK: What is done

  private func prepare() {
    grid.onOpen = { [albums, scene] key, rect in
      guard let view = scene.grid.view else { return }
      // What the viewer offers for this album, until it closes.
      albums.viewed = scene.model
      albums.hooks.open(key, rect, view, scene.model.id)
    }
    grid.onVanished = { [albums] gone in albums.hooks.vanished(gone) }
    grid.menu = { [grid] in
      AnyView(
        Toggle(
          grid.strings(S.timeline_day_headings), systemImage: "list.bullet.below.rectangle",
          isOn: Binding { grid.headings } set: { grid.headings = $0 }
        ))
    }
  }

  private func setCover(_ photo: AssetRef) {
    guard let asset = photo.remote else { return }
    Task {
      let error = await model.setCover(asset: asset)
      if error != nil { Haptics.shared.play(.reject) }
      shell.say(tr(error == nil ? S.album_cover_updated : S.errors_unable_to_update_album_cover))
    }
  }

  /// No word when it is done: the album moving to the top of the list says it.
  private func togglePin() {
    Task { if await model.togglePin() != nil { refused(S.errors_unable_to_update_album_info) } }
  }

  private func turnAround() {
    Task { if await model.turnAround() != nil { refused(S.errors_unable_to_update_album_info) } }
  }

  private func add(_ photos: [AssetRef]) {
    if photos.isEmpty { return }
    Task {
      let message = AddMessage(await model.add(photos))
      if !message.isDone { Haptics.shared.play(.reject) }
      shell.say(message.text(tr, album: nil))
    }
  }

  /// The page closes when the server has done it, and stays when it has not.
  private func finish(_ done: StringKey?, _ failed: StringKey, _ run: @escaping () async -> AppError?) {
    Task {
      if await run() != nil { return refused(failed) }
      if let done { shell.say(tr(done)) }
      dismiss()
    }
  }

  private func refused(_ text: StringKey) {
    Haptics.shared.play(.reject)
    shell.say(tr(text))
  }

  /// Somebody else deleted it, or took the viewer out of it.
  private func closeGone() {
    if !model.isBusy { shell.say(tr(S.cmdk_toast_album_unavailable)) }
    sheet = nil
    picking = false
    choosingCover = false
    dismiss()
  }
}

/// What can be done with selected photos of an album until the actions bring their own bar.
private struct AlbumSelectionBar: View {
  let albums: AlbumsFeature
  let scene: AlbumScene
  @State private var adding: AddToRequest?
  @Environment(ShellContext.self) private var shell
  @Environment(\.strings) private var tr
  @Environment(\.motionPolicy) private var policy

  var body: some View {
    let model = scene.model, count = scene.grid.selected
    VStack {
      Spacer()
      HStack(spacing: 0) {
        item(S.add_to_bottom_bar, "plus.rectangle.on.rectangle", model.status.context.isOnline ? .allowed : .offline) { add() }
        item(S.remove_from_album, "rectangle.stack.badge.minus", model.access(.removePhotos)) { remove() }
        if count == 1 { item(S.set_as_album_cover, "photo.badge.checkmark", model.access(.setCover)) { setCover() } }
      }
      .padding(.horizontal, 8)
      .frame(minHeight: 62)
      .glassEffect(.regular, in: .capsule)
      .padding(.horizontal, 20)
      .padding(.bottom, 4)
      .frame(maxWidth: 560)
    }
    .transition(policy.reduced ? .opacity : .move(edge: .bottom).combined(with: .opacity))
    .sheet(item: $adding) { AddToSheet(albums, $0) { shell.say($0) } }
  }

  @ViewBuilder private func item(_ title: StringKey, _ symbol: String, _ access: AlbumAccess, _ run: @escaping () -> Void) -> some View {
    if access != .hidden {
      Button(action: run) {
        VStack(spacing: 4) {
          Image(systemName: symbol).font(.system(size: 20, weight: .medium)).frame(height: 24)
          Text(tr(access == .offline ? S.offline : title)).font(.system(size: 10, weight: .medium)).lineLimit(1).minimumScaleFactor(0.7)
        }
        .frame(maxWidth: .infinity)
        .contentShape(.rect)
      }
      .buttonStyle(PressStyle(scale: 0.86))
      .disabled(access == .offline || scene.model.isBusy)
      .opacity(access == .offline ? 0.4 : 1)
      .accessibilityLabel(tr(title))
      .accessibilityIdentifier("action-\(symbol)")
    }
  }

  private var rows: [RowKey] { Array(scene.chosen) }

  private func add() {
    let rows = rows
    Task {
      guard let photos = try? await scene.model.ports.albums.refs(rows), !photos.isEmpty else { return }
      adding = AddToRequest(photos, inAlbum: scene.model.id) { scene.clearSelection() }
    }
  }

  private func remove() {
    let rows = rows
    Task {
      let result = await scene.model.remove(rows)
      if !result.removed.isEmpty { scene.clearSelection() }
      if result.error != nil { Haptics.shared.play(.reject) }
      if result.error == nil || !result.removed.isEmpty {
        shell.say(tr(S.remove_from_album_action_prompt, ["count": .number(result.removed.count)]))
      } else {
        shell.say(tr(S.assets_remove_failed_count, ["count": .number(rows.count)]))
      }
    }
  }

  private func setCover() {
    guard let row = rows.first else { return }
    Task {
      let error = await scene.model.setCover(row)
      if error == nil { scene.clearSelection() } else { Haptics.shared.play(.reject) }
      shell.say(tr(error == nil ? S.album_cover_updated : S.errors_unable_to_update_album_cover))
    }
  }
}
#endif
