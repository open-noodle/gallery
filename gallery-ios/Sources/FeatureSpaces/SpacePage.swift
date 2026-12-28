#if canImport(UIKit)
import CoreAPI
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign
import UIMotion
import UITimeline

/// One space: its picture and its words on top, its albums and its photos under them.
public struct SpacePage: View {
  private let spaces: SpacesFeature
  private let id: RemoteId
  @State private var scene: SpaceScene?

  public init(_ spaces: SpacesFeature, _ id: RemoteId) {
    self.spaces = spaces
    self.id = id
  }

  public var body: some View {
    ZStack {
      Color(.systemBackground).ignoresSafeArea()
      if let scene { SpacePageContentView(spaces: spaces, scene: scene) }
    }
    // Not where the view is described: that is done again and again.
    .onAppear { if scene == nil { scene = SpaceScene(id, spaces) } }
    .modifier(ZoomIn(id: id))
  }
}

private struct ZoomIn: ViewModifier {
  let id: RemoteId
  @State private var zoom = ZoomOrigin.space
  func body(content: Content) -> some View { content.zoomPage(id, in: zoom) }
}

private enum SpaceSheet: Identifiable {
  case edit(Space), members, link
  var id: String { String(describing: self).prefix { $0 != "(" }.description }
}

/// Hosts the banner and the shelf inside the grid's scroll view: one host for the page, its content set again with each update.
@MainActor private final class PageTopHost {
  private var host: UIHostingController<AnyView>?

  func view(_ content: AnyView) -> UIView {
    if let host {
      host.rootView = content
      return host.view
    }
    let made = UIHostingController(rootView: content)
    made.view.backgroundColor = .clear
    // Inside a scroll view, under the cover: the screen's edges are not its business.
    made.safeAreaRegions = []
    host = made
    return made.view
  }
}

/// The banner and the shelf, under the picture.
private enum Top {
  static let banner: CGFloat = 52
  /// The shelf's title and its covers; the lines under the covers come on top, as large as the text is (`shelfWords`).
  static let shelfFixed: CGFloat = 10 + 34 + 104 + 4 + 12
  /// Under the shelf's last line, before the photos (and the grid's own 4 under its head).
  static let shelfBottom: CGFloat = 8
}

private struct SpacePageContentView: View {
  let spaces: SpacesFeature
  let scene: SpaceScene
  @State private var sheet: SpaceSheet?
  /// An album's name and count under its cover: a fixed shelf cut the count off.
  @ScaledMetric(relativeTo: .footnote) private var shelfWords: CGFloat = 36
  /// What the shelf draws, measured: the sum above, a guess until then, reserved lines the shelf did not draw (with only the
  /// Link tile) and scaled past the shelf's own largest text, and the photos stood a line or more under it (owner's B18).
  @State private var shelfDrawn: CGFloat?
  private var shelf: CGFloat { shelfDrawn ?? Top.shelfFixed + shelfWords }
  @State private var picking = false
  @State private var choosingCover = false
  @State private var deleting: Space?
  /// The banner and the shelf, inside the grid's own scrolling (`placeTop`).
  @State private var pageTop = PageTopHost()
  /// "Leave space" in the menu asks first, as on the members page.
  @State private var leaving = false
  /// The way to the space's people is a button on the bar, or else an entry of the menu. Never both: this decides the two. It is
  /// kept, and not worked out where the bar is described, so that the bar can move from one to the other (`peopleBelongOnBar`).
  @State private var peopleOnBar = true
  /// Off the bar while searching, once the button has left (`BarButtonExit`).
  @State private var peopleGone = false
  @State private var peopleExit = BarButtonExit()
  @State private var asksUploads = false
  /// The cover's words, which it grows for at large text (`HeroLayout`).
  @State private var wordsHeight: CGFloat = 0
  @Environment(ShellContext.self) private var shell
  @Environment(GridStage.self) private var stage
  @Environment(\.shellPlace) private var place
  @Environment(\.dismiss) private var dismiss
  @Environment(\.horizontalSizeClass) private var width
  @Environment(\.layoutDirection) private var direction
  @Environment(\.strings) private var tr
  @Environment(\.scenePhase) private var phase
  @Environment(\.motionPolicy) private var policy
  @Environment(\.accent) private var accent
  @Environment(\.isColorful) private var isColorful

  private var model: SpacePageModel { scene.model }
  private var grid: TimelineModel { scene.grid }

