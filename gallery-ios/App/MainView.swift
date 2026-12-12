import CoreAPI
import CoreDB
import CoreModel
import CoreREST
import FeatureActions
import FeatureAlbums
import FeatureBackup
import FeatureMemories
import FeaturePhotos
import FeatureSearch
import FeatureSettings
import FeatureShell
import FeatureSpaces
import GalleryImages
import GalleryStrings
import SwiftUI
import UIDesign
import UIMotion
import UITimeline

/// Everything on screen while one account is signed in.
@MainActor @Observable
final class MainModel {
  let shell = ShellContext()
  let stage = GridStage()
  let nav: ShellModel
  let account: AccountModel
  let photos: PhotosPage
  /// The library's thumbnails on this device.
  private(set) var loading: LibraryLoading?
  @ObservationIgnored let strings: Strings
  @ObservationIgnored var openSettings: ([Route]) -> Void = { _ in }
  @ObservationIgnored let core: AppCore
  @ObservationIgnored let session: Session
  @ObservationIgnored let pictures: GridPictures
  /// Made last: it hooks into all of the above.
  @ObservationIgnored private(set) var features: Features!

  /// What is kept for a process that ends in the background.
  struct Saved: Codable {
    var nav = ShellModel.Saved()
    var photos: TimelineModel.Saved?
    var albums: AlbumsFeature.Saved?
    var spaces: SpacesFeature.Saved?
    var memories: MemoriesModel.Saved?
    /// Whose it is: rows of one account mean nothing to another.
    var account = ""
  }

  init(_ core: AppCore, _ session: Session, strings: Strings, isWide: Bool, saved: Saved) {
    self.core = core
    self.session = session
    self.strings = strings
    let isMine = saved.account == "\(session.account.local)"
    let settings = core.appSettings.value
    let bar = ShellBar(
      registered: [.photos], isWide: isWide, spacesInBar: settings.spacesInBar,
      hasSpaces: core.facts.state.value.capabilities.contains(.sharedSpaces),
      hasTrash: core.facts.state.value.capabilities.contains(.trash), readOnly: settings.readOnly,
      chosen: Self.chosen(settings.bar), chosenWide: Self.chosen(settings.barWide)
    )
    nav = ShellModel(bar, saved: isMine ? saved.nav : ShellModel.Saved())
    account = AccountModel(AccountPorts(
      account: core.account, facts: core.facts.state, link: core.connection.link, sync: core.sync, signedIn: core.sessions.secret?.user,
      appVersion: AppBase.version, speaks: AppBase.speaks,
      approveNetwork: { network in _ = await core.connection.approveNetwork(session, network) },
      signOut: { await core.signIn.signOut() }
    ))
    pictures = GridPictures(core.library.catalog, core.library.pictures)
    photos = PhotosPage(
      PhotosModel(PhotosPorts(
        core.library.timelines, settings: core.appSettings, sync: core.sync.status, link: core.connection.link, device: core.library.device
      )),
      pictures, strings: strings
    )
    if isMine, let place = saved.photos { photos.restore(place) }
    shell.readOnly = settings.readOnly
    shell.onReadOnly = { [weak shell, core, strings] on in
      core.appSettings.change { $0.readOnly = on }
      shell?.say(strings(on ? S.readonly_mode_enabled : S.readonly_mode_disabled))
    }
    features = Features(core, session, self)
    if isMine {
      if let albums = saved.albums { features.albums.restore(albums) }
      if let spaces = saved.spaces { features.spaces.restore(spaces) }
      if let memories = saved.memories { features.memories.restore(memories) }
    }
    var known = nav.bar
    known.registered = Set(Registry.tabs(self).map(\.place))
    nav.set(known)
    Task { [downloads = core.downloads] in await downloads.begin(session) }
  }

  /// Where a photo stands: in the Photos tab, or in the one space the viewer has it through (`view_in_timeline_action.dart`).
  func showInTimeline(_ row: ViewerRow) async {
    if let asset = row.ref.remote, row.owner != session.account.userId,
      let space = try? await DatabaseViewerLibrary(core.db).space(with: asset, for: session.account.userId)
    {
      return openSpace(space, at: row.ref.row)
    }
    showInPhotos(row.ref.row)
  }

  func openSpace(_ space: RemoteId, at key: RowKey) {
    // "View in timeline" ends the search: the photo is shown among the page's own (search spec 6.2).
    nav.endSearch()
    features.spaces.aim(space, at: key)
    nav.open(.space(space), in: nav.bar.places.contains(.spaces) ? .spaces : .library)
  }

  /// All of them, at this photo.
  func showInPhotos(_ key: RowKey) {
    // "View in timeline" ends the search: the photo is shown among the page's own (search spec 6.2).
    nav.endSearch()
    if nav.place != .photos { nav.select(.photos) }
    nav.paths[.photos] = []
    // Personal or Spaces alone may leave it out.
    if photos.model.view != .both { photos.model.choose(.both) }
    photos.grid.go(.all)
    Task { [grid = photos.grid] in
      // The list of both may still be read.
      for _ in 0..<20 {
        if let i = grid.index.find(key) { return grid.view?.jump(i) }
        try? await Task.sleep(for: .milliseconds(100))
      }
    }
  }

