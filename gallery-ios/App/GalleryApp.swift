import CoreAPI
import CoreBackup
import CoreHTTP
import CoreModel
import CoreREST
import FeatureConnect
import FeatureSettings
import FeatureShell
import GalleryStrings
import ShareHandOver
import SwiftUI
import Synchronization
import UIDesign
import UIMotion
import UserNotifications

/// Wires everything; the only place that sees implementations.
@main
struct GalleryApp: App {
  @UIApplicationDelegateAdaptor(AppDelegate.self) private var delegate
  @State private var base: AppBase
  @State private var startup: Startup<AppCore>
  @State private var language: AppLanguage
  @Environment(\.scenePhase) private var phase

  init() {
    let language = AppLanguage()
    _language = State(initialValue: language)
    let base = AppBase(strings: language.strings)
    // Before launching ends, or the system never hands the app its tasks, nor the answer to a notification that launched it.
    base.system.register()
    base.notices.register()
    UNUserNotificationCenter.current().delegate = NoticeDelegate.shared
    _base = State(initialValue: base)
    let startup = Startup(
      saysLocked: { $0 as? VaultError == .locked }, isUnlocked: { UIApplication.shared.isProtectedDataAvailable },
      onFailure: { base.log.error("start", "failed", $0) }, clear: { try base.clear() }
    ) { try await AppCore(base) }
    _startup = State(initialValue: startup)
    // A launch in the background brings no screen up to start it: the system's tasks and its uploads wait for the core.
    let start: @Sendable () -> Void = { Task { @MainActor in startup.start() } }
    base.system.whenNeeded(start)
    AppDelegate.whenNeeded(start)
    NoticeDelegate.shared.whenNeeded(start)
  }

  var body: some Scene {
    WindowGroup {
      RootView(base: base, startup: startup, language: language)
        .environment(\.strings, language.strings)
        .environment(\.locale, language.locale.locale)
        .environment(\.layoutDirection, language.locale.isRightToLeft ? .rightToLeft : .leftToRight)
        .onAppear { startup.start() }
        .onReceive(NotificationCenter.default.publisher(for: UIApplication.protectedDataDidBecomeAvailableNotification)) { _ in startup.unlocked() }
    }
    .onChange(of: phase, initial: true) {
      // Some seconds to hand over what is on its way, asked before the backup in front stops.
      if phase == .background { base.system.left() }
      // A system sheet in front leaves the screen up.
      base.foreground.set(phase != .background)
      if phase == .active { startup.unlocked() }
    }
  }
}

private struct RootView: View {
  let base: AppBase
  let startup: Startup<AppCore>
  let language: AppLanguage
  @SceneStorage("connect") private var saved = ""

  /// As the log has it: it is shown, copied and shared.
  private func text(_ error: any Error) -> String { base.redactor.redact("\(error)") }

  var body: some View {
    switch startup.state {
    // As the launch screen.
    case .starting: Color(.systemBackground).ignoresSafeArea()
    case let .failed(error):
      StartupFailureScreen(
        startupProblem(error), failure: text(error),
        log: SharedText(name: "gallery-log.txt") { [log = base.log, reports = base.reports] in
          await reports.export(after: log.export(about: ["start failed: \(text(error))"] + AppBase.about()))
        },
        retry: startup.start, copy: { UIPasteboard.general.string = text(error) },
        clear: {
          saved = ""
          startup.clear()
        }
      )
    case let .ready(core): ReadyView(core: core, language: language)
    }
  }
}

/// The first screen, which the session decides, and the settings above it.
private struct ReadyView: View {
  let core: AppCore
  let language: AppLanguage
  @State private var session: SessionState
  @State private var link: ServerLink?
  @State private var hasSpaces: Bool
  @State private var look: AppSettings
  @State private var connect: ConnectModel?
  @State private var main: MainModel?
  /// What `main` is made by: one per session, gone at its end.
  @State private var mains = PerSession<MainModel>()
  @State private var pending = PendingLink()
  @State private var settingsPath: [Route]?
  @State private var isShowingWhatsNew = false
  @State private var sharing: SharingWiring
  /// Where a tapped notification leads, until there is a main screen to go there.
  @State private var noticeRoute: Route?
  @State private var isShowingUnavailable = false
  @State private var isShowingNoticeCard = false
  @SceneStorage("connect") private var savedConnect = ""
  @SceneStorage("main") private var savedMain = ""
  @SceneStorage("link") private var savedLink = ""
  @Environment(\.horizontalSizeClass) private var width

  init(core: AppCore, language: AppLanguage) {
    self.core = core
    self.language = language
    _session = State(initialValue: core.sessions.state.value)
    _link = State(initialValue: core.connection.link.value)
    _hasSpaces = State(initialValue: core.facts.state.value.capabilities.contains(.sharedSpaces))
    _look = State(initialValue: core.appSettings.value)
    _sharing = State(initialValue: SharingWiring(core))
  }

