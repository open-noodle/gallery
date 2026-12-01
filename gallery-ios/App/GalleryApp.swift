import CoreAPI
import CoreHTTP
import CoreModel
import CoreREST
import FeatureConnect
import FeatureSettings
import Observation
import SwiftUI
import UIDesign

/// Wires everything; the only place that sees implementations (spec 4.1).
@main
struct GalleryApp: App {
  @State private var startup = Startup()
  @Environment(\.scenePhase) private var phase

  var body: some Scene {
    WindowGroup {
      RootView(startup: startup)
        .onAppear { startup.start() }
        .onReceive(NotificationCenter.default.publisher(for: UIApplication.protectedDataDidBecomeAvailableNotification)) { _ in startup.unlocked() }
    }
    .onChange(of: phase, initial: true) {
      // A system sheet in front leaves the screen up.
      startup.base.foreground.set(phase != .background)
      if phase == .active { startup.unlocked() }
    }
  }
}

/// Comes up in the end: a start that fails waits to be retried, and one before the first unlock tries again by itself.
@MainActor @Observable
final class Startup {
  enum State {
    case starting
    case failed(any Error)
    case ready(AppCore)
  }

  private(set) var state = State.starting
  @ObservationIgnored let base = AppBase()
  @ObservationIgnored private var isRunning = false
  @ObservationIgnored private var isLocked = false

  func start() {
    if case .ready = state { return }
    guard !isRunning else { return }
    isRunning = true
    isLocked = false
    state = .starting
    Task {
      defer { isRunning = false }
      do {
        state = .ready(try await AppCore(base))
      } catch VaultError.locked {
        isLocked = true
      } catch {
        base.log.error("start", "failed", error)
        state = .failed(error)
      }
    }
  }

  func unlocked() { if isLocked { start() } }

  func clear() {
    do {
      try base.clear()
      start()
    } catch {
      base.log.error("start", "clearing failed", error)
      state = .failed(error)
    }
  }
}

private struct RootView: View {
  let startup: Startup
  @SceneStorage("connect") private var saved = ""

  /// As the log has it: it is shown, copied and shared.
  private func text(_ error: any Error) -> String { startup.base.redactor.redact("\(error)") }

  var body: some View {
    switch startup.state {
    // As the launch screen.
    case .starting: Color(.systemBackground).ignoresSafeArea()
    case let .failed(error):
      StartupFailureScreen(
        failure: text(error),
        log: SharedText(name: "gallery-log.txt") { [log = startup.base.log] in
          await log.export(about: ["start failed: \(text(error))"] + AppBase.about())
        },
        retry: startup.start, copy: { UIPasteboard.general.string = text(error) },
        clear: {
          saved = ""
          startup.clear()
        }
      )
    case let .ready(core): ReadyView(core: core)
    }
  }
}

/// The first screen, which the session decides, and the settings above it. The shell of slice 12 takes over from here.
private struct ReadyView: View {
  let core: AppCore
  @State private var session: SessionState
  @State private var link: ServerLink?
  @State private var facts: ServerFacts
  @State private var connect: ConnectModel?
  @State private var isInSettings = false
  @State private var approving = false
  @State private var signingOut = false
  @State private var signOutFailed = false
  @SceneStorage("connect") private var saved = ""

  init(core: AppCore) {
    self.core = core
    _session = State(initialValue: core.sessions.state.value)
    _link = State(initialValue: core.connection.link.value)
    _facts = State(initialValue: core.facts.state.value)
  }

  private var isSignedIn: Bool { if case .active = session { true } else { false } }
  private var isExpired: Bool { if case .expired = session { true } else { false } }

  var body: some View {
    Group {
      if isSignedIn {
        ConnectedScreen(connected, openSettings: { isInSettings = true }, approveNetwork: approve, signOut: signOut)
      } else if let connect {
        ConnectScreen(
          ConnectFrame(appName: AppBase.name, version: AppBase.version, expired: isExpired), connect, openSettings: { isInSettings = true }
        )
      } else {
        // Something has to be there to appear.
        Color(.systemBackground).ignoresSafeArea()
      }
    }
    .sheet(isPresented: $isInSettings) {
      SettingsScreen(core.settings, server: link?.address ?? connect?.address ?? "") { isInSettings = false }
    }
    .onAppear(perform: makeConnect)
    .task { for await now in core.sessions.state.values() { session = now } }
    .task { for await now in core.connection.link.values() { link = now } }
    .task { for await now in core.facts.state.values() { facts = now } }
  }

  private func makeConnect() {
    guard connect == nil else { return }
    let kept = try? JSONDecoder().decode(ConnectModel.Saved.self, from: Data(saved.utf8))
    let speaks = AppBase.info("GalleryVersion").flatMap { ServerVersion($0) } ?? ServerVersion(0, 0, 0)
    connect = ConnectModel(core.signIn, speaks: speaks, saved: kept ?? .init()) { now in
      saved = (try? JSONEncoder().encode(now)).map { String(decoding: $0, as: UTF8.self) } ?? ""
    }
  }

  private var connected: ConnectedState {
    var state = ConnectedState(appName: AppBase.name, user: core.sessions.secret?.user, link: link, facts: facts)
    state.approving = approving
    state.signingOut = signingOut
    state.signOutFailed = signOutFailed
    return state
  }

  private func approve() {
    guard case let .active(session) = session, let shown = link?.unverifiedNetwork else { return }
    approving = true
    Task {
      _ = await core.connection.approveNetwork(session, shown)
      approving = false
    }
  }

  private func signOut() {
    signingOut = true
    Task {
      signOutFailed = !(await core.signIn.signOut())
      signingOut = false
    }
  }
}