  /// A photo's link, such as a widget's (35.5): the Photos tab at it, and the photo open. One that is not in the timeline (an album's
  /// of somebody else, an archived one) leaves the timeline where it is.
  func openPhoto(_ id: RemoteId) async {
    // Right after a sign-in the photo arrives with the first sync.
    var found: RowKey?
    for _ in 0..<60 {
      found = try? await core.library.timelines.row(of: id)
      if found != nil || Task.isCancelled { break }
      try? await Task.sleep(for: .milliseconds(500))
    }
    guard let key = found else { return }
    showInPhotos(key)
    for _ in 0..<30 {
      if let view = photos.grid.view, let rect = view.rect(key) { return photos.hooks.open(key, rect, view) }
      try? await Task.sleep(for: .milliseconds(100))
    }
  }

  func saved(_ session: Session) -> Saved {
    Saved(
      nav: nav.saved, photos: photos.saved, albums: features.albums.saved, spaces: features.spaces.saved,
      memories: features.memories.saved, account: "\(session.account.local)"
    )
  }

  /// Until it is cancelled.
  func run() async {
    await withTaskGroup(of: Void.self) { group in
      group.addTask { await self.account.run() }
      group.addTask { for await now in self.core.appSettings.state.values() { await self.set(now) } }
      group.addTask { for await now in self.core.facts.state.values() { await self.set(now.capabilities) } }
      group.addTask { for await now in self.core.library.keeper.status.values() { await self.set(now) } }
      group.addTask { await self.features.backup.follow() }
      group.addTask { await self.features.cleanup.follow() }
    }
  }

  private func set(_ settings: AppSettings) {
    if shell.readOnly != settings.readOnly { shell.readOnly = settings.readOnly }
    Haptics.shared.isOn = settings.haptics
    var bar = nav.bar
    bar.spacesInBar = settings.spacesInBar
    bar.chosen = Self.chosen(settings.bar)
    bar.chosenWide = Self.chosen(settings.barWide)
    nav.set(bar)
  }

  /// The places the user put in the bar; one this version does not know is left out.
  private static func chosen(_ names: [String]?) -> [ShellPlace]? { names.map { $0.compactMap(ShellPlace.init(rawValue:)) } }

  /// Once the probe found cleanup, it may have a place in the bar.
  func set(hasCleanup: Bool) {
    var bar = nav.bar
    bar.hasCleanup = hasCleanup
    nav.set(bar)
  }

  private func set(_ loading: LibraryLoading?) { if self.loading != loading { self.loading = loading } }

  private func set(_ capabilities: Capabilities) {
    var bar = nav.bar
    bar.hasSpaces = capabilities.contains(.sharedSpaces)
    bar.hasTrash = capabilities.contains(.trash)
    nav.set(bar)
  }
}

struct MainView: View {
  let main: MainModel
  let session: Session
  let language: AppLanguage
  let openSettings: ([Route]) -> Void
  let keep: (MainModel.Saved) -> Void
  @Environment(\.scenePhase) private var phase

  var body: some View {
    ShellView(main.nav, tabs: Registry.tabs(main), destinations: Registry.destinations(main)) { [stage = main.stage, model = main.features.searchSession] session in
      // The open search over its page, whose grid it shows its results in (search spec 6.1).
      AnyView(SearchOverlay(model, session: session, grid: session.flatMap { stage.grid(of: $0.place) }))
    } listSearch: { [model = main.features.listSearch] open, shown in
      // A list's search at the bottom of its list (search spec 6.9).
      AnyView(ListSearchOverlay(model, route: open?.route, shown: shown))
    }
      .sheet(isPresented: Binding { main.shell.isAccountOpen } set: { main.shell.isAccountOpen = $0 }) {
        AccountSheet(main.account, rows: Registry.accountRows(main), links: Registry.links) { path in
          // One sheet at a time: the one that is open goes first.
          DispatchQueue.main.async { openSettings(path) }
        }
        .environment(main.shell)
      }
      .overlay { FlightOverlay(main.features.flights).ignoresSafeArea().allowsHitTesting(false) }
      .overlay { MemoryOverlay(main.features.memories) }
      .task { await main.features.memories.run() }
      .environment(main.shell)
      .environment(main.stage)
      .task { await main.run() }
      .onAppear {
        main.openSettings = openSettings
        main.features.attach(Sheets.keyWindow()?.windowScene)
        // As the account sheet's backup row opens it: after the sheet has gone, one sheet at a time.
        main.shell.openBackup = { [weak main] in
          DispatchQueue.main.asyncAfter(deadline: .now() + 0.5) { main?.features.showBackup() }
        }
      }
      .onChange(of: main.features.backup.said, initial: true) { _, said in
        main.shell.backupTrouble = main.strings.backupTrouble(said, now: main.features.backup.situation.now)
      }
      .onChange(of: main.account.person, initial: true) { _, now in main.shell.person = now }
      .onChange(of: main.account.isOffline, initial: true) { _, now in main.shell.isOffline = now }
      .onChange(of: main.account.isSyncing, initial: true) { _, now in main.shell.isSyncing = now }
      .onChange(of: main.features.cast.isCasting, initial: true) { _, now in main.shell.isCasting = now }
      // Cleanup may have a place in the bar, so its probe runs at the start, not only when the Library opens.
      .task { await main.features.cleanupEntry.refresh() }
      .onChange(of: main.features.cleanupEntry.isShown, initial: true) { _, now in main.set(hasCleanup: now) }
      .onChange(of: mark(main.features.backup.said)?.shown, initial: true) { _, now in main.shell.backup = now ?? .unknown }
      .onChange(of: phase) {
        if phase != .active { keep(main.saved(session)) }
        if phase == .active { main.features.memories.refresh() }
      }
  }
}