  private var active: Session? { if case let .active(session) = session { session } else { nil } }
  private static func isActive(_ state: SessionState) -> Bool { if case .active = state { true } else { false } }
  private var isExpired: Bool { if case .expired = session { true } else { false } }

  /// The settings' page of the bar, while somebody is signed in.
  private var barPage: (@MainActor () -> AnyView)? {
    guard active != nil, let main else { return nil }
    let settings = core.appSettings
    return { AnyView(BarScreen(settings, bar: main.nav.bar)) }
  }

  var body: some View {
    let accent = Accent.named(look.accent.rawValue)
    Group {
      if let active, let main {
        MainView(main: main, session: active, language: language, openSettings: { settingsPath = $0 }) { now in
          savedMain = (try? JSONEncoder().encode(now)).map { String(decoding: $0, as: UTF8.self) } ?? ""
        }
        // Another account, or another language, is another app.
        .id("\(active.generation) \(language.locale.tag)")
      } else if active == nil, let connect {
        ConnectScreen(
          ConnectFrame(appName: AppBase.name, version: AppBase.version, expired: isExpired), connect, openSettings: { settingsPath = [] }
        )
      } else {
        // Something has to be there to appear.
        Color(.systemBackground).ignoresSafeArea()
      }
    }
    .sheet(isPresented: Binding { settingsPath != nil } set: { if !$0 { settingsPath = nil } }) {
      SettingsScreen(
        core.settings, server: link?.address ?? connect?.address ?? "", language: language, hasSpaces: active != nil && hasSpaces,
        bar: barPage,
        isSignedIn: active != nil, path: settingsPath ?? []
      ) { settingsPath = nil }
      .modifier(Look(accent: accent, settings: look))
    }
    .modifier(Look(accent: accent, settings: look))
    .environment(\.accent, accent)
    .environment(\.isColorful, look.colorful)
    .onAppear {
      sharing.start()
      if !savedLink.isEmpty { receive(savedLink) }
      makeConnect()
      makeMain()
    }
    .onChange(of: session) { old, new in
      // A sign-in, not a session that was there at the start.
      if case .active = new, !Self.isActive(old) { WhatsNew.decide(core.appSettings, signedInNow: true) }
      makeMain()
    }
    .onChange(of: main == nil, initial: true) {
      // Once per batch, over the photos; never right after a sign-in.
      if main != nil, WhatsNew.decide(core.appSettings, signedInNow: false) { isShowingWhatsNew = true }
    }
    .sheet(isPresented: $isShowingWhatsNew) { WhatsNewSheet().modifier(Look(accent: accent, settings: look)) }
    // What was opened in the app, and what was shared and failed.
    .sheet(isPresented: Binding { sharing.isShowing && !isShowingWhatsNew } set: { if !$0 { sharing.dismissed() } }) {
      SharePage(model: sharing.page, strings: language.strings).modifier(Look(accent: accent, settings: look))
    }
    .onChange(of: language.locale) {
      makeMain(again: true)
      core.widgets?.speak(language.strings)
    }
    .onOpenURL { url in
      // "Open in" hands over a file; everything else is a link.
      if url.isFileURL { sharing.open(url) } else { receive(url.absoluteString) }
    }
    .task { for await now in core.sessions.state.values() { session = now } }
    .task { for await now in core.connection.link.values() { link = now } }
    .task { for await now in core.facts.state.values() { hasSpaces = now.capabilities.contains(.sharedSpaces) } }
    .task { for await now in core.appSettings.state.values() { look = now } }
    .task { for await opening in NoticeDelegate.shared.openings() { opened(opening) } }
    // Once, over the photos, for an install that allowed notifications before Gallery's own came.
    .task(id: main == nil) { if main != nil, await NoticeCard.due(core) { isShowingNoticeCard = true } }
    .alert(
      language.strings(S.notify_card_title),
      isPresented: Binding { isShowingNoticeCard && !isShowingWhatsNew && !sharing.isShowing } set: { if !$0 { isShowingNoticeCard = false } }
    ) {
      Button(language.strings(S.notify_card_manage)) { settingsPath = [.notificationSettings] }
      Button(language.strings(S.close), role: .cancel) {}
    } message: {
      Text(language.strings(S.notify_card_body))
    }
    .alert(language.strings(S.notify_unavailable), isPresented: $isShowingUnavailable) {
      Button(language.strings(S.ok), role: .cancel) {}
    }
  }

  /// A notification was opened: where it leads, once somebody is signed in and the main screen is up.
  private func opened(_ opening: NoticeOpening) {
    switch opening {
    case let .route(route): if active != nil, main != nil { follow(route) } else { noticeRoute = route }
    case .unavailable: isShowingUnavailable = true
    case .app, .none: break
    }
  }

