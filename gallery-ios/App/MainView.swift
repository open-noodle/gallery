import CoreAPI
import CoreModel
import CoreREST
import FeaturePhotos
import FeatureSettings
import FeatureShell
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

  /// What is kept for a process that ends in the background.
  struct Saved: Codable {
    var nav = ShellModel.Saved()
    var photos: TimelineModel.Saved?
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
      hasSpaces: core.facts.state.value.capabilities.contains(.sharedSpaces), readOnly: settings.readOnly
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
    var known = nav.bar
    known.registered = Set(Registry.tabs(self).map(\.place))
    nav.set(known)
  }

  func saved(_ session: Session) -> Saved { Saved(nav: nav.saved, photos: photos.saved, account: "\(session.account.local)") }

  /// Until it is cancelled.
  func run() async {
    await withTaskGroup(of: Void.self) { group in
      group.addTask { await self.account.run() }
      group.addTask { for await now in self.core.appSettings.state.values() { await self.set(now) } }
      group.addTask { for await now in self.core.facts.state.values() { await self.set(now.capabilities) } }
      group.addTask { for await now in self.core.library.keeper.status.values() { await self.set(now) } }
    }
  }

  private func set(_ settings: AppSettings) {
    if shell.readOnly != settings.readOnly { shell.readOnly = settings.readOnly }
    Haptics.shared.isOn = settings.haptics
    var bar = nav.bar
    bar.spacesInBar = settings.spacesInBar
    nav.set(bar)
  }

  private func set(_ loading: LibraryLoading?) { if self.loading != loading { self.loading = loading } }

  private func set(_ capabilities: Capabilities) {
    var bar = nav.bar
    bar.hasSpaces = capabilities.contains(.sharedSpaces)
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
    @Bindable var shell = main.shell
    ShellView(main.nav, tabs: Registry.tabs(main), destinations: Registry.destinations(main))
      .sheet(isPresented: $shell.isAccountOpen) {
        AccountSheet(main.account, rows: Registry.accountRows(main), links: Registry.links) { path in
          // One sheet at a time: the one that is open goes first.
          DispatchQueue.main.async { openSettings(path) }
        }
        .environment(main.shell)
      }
      .environment(main.shell)
      .environment(main.stage)
      .task { await main.run() }
      .onAppear { main.openSettings = openSettings }
      .onChange(of: main.account.person, initial: true) { _, now in main.shell.person = now }
      .onChange(of: main.account.isOffline, initial: true) { _, now in main.shell.isOffline = now }
      .onChange(of: main.account.isSyncing, initial: true) { _, now in main.shell.isSyncing = now }
      .onChange(of: phase) { if phase != .active { keep(main.saved(session)) } }
  }
}