  var body: some View {
    GeometryReader { geo in
      let top = geo.safeAreaInsets.top
      let hero = model.shownCount > 0
        ? HeroLayout.height(
          base: min(Approved.Hero.height, geo.size.height * 0.62), words: wordsHeight, bar: top, most: geo.size.height * 0.8)
        : 0
      let base = hero > 0 ? hero : top
      let extra = (model.isFirstLoad ? Top.banner : 0) + (hasShelf ? shelf : 0), gap: CGFloat = hero > 0 ? 4 : 10
      ZStack(alignment: .top) {
        TimelineLayers(
          // The banner and the shelf ride in the grid, between its head and its photos (`placeTop`).
          grid, head: base + (extra > 0 ? 0 : gap),
          foot: geo.safeAreaInsets.bottom + Approved.Shell.foot + (width == .regular ? GroupingPill.height : 0) + (model.pending.isEmpty ? 0 : 56),
          overviewHead: base + 12,
          // As high as in Photos, over the cover and the albums: under them the scrubber had too little room. Right under the bar,
          // where the month on the photos stays: here the safe area's top is the navigation bar's bottom, which the Library's
          // own title (`Approved.Shell.head`) put 66 points lower.
          scrubHead: top, rtl: direction == .rightToLeft
        ) { view in placeTop(view, height: extra > 0 ? extra + gap : 0) }
        if hero > 0, let space = model.shownSpace {
          HeroHeader(grid, cover: space.cover, color: space.coverColor, height: hero, bar: top, words: $wordsHeight) { words(space) }
            .ignoresSafeArea()
        }
        // Over the cover and the albums, where it starts.
        TimelineScrubbers(grid)
        // While searching the grid is search's, which says when nothing matches.
        if !grid.isSearching { states(head: base + extra + (hero > 0 ? 4 : 10)) }
        pendingPill
        GroupingPill(grid)
        // While searching, search stands the shared selection bar above its field.
        if grid.selecting, grid.searchHeader == nil {
          if let bar = spaces.hooks.selectionBar { bar(scene) } else { SpaceSelectionBar(spaces: spaces, scene: scene) }
        }
      }
    }
    .navigationTitle(title)
    .inlineTitle()
    .navigationBarBackButtonHidden(grid.selecting)
    .toolbar { items }
    .onChange(of: grid.isSearching, initial: true) { was, searching in
      let change = policy.reduced ? nil : policy.fade(Motion.base)
      guard searching else {
        peopleExit.undo()
        return withAnimation(change) { peopleGone = false }
      }
      guard !was, peopleOnBar else { return peopleGone = true }
      peopleExit.run("space-view-people", near: grid.view, policy: policy) {
        withAnimation(change) { peopleGone = grid.isSearching }
      }
    }
    // The count fades in as search opens.
    .animation(policy.reduced ? nil : policy.fade(Motion.base), value: grid.isSearching)
    .toolbarVisibility(grid.selecting ? .hidden : .automatic, for: .tabBar)
    .sheet(item: $sheet) { shown(in: $0) }
    .fullScreenCover(isPresented: $picking) {
      SpacePhotoPicker(spaces, locked: { await model.lockedRows() }) { photos in add(photos) }
    }
    .fullScreenCover(isPresented: $choosingCover) { SpacePhotoPicker(spaces, coverOf: model.id) { setCover($0) } }
    .confirmsDeleting($deleting) { _ in finish(S.spaces_deleted, S.spaces_delete_failed) { await model.delete() } }
    .alert(tr(S.spaces_leave), isPresented: $leaving) {
      Button(tr(S.leave), role: .destructive) { leave() }
      Button(tr(S.cancel), role: .cancel) {}
    } message: {
      Text(tr(S.spaces_leave_confirmation, ["name": .text(model.space?.name ?? "")]))
    }
    .confirmationDialog(tr(S.uploading), isPresented: $asksUploads, titleVisibility: .visible) {
      if model.pending.contains(where: { !$0.isFailed }) { Button(tr(S.cancel), role: .destructive) { Task { await model.cancelUploads() } } }
      if model.pending.contains(where: \.isFailed) { Button(tr(S.clear_failed_count, ["count": .number(model.pending.filter(\.isFailed).count)])) { Task { await model.clearFailedUploads() } } }
    }
    .onAppear {
      // A page that comes back scrolled has the bar it had, without a change to see.
      peopleOnBar = peopleBelongOnBar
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
    // The bar goes from one to the other with its own animation, for which the change has to say that it is animated. That
    // animation also moves and resizes, a short one too: with reduced motion none is asked for, and the change is at once.
    .onChange(of: peopleBelongOnBar) { _, now in withAnimation(policy.reduced ? nil : policy.fade(Motion.base)) { peopleOnBar = now } }
    .onChange(of: phase) { if phase == .background { scene.keep() } }
    .onChange(of: model.content) { _, now in if now == .gone { closeGone() } }
    .task(id: phase == .background) { if phase != .background { await model.run() } }
  }

  /// Editors see the shelf with its Link tile even without albums (`space_albums_shelf.widget.dart`). Its albums open through the
  /// app's hook: it has no navigation stack of its own to push them on (`placeTop`).
  private var hasShelf: Bool {
    guard spaces.hooks.openAlbum != nil, model.access(.viewAlbums) == .allowed else { return false }
    return !model.albums.isEmpty || canLink
  }

  private var canLink: Bool { (spaces.hooks.linkAlbum != nil || spaces.hasSpaceAlbums) && model.access(.linkAlbum) == .allowed }

  // MARK: What is said on top

  private func words(_ space: Space) -> some View {
    VStack(alignment: .leading, spacing: 3) {
      Text(space.name).font(.system(size: 36, weight: .bold)).kerning(-0.8).lineLimit(2).minimumScaleFactor(0.6)
        .accessibilityAddTraits(.isHeader)
      Text(spaces.line(space, photos: model.shownCount)).font(.subheadline.weight(.medium)).opacity(0.88)
      if !space.description.isEmpty { Text(space.description).font(.subheadline).opacity(0.75).lineLimit(2) }
      if !model.isShownInTimeline { Label(tr(S.space_albums_hidden_from_timeline), systemImage: "eye.slash").font(.footnote).opacity(0.8) }
      MemberCircles(space.members.map { spaces.person($0.user) }).padding(.top, 8)
    }
    .dynamicTypeSize(...DynamicTypeSize.accessibility1)
    .accessibilityElement(children: .combine)
    .accessibilityIdentifier("space-header")
  }

  /// The banner and the shelf scroll with the photos inside the grid's own scroll view, as the Library's memory lane does: laid
  /// over it they took every swipe that started on them, and a swipe up or down there moved nothing (owner's B20). In there a
  /// sideways swipe is the shelf's and one up or down the page's, as with any row that scrolls sideways in a list. Not in
  /// SwiftUI's tree, so it is given what it reads from the environment, and opens albums through the hooks.
  private func placeTop(_ view: GridView, height: CGFloat) {
    guard height > 0 else { return view.banner = nil }
    let content = under
      .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
      .environment(\.strings, tr)
      .environment(\.accent, accent)
      .environment(\.isColorful, isColorful)
      .environment(\.layoutDirection, direction)
      .environment(shell)
      .tint(accent.color)
    let banner = pageTop.view(AnyView(content))
    view.bannerHeight = Double(height)
    if view.banner !== banner { view.banner = banner }
  }

  @ViewBuilder private var under: some View {
    VStack(spacing: 0) {
      if model.isFirstLoad {
        HStack(spacing: 12) {
          ProgressView().controlSize(.small)
          Text(tr(S.space_sync_banner_first_load)).font(.subheadline).lineLimit(2).minimumScaleFactor(0.8)
          Spacer(minLength: 0)
        }
        .padding(.horizontal, 16)
        .frame(height: Top.banner)
        .background(.fill.tertiary, in: .rect(cornerRadius: Corner.medium))
        .padding(.horizontal, 12)
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier("first-load")
        .transition(policy.reduced ? .opacity : .move(edge: .top).combined(with: .opacity))
      }
      if hasShelf {
        SpaceAlbumsShelf(spaces: spaces, model: model, canLink: canLink) { sheet = .link }
          .padding(.bottom, Top.shelfBottom)
          .fixedSize(horizontal: false, vertical: true)
          .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { shelfDrawn = $0 }
          .frame(height: shelf, alignment: .top)
      }
    }
    .dynamicTypeSize(...DynamicTypeSize.xxxLarge)
  }

  private var title: String {
    if grid.selecting { return tr(S.selected_count, ["count": .number(grid.selected)]) }
    // The cover says the name, while the photos load too.
    if hasCover, !isPastCover { return "" }
    return spaces.title(model.space)
  }

  private var hasCover: Bool { model.content == .photos || model.content == .loading && model.shownCount > 0 }

  /// The cover has scrolled by, and the bar says the name.
  private var isPastCover: Bool { hasCover && CoverEdge.isPast(grid.shownY) }

  /// Where the way to the space's people belongs: on the bar while the cover is there, in the menu past it, where the name needs the
  /// room. `peopleOnBar` follows it.
  private var peopleBelongOnBar: Bool { !(hasCover && CoverEdge.isPast(grid.shownY, was: !peopleOnBar)) }

  /// While searching the count needs the room, and the people are in the menu.
  private var showsPeopleOnBar: Bool { peopleOnBar && !peopleGone }

  @ViewBuilder private var peopleButton: some View {
    if let people = spaces.hooks.people {
      button(.viewPeople, S.people, "person.crop.square") { people(model.id) }
    }
  }

  /// Without day headings this is where the time on screen can be read.
  private var underTitle: String {
    guard !grid.selecting, grid.mode == .all, !title.isEmpty, let range = grid.titleRange else { return "" }
    return range.whole
  }

  @ToolbarContentBuilder private var items: some ToolbarContent {
    if let search = grid.searchHeader, !grid.selecting {
      // While searching, the count of the results under the name.
      ToolbarItem(placement: .principal) { search(.bar(title.isEmpty ? nil : title)) }
    } else if !underTitle.isEmpty {
      ToolbarItem(placement: .principal) {
        // Words, not a button: no capsule, and lined up on the left over the whole width between the bar's buttons, so the
        // name and the time under it stay where they are however long the time is.
        VStack(alignment: .leading, spacing: 0) {
          Text(title).font(.headline).lineLimit(1)
          Text(underTitle).font(.footnote.weight(.semibold)).foregroundStyle(.primary.opacity(0.78)).lineLimit(1).minimumScaleFactor(0.8).monospacedDigit()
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
      // On the bar: the space's people (`showsPeopleOnBar`) and adding photos. Everything else is in the menu
      // (`space_detail.page.dart`, which has the people there always).
      if showsPeopleOnBar, spaces.hooks.people != nil, model.access(.viewPeople) != .hidden, !shell.readOnly {
        ToolbarItem(placement: .topBarTrailing) { peopleButton.accessibilityIdentifier("space-view-people") }
      }
      if model.access(.addPhotos) != .hidden, !shell.readOnly {
        ToolbarItem(placement: .topBarTrailing) {
          Button(tr(S.add_photos), systemImage: "photo.badge.plus") { picking = true }
            .disabled(model.access(.addPhotos) == .offline || model.isBusy)
            .accessibilityHint(model.access(.addPhotos) == .offline ? tr(S.sharing_changes_need_server) : "")
            .accessibilityIdentifier("add-photos")
        }
      }
      if model.space != nil, !shell.readOnly { ToolbarItem(placement: .topBarTrailing) { menu } }
    }
  }

  // MARK: The menu (`space_detail_kebab.widget.dart`): everything that is not on the bar, each item with its own gate

  private var menu: some View {
    Menu {
      button(.showInTimeline, model.isShownInTimeline ? S.spaces_hide_from_timeline : S.spaces_show_on_timeline,
             model.isShownInTimeline ? "eye.slash" : "eye") { toggleTimeline() }
      if !showsPeopleOnBar { peopleButton.accessibilityIdentifier("menu-people") }
      button(.viewMembers, S.members, "person.2") { sheet = .members }
      if let share = spaces.hooks.shareLink { button(.edit, S.create_shared_link, "link") { share(model.id) } }
      button(.edit, S.spaces_edit, "pencil") { if let space = model.space { sheet = .edit(space) } }
      if model.content == .photos { button(.setCover, S.change_cover_photo, "photo.badge.checkmark") { choosingCover = true } }
      Section {
        // Who does not own it leaves it from here too, not only from their own row of the members.
        button(.leave, S.spaces_leave, "rectangle.portrait.and.arrow.right", .destructive) { leaving = true }
        button(.delete, S.spaces_delete, "trash", .destructive) { deleting = model.space }
      }
    } label: {
      Label(tr(S.options), systemImage: "ellipsis")
    }
    .accessibilityIdentifier("space-menu")
  }

  @ViewBuilder private func button(
    _ operation: SpaceOperation, _ title: StringKey, _ symbol: String, _ role: ButtonRole? = nil, _ run: @escaping () -> Void
  ) -> some View {
    let access = model.access(operation)
    if access != .hidden {
      Button(tr(title), systemImage: symbol, role: role, action: run)
        .disabled(access == .offline || model.isBusy)
        .accessibilityHint(access == .offline ? tr(S.sharing_changes_need_server) : "")
    }
  }

  // MARK: States

  @ViewBuilder private func states(head: CGFloat) -> some View {
    switch model.content {
    case .photos, .gone: EmptyView()
    // Under the cover and the albums, at the zoom the photos will come at.
    case .loading: GridSkeleton(head: head, level: grid.level).transition(.opacity)
    case .arriving: message("rectangle.stack", tr(S.timeline_arriving_title), "")
    case .failed:
      message("exclamationmark.triangle", tr(S.timeline_failed_title), tr(S.timeline_failed_subtitle), (tr(S.retry), { model.retry() }))
    case .empty:
      // The banner says why it may be empty yet.
      if !model.isFirstLoad {
        message(
          "photo.on.rectangle.angled", tr(S.spaces_no_assets), model.space?.description ?? "",
          model.access(.addPhotos) == .allowed && !shell.readOnly ? (tr(S.add_photos), { picking = true }) : nil
        )
      }
    }
  }

  private func message(_ symbol: String, _ title: String, _ text: String, _ action: (title: String, run: () -> Void)? = nil) -> some View {
    EmptyMessage(symbol, title, text, action: action)
      .padding(.top, 60 + (model.isFirstLoad ? Top.banner : 0) + (hasShelf ? shelf : 0))
      .accessibilityIdentifier("space-\(model.content)")
  }

  @ViewBuilder private var pendingPill: some View {
    if !model.pending.isEmpty, !grid.selecting {
      VStack {
        Spacer()
        Button { asksUploads = true } label: {
          HStack(spacing: 10) {
            if model.pending.allSatisfy(\.isFailed) { Image(systemName: "exclamationmark.circle").foregroundStyle(.red) } else { ProgressView().controlSize(.small) }
            Text("\(tr(S.uploading)) \(model.pending.count.formatted(.number.locale(tr.locale.locale)))").font(.subheadline.weight(.medium)).lineLimit(1)
          }
          .padding(.horizontal, 16)
          .frame(minHeight: 44)
          .contentShape(.capsule)
        }
        .buttonStyle(.plain)
        .glassEffect(.regular.interactive(), in: .capsule)
        .dynamicTypeSize(...DynamicTypeSize.accessibility2)
        .accessibilityIdentifier("pending-uploads")
        .padding(.bottom, 8 + (width == .regular ? GroupingPill.height : 0))
      }
      .transition(policy.reduced ? .opacity : .move(edge: .bottom).combined(with: .opacity))
    }
  }

  @ViewBuilder private func shown(in sheet: SpaceSheet) -> some View {
    switch sheet {
    case let .edit(space): EditSpaceScreen(EditSpaceModel(space) { await model.edit($0) }) { shell.say(tr(S.spaces_edit_success)) }
    case .link:
      LinkAlbumsScreen(spaces, space: model.id, folder: nil) { linkAlbums($0) }
    case .members:
      MembersScreen(spaces, MembersModel(model.id, spaces.ports)) { await leaveSpace() }
    }
  }

  // MARK: What is done

  private func prepare() {
    grid.onOpen = { [spaces, scene] key, rect in
      guard let view = scene.grid.view else { return }
      // What the viewer offers for this space, until it closes.
      spaces.viewed = scene.model
      spaces.hooks.open(key, rect, view, scene.model.id)
    }
    grid.onVanished = { [spaces] gone in spaces.hooks.vanished(gone) }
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
      shell.say(tr(error == nil ? S.space_cover_updated : S.errors_unable_to_update_space_cover))
    }
  }

  private func toggleTimeline() {
    let showing = !model.isShownInTimeline
    Task {
      if await model.toggleTimeline() != nil {
        Haptics.shared.play(.reject)
        shell.say(tr(S.space_album_timeline_update_failed))
      } else {
        shell.say(tr(showing ? S.spaces_added_to_timeline : S.spaces_removed_from_timeline))
      }
    }
  }

  /// Says what the server said, never before it has.
  private func linkAlbums(_ albums: [RemoteId]) {
    guard let port = spaces.ports.spaceAlbums, !albums.isEmpty else { return }
    Task {
      let result = await port.start(.link(model.id, albums: albums)).value
      if result.error != nil { Haptics.shared.play(.reject) }
      if let key = SpaceAlbumWords.key(.link, result) { shell.say(tr(key, ["count": .number(albums.count)])) }
    }
  }

  private func add(_ photos: [AssetRef]) {
    if photos.isEmpty { return }
    Task {
      let message = SpaceAddMessage(await model.add(photos))
      Haptics.shared.play(message.isDone ? .confirm : .reject)
      shell.say(message.text(tr))
    }
  }

  /// Says so once the server has; the page closes as the space goes (`closeGone`).
  private func leaveSpace() async -> AppError? {
    let name = model.space?.name ?? ""
    let error = await model.leave()
    if error == nil { shell.say(tr(S.spaces_leave_success, ["name": .text(name)])) }
    return error
  }

  private func leave() {
    Task {
      if await leaveSpace() != nil {
        Haptics.shared.play(.reject)
        shell.say(tr(S.spaces_leave_failed))
      }
    }
  }

  /// The page closes when the server has done it, and stays when it has not.
  private func finish(_ done: StringKey, _ failed: StringKey, _ run: @escaping () async -> AppError?) {
    Task {
      if await run() != nil {
        Haptics.shared.play(.reject)
        shell.say(tr(failed))
        return
      }
      shell.say(tr(done))
    }
  }

  /// Deleted or left here, deleted elsewhere, or the viewer taken out of it: it closes without asking anything again.
  private func closeGone() {
    if !model.isLeft { shell.say(tr(S.cmdk_toast_space_unavailable)) }
    sheet = nil
    picking = false
    choosingCover = false
    dismiss()
  }
}

/// The albums of a space, newest link first, with the editors' Link tile at the end (`space_albums_shelf.widget.dart`).
private struct SpaceAlbumsShelf: View {
  let spaces: SpacesFeature
  let model: SpacePageModel
  let canLink: Bool
  /// Its own sheet, where nobody gave a hook.
  let link: () -> Void
  @Environment(\.strings) private var tr

  var body: some View {
    VStack(alignment: .leading, spacing: 8) {
      HStack {
        Text(tr(S.space_albums_shelf_title, ["count": .number(model.albums.count)])).font(.title3.weight(.bold)).accessibilityAddTraits(.isHeader)
        Spacer()
        if !model.albums.isEmpty, let all = spaces.hooks.allAlbums {
          Button(tr(S.cleanup_see_all)) { all(model.id) }
            .font(.subheadline.weight(.semibold))
            .accessibilityIdentifier("all-albums")
        }
      }
      .padding(.horizontal, 18)
      ScrollView(.horizontal, showsIndicators: false) {
        // Lined up by the top: the link tile is as large as a cover, not as tall as a card with its two lines.
        LazyHStack(alignment: .top, spacing: 12) {
          ForEach(model.albums.prefix(Self.most)) { album in tile(album) }
          if canLink { linkTile(spaces.hooks.linkAlbum ?? { _ in link() }) }
        }
        .padding(.horizontal, 18)
      }
    }
    .padding(.top, 10)
  }

  static let most = 12

  /// Through the hook: the shelf is not under the page's navigation stack (`placeTop`).
  private func tile(_ album: SpaceAlbumCard) -> some View {
    Button { spaces.hooks.openAlbum?(model.id, album.id) } label: { card(album) }.buttonStyle(PressStyle()).modifier(TileWords(album: album))
  }

  private func card(_ album: SpaceAlbumCard) -> some View {
    VStack(alignment: .leading, spacing: 2) {
      PhotoCover(spaces.pictures.thumbs, album.cover, color: album.coverColor)
        .frame(width: 104, height: 104)
        .clipShape(.rect(cornerRadius: Corner.medium, style: .continuous))
        .overlay(alignment: .topTrailing) {
          if !album.showsInSpace { Image(systemName: "eye.slash").font(.caption.weight(.bold)).foregroundStyle(.white).padding(6) }
        }
      Text(album.name).font(.footnote.weight(.semibold)).lineLimit(1)
      Text(tr(S.space_album_photo_count, ["count": .number(album.photos)])).font(.caption).foregroundStyle(.secondary).lineLimit(1)
    }
    .frame(width: 104, alignment: .leading)
  }

  private func linkTile(_ link: @escaping (RemoteId) -> Void) -> some View {
    Button {
      link(model.id)
    } label: {
      VStack(spacing: 6) {
        Image(systemName: "link.badge.plus").font(.title2)
        Text(tr(model.albums.isEmpty ? S.space_albums_empty_editor_cta : S.link)).font(.footnote.weight(.semibold)).multilineTextAlignment(.center)
      }
      .foregroundStyle(.tint)
      .frame(width: 104, height: 104)
      .overlay { DashedOutline(corner: Corner.medium) }
    }
    .buttonStyle(PressStyle())
    .accessibilityIdentifier("link-album")
  }
}

private struct TileWords: ViewModifier {
  let album: SpaceAlbumCard
  @Environment(\.strings) private var tr

  func body(content: Content) -> some View {
    content
      .accessibilityElement(children: .combine)
      .accessibilityValue(album.showsInSpace ? "" : tr(S.space_albums_hidden_from_space_photos))
      .accessibilityIdentifier("space-album")
  }
}

/// What can be done with selected photos of a space until the actions bring their own bar.
private struct SpaceSelectionBar: View {
  let spaces: SpacesFeature
  let scene: SpaceScene
  @State private var removing: [RowKey]?
  @Environment(ShellContext.self) private var shell
  @Environment(\.strings) private var tr
  @Environment(\.motionPolicy) private var policy

  var body: some View {
    let model = scene.model
    VStack {
      Spacer()
      HStack(spacing: 0) {
        if spaces.hooks.addTo != nil { item(S.add_to_bottom_bar, "plus.rectangle.on.rectangle", model.status.context.isOnline ? .allowed : .offline) { add() } }
        item(S.remove_from_space, "rectangle.stack.badge.minus", model.access(.removePhotos)) { removing = Array(scene.chosen) }
        if scene.grid.selected == 1 { item(S.set_as_space_cover, "photo.badge.checkmark", model.access(.setCover)) { setCover() } }
      }
      .padding(.horizontal, 8)
      .frame(minHeight: 62)
      .glassEffect(.regular, in: .capsule)
      .padding(.horizontal, 20)
      .padding(.bottom, 4)
      .frame(maxWidth: 560)
    }
    .transition(policy.reduced ? .opacity : .move(edge: .bottom).combined(with: .opacity))
    .confirmationDialog(
      tr(S.remove_from_space), isPresented: Binding { removing != nil } set: { if !$0 { removing = nil } }, titleVisibility: .visible,
      presenting: removing
    ) { rows in
      Button(tr(S.remove), role: .destructive) { remove(rows) }
      Button(tr(S.cancel), role: .cancel) {}
    } message: { rows in
      Text(tr(S.remove_assets_shared_space_confirmation, ["count": .number(rows.count)]))
    }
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

  private func add() {
    let rows = Array(scene.chosen)
    Task {
      guard let photos = try? await spaces.ports.spaces.refs(rows), !photos.isEmpty else { return }
      spaces.hooks.addTo?(photos, scene.model.id) { scene.clearSelection() }
    }
  }

  private func setCover() {
    guard let row = scene.chosen.first else { return }
    Task {
      let error = await scene.model.setCover(row)
      if error == nil { scene.clearSelection() } else { Haptics.shared.play(.reject) }
      shell.say(tr(error == nil ? S.space_cover_updated : S.errors_unable_to_update_space_cover))
    }
  }

  /// What stays in it through an album or a library is said, and stays selected (`space_removal.dart`).
  private func remove(_ rows: [RowKey]) {
    Task {
      let removal = await scene.model.remove(rows)
      if removal.error == nil, removal.kept == 0 { scene.clearSelection() }
      if removal.error != nil || removal.kept > 0 { Haptics.shared.play(.reject) }
      shell.say(removalText(removal, tr))
    }
  }
}

/// A button of the bar leaves the moment search opens: it slides and fades, and the glass it shares closes up with it. The keyboard is
/// made in that same moment and holds up everything drawn by the app, the bar's own change too, which came late and all at once. So
/// both move on Core Animation, over the bar's own layers, and the glass is held there until the bar has caught up. What is not
/// found is left to the bar.
@MainActor private final class BarButtonExit {
  private static let key = "exit"
  private weak var button: UIView?
  /// A picture of the button on the same glass, for when the bar takes the real one off before it has left.
  private var ghost: UIView?
  private var glass: (kind: AnyClass, whole: CGRect, exit: CAAnimation)?
  /// The buttons that stay, and where they stand on the bar.
  private var staying: [(button: UIView, middle: CGPoint)] = []
  private weak var bar: UIView?
  private var link: UIUpdateLink?
  private var run = 0

  func run(_ identifier: String, near view: UIView?, policy: MotionPolicy, then: @escaping () -> Void) {
    undo()
    var next: UIResponder? = view
    while let responder = next, !(responder is UINavigationController) { next = responder.next }
    guard let bar = (next as? UINavigationController)?.navigationBar,
      let button = Self.controls(in: bar).first(where: { $0.accessibilityIdentifier == identifier })
    else { return then() }
    self.bar = bar
    self.button = button
    ghost = Self.ghost(of: button, in: bar)
    let leading = bar.effectiveUserInterfaceLayoutDirection == .leftToRight
    let slide = LayerMotion.fade("transform.translation.x", from: 0, Motion.quick)
    slide.toValue = policy.reduced ? 0 : leading ? 24 : -24
    let fade = LayerMotion.fade(from: 1, Motion.quick)
    fade.toValue = 0
    for case let view? in [button, ghost?.subviews.first] { view.layer.add(Self.exit([fade, slide], Motion.quick), forKey: Self.key) }
    if !policy.reduced { closeUp(button, in: bar) }
    // In the same turn as the rest of the bar's change, so that all of it is laid out once, for the bar as it will be.
    then()
    if link == nil { release(after: 3) }
  }

  private func release(after seconds: Double) {
    let run = run
    DispatchQueue.main.asyncAfter(deadline: .now() + seconds) { [weak self] in
      if let self, self.run == run { release() }
    }
  }

  /// A picture of the button in its place, on the glass it shares.
  private static func ghost(of button: UIView, in bar: UIView) -> UIView? {
    guard let shared = shared(by: button, in: bar) else { return nil }
    let ghost = UIView(frame: button.convert(button.bounds, to: shared))
    ghost.isUserInteractionEnabled = false
    ghost.isHidden = true
    let holder = UIView(frame: ghost.bounds)
    ghost.addSubview(holder)
    for image in images(in: button) {
      let copy = UIImageView(image: image.image)
      copy.preferredSymbolConfiguration = image.preferredSymbolConfiguration
      copy.contentMode = image.contentMode
      copy.tintColor = image.tintColor
      copy.frame = image.convert(image.bounds, to: button)
      holder.addSubview(copy)
    }
    guard !holder.subviews.isEmpty else { return nil }
    shared.addSubview(ghost)
    return ghost
  }

  /// The view of the glass the button shares with others.
  private static func shared(by button: UIView, in bar: UIView) -> UIView? {
    var shared = button.superview
    while let view = shared, view !== bar, controls(in: view).count < 2 { shared = view.superview }
    return shared === bar ? nil : shared
  }

  private static func images(in view: UIView) -> [UIImageView] {
    if let image = view as? UIImageView, image.image != nil { return [image] }
    return view.subviews.flatMap { images(in: $0) }
  }

  /// Search closed. The bar may bring the same button back.
  func undo() {
    run += 1
    release()
  }

  /// The glass shrinks by the button's room, from the button's side.
  private func closeUp(_ button: UIView, in bar: UIView) {
    guard let shared = Self.shared(by: button, in: bar) else { return }
    let whole = shared.convert(shared.bounds, to: bar), slot = button.convert(button.bounds, to: bar)
    let others = Self.controls(in: shared).filter { $0 !== button }.map { $0.convert($0.bounds, to: bar) }
    let isLeft = others.allSatisfy { $0.midX > slot.midX }
    guard let edge = isLeft ? others.map(\.minX).min() : others.map(\.maxX).max(),
      let layer = Self.leaves(of: bar.layer).first(where: { Self.isClose($0.convert($0.bounds, to: bar.layer), whole) })
    else { return }
    let room = isLeft ? edge - slot.minX : slot.maxX - edge
    let width = LayerMotion.fade("bounds.size.width", from: whole.width, Motion.base)
    width.toValue = whole.width - room
    let x = LayerMotion.fade("position.x", from: layer.position.x, Motion.base)
    x.toValue = layer.position.x + (isLeft ? room * (1 - layer.anchorPoint.x) : -room * layer.anchorPoint.x)
    let height = LayerMotion.fade("bounds.size.height", from: layer.bounds.height, Motion.base)
    height.toValue = layer.bounds.height
    let y = LayerMotion.fade("position.y", from: layer.position.y, Motion.base)
    y.toValue = layer.position.y
    let exit = Self.exit([width, x, height, y], Motion.base)
    glass = (type(of: layer), whole, exit)
    staying = Self.controls(in: shared).filter { $0 !== button }.map { ($0, $0.convert(CGPoint(x: $0.bounds.midX, y: $0.bounds.midY), to: bar)) }
    if let ghost { staying.append((ghost, ghost.convert(CGPoint(x: ghost.bounds.midX, y: ghost.bounds.midY), to: bar))) }
    hold()
    // The bar draws its glass anew as it changes: held again before each frame goes out.
    let link = UIUpdateLink(view: bar)
    link.addAction(to: .beforeCATransactionCommit) { [weak self] _, _ in self?.hold() }
    link.requiresContinuousUpdates = true
    link.isEnabled = true
    self.link = link
  }

  private func hold() {
    guard let glass, let bar else { return }
    // What the bar changes for this frame is in place first.
    bar.layoutIfNeeded()
    for layer in Self.leaves(of: bar.layer) where type(of: layer) == glass.kind {
      if let running = layer.animation(forKey: Self.key) {
        // A glass drawn anew goes on from where this one was.
        if glass.exit.beginTime == 0, running.beginTime > 0 { glass.exit.beginTime = running.beginTime }
        continue
      }
      let frame = layer.convert(layer.bounds, to: bar.layer)
      if frame.midX > glass.whole.minX, frame.midX < glass.whole.maxX { layer.add(glass.exit, forKey: Self.key) }
    }
    // The first keyboard can hold the bar up for over a second: the time left counts from its change, which takes the button off.
    if button?.window == nil, let ghost, ghost.isHidden {
      ghost.isHidden = false
      release(after: 0.8)
    }
    // The bar swells what is on the glass as it changes: the buttons that stay stand still.
    for (button, middle) in staying {
      guard let holder = button.superview, holder.bounds.width > 0, button.window != nil else { continue }
      let shown = holder.convert(holder.bounds, to: bar), scale = shown.width / holder.bounds.width
      guard scale > 0 else { continue }
      let now = holder.convert(button.center, to: bar)
      button.transform = CGAffineTransform(translationX: (middle.x - now.x) / scale, y: (middle.y - now.y) / scale).scaledBy(x: 1 / scale, y: 1 / scale)
    }
  }

  private func release() {
    link?.isEnabled = false
    link = nil
    if let bar, glass != nil { Self.leaves(of: bar.layer).forEach { $0.removeAnimation(forKey: Self.key) } }
    glass = nil
    button?.layer.removeAnimation(forKey: Self.key)
    button = nil
    ghost?.removeFromSuperview()
    ghost = nil
    staying.forEach { $0.button.transform = .identity }
    staying = []
  }

  private static func exit(_ parts: [CAAnimation], _ seconds: Double) -> CAAnimation {
    let exit = CAAnimationGroup()
    exit.animations = parts
    exit.duration = seconds
    exit.timingFunction = CAMediaTimingFunction(name: .easeInEaseOut)
    exit.fillMode = .both
    exit.isRemovedOnCompletion = false
    return exit
  }

  private static func isClose(_ a: CGRect, _ b: CGRect) -> Bool {
    abs(a.minX - b.minX) < 1 && abs(a.width - b.width) < 1 && abs(a.height - b.height) < 1
  }

  private static func controls(in view: UIView) -> [UIView] {
    view is UIControl ? [view] : view.subviews.flatMap { controls(in: $0) }
  }

  private static func leaves(of layer: CALayer) -> [CALayer] {
    guard let inner = layer.sublayers, !inner.isEmpty else { return [layer] }
    return inner.flatMap { leaves(of: $0) }
  }
}

#endif