  private func makeConnect() {
    guard connect == nil else { return }
    let kept = try? JSONDecoder().decode(ConnectModel.Saved.self, from: Data(savedConnect.utf8))
    connect = ConnectModel(core.signIn, speaks: AppBase.spoken, saved: kept ?? .init(), kept: core.appSettings) { now in
      savedConnect = (try? JSONEncoder().encode(now)).map { String(decoding: $0, as: UTF8.self) } ?? ""
    }
  }

  /// Its sign-in is the account's: the next one gets everything new.
  private func makeMain(again: Bool = false) {
    guard let active else {
      // Whoever signs in next does not find the last one's place.
      if main != nil, !isExpired { savedMain = "" }
      main = nil
      mains.end()
      return
    }
    if main != nil, main?.session == active, !again { return }
    let kept = again ? main?.saved(active) : try? JSONDecoder().decode(MainModel.Saved.self, from: Data(savedMain.utf8))
    // The last account's models go before the next one's are made.
    main = nil
    main = mains.update(active, again: again) { session in
      MainModel(core, session, strings: language.strings, isWide: width == .regular, saved: kept ?? .init())
    }
    if let route = pending.signedIn() { follow(route) }
    if let route = noticeRoute {
      noticeRoute = nil
      follow(route)
    }
    savedLink = ""
  }

  private func receive(_ link: String) {
    if let route = pending.receive(link, signedIn: active != nil, server: core.sessions.secret?.endpoint) { follow(route) }
    savedLink = pending.waiting == nil ? "" : link
  }

  private func follow(_ route: Route) {
    switch route {
    case .settings: settingsPath = []
    case .logs, .preferenceSettings, .gridSettings, .languageSettings, .advancedSettings, .networkingSettings, .viewerSettings, .notificationSettings,
      .syncStatus, .whatsNew:
      settingsPath = [route]
    case let .memory(id): if let main { Task { await main.features.memories.follow(id) } }
    // In an album, the album's page under it; alone, it waits for the first sync after a sign-in (35's widgets).
    case let .asset(id, album):
      if let album { main?.features.openLinked(id, album: album) } else if let main { Task { await main.openPhoto(id) } }
    // Only where the album has its activity on (e).
    case let .albumActivity(id):
      if let main {
        Task {
          if await main.features.album(id)?.album.isActivityEnabled == true { main.nav.open(route) }
        }
      }
    default: if Registry.hasPage(route) { main?.nav.open(route) }
    }
  }
}

/// Theme and accent, of a window and of each sheet over it.
private struct Look: ViewModifier {
  let accent: Accent
  let settings: AppSettings

  func body(content: Content) -> some View {
    content
      .tint(accent.color)
      .preferredColorScheme(settings.theme == .system ? nil : settings.theme == .dark ? .dark : .light)
  }
}

/// What the system tells the app outside its scene: a background session's uploads ended while it was not running, the
/// backup's or a share's.
final class AppDelegate: NSObject, UIApplicationDelegate {
  private nonisolated static let uploads = Slot<SystemBackgroundUploads>()
  private nonisolated static let waiting = Slot<@Sendable () -> Void>()
  private nonisolated static let shared = Slot<SharedUploads>()
  private nonisolated static let sharesWaiting = Mutex<[(String, @Sendable () -> Void)]>([])
  private nonisolated static let start = Slot<@Sendable () -> Void>()

  /// What builds the core when the system wakes the app for its uploads before any screen did (without it
  /// nothing did, so after the app had been ended the system's wake-up was never answered and nothing more was handed over).
  nonisolated static func whenNeeded(_ call: @escaping @Sendable () -> Void) { start.set(call) }

  func application(
    _ application: UIApplication, handleEventsForBackgroundURLSession identifier: String, completionHandler: @escaping () -> Void
  ) {
    nonisolated(unsafe) let handler = completionHandler
    let done: @Sendable () -> Void = { DispatchQueue.main.async { handler() } }
    if let share = ShareSender.share(of: identifier, Bundle.main.bundleIdentifier ?? "") {
      if let shared = Self.shared.value {
        Task { await shared.woken(share, done) }
      } else {
        Self.sharesWaiting.withLock { $0.append((share, done)) }
        Self.start.value?()
      }
      return
    }
    if let uploads = Self.uploads.value {
      uploads.woken(done)
    } else {
      Self.waiting.set(done)
      Self.start.value?()
    }
  }

  /// Once the core is up: what woke the app for a share before is taken up now.
  nonisolated static func connect(_ shared: SharedUploads) {
    Self.shared.set(shared)
    let waiting = sharesWaiting.withLock { waiting in
      defer { waiting = [] }
      return waiting
    }
    for (share, done) in waiting { Task { await shared.woken(share, done) } }
  }

  /// Once the core is up. What woke the app before is answered by the uploads now.
  nonisolated static func connect(_ uploads: SystemBackgroundUploads) {
    Self.uploads.set(uploads)
    if let done = waiting.value { uploads.woken(done) }
  }
}
