import CoreAPI
import CoreModel
import Foundation
import Observation

/// What the keys are for (30.1).
public enum PinStep: Hashable, Sendable {
  case enter
  /// The same, and then it is kept for Face ID or Touch ID (30.2).
  case enterForBiometrics
  case new, confirmNew, current, changeTo, confirmChange
}

public enum PinProblem: Hashable, Sendable {
  case wrong, wrongPassword, notTheSame, biometricsChanged, lockedOut, authenticationFailed, offline, failed
}

public enum LockedMessage: Hashable, Sendable {
  case pinMade, pinChanged, pinReset, biometricsOn, biometricsFailed, biometricsLockedOut, biometricsUnavailable
}

public enum LockedView: Hashable, Sendable {
  case checking
  /// The server said nothing, so there is nothing to ask for: offline, a server without the folder, or a failure.
  case missing(AppError.Kind)
  /// `digits`: how many were typed, and never which.
  case pin(PinStep, digits: Int, problem: PinProblem?, busy: Bool)
  case reset(problem: PinProblem?, busy: Bool)
  case open
}

/// The folder's page and the question before it. What is typed lives here alone, in no saved state and no log, and is gone when
/// the page is out of sight; a process that ended begins again with the question.
@MainActor @Observable
public final class LockedModel {
  public private(set) var view = LockedView.checking
  /// Nil until the server said.
  public private(set) var facts: PinFacts?
  public private(set) var biometrics = BiometricsState.none
  /// Said once, as a toast.
  @ObservationIgnored public var onMessage: (LockedMessage) -> Void = { _ in }

  @ObservationIgnored private let folder: any LockedFolderPort
  @ObservationIgnored private let keeper: any PinKeeper
  @ObservationIgnored private let link: LiveValue<ServerLink?>
  @ObservationIgnored private var typed = ""
  /// The first of two, or the one there is.
  @ObservationIgnored private var before = ""
  @ObservationIgnored private var fresh = ""
  @ObservationIgnored private var isHere = false
  @ObservationIgnored private var asking: Task<Void, Never>?

  public init(_ folder: any LockedFolderPort, keeper: any PinKeeper, link: LiveValue<ServerLink?>) {
    self.folder = folder
    self.keeper = keeper
    self.link = link
  }

  private var isOnline: Bool { link.value?.isAvailable == true && link.value?.offline != true }

  /// Follows the folder and the server while the page is there. Until it is cancelled.
  public func run() async {
    let isOpen = folder.isOpen, link = link
    let folder = Task { @MainActor [weak self] in
      for await open in isOpen.values() { self?.opened(open) }
    }
    let server = Task { @MainActor [weak self] in
      var was: Bool?
      for await now in link.values() {
        let online = now?.isAvailable == true && now?.offline != true
        if let was, was != online { self?.online(online) }
        was = online
      }
    }
    await withTaskCancellationHandler {
      await folder.value
      await server.value
    } onCancel: {
      folder.cancel()
      server.cancel()
    }
  }

  private func opened(_ open: Bool) {
    if open { return show(.open) }
    guard view == .open else { return }
    if isHere { start(prompt: false) } else { clear() }
  }

  private func online(_ online: Bool) {
    guard isHere else { return }
    if online {
      if case .missing = view { start(prompt: true) }
      return
    }
    // Nothing typed now leads anywhere (4.12).
    switch view {
    case .pin(_, _, _, false), .reset(_, false):
      forgetTyped()
      show(.missing(.offline))
    default: break
    }
  }

  /// The page is there, anew or again.
  public func enter() {
    guard !isHere else { return }
    isHere = true
    onPresence(true)
    if folder.isOpen.value { show(.open) } else { start(prompt: true) }
  }

  /// The page is gone: the folder closes with it.
  public func leave() {
    isHere = false
    folder.close()
    clear()
    onPresence(false)
  }

  /// Whether the page is on screen, for what covers it.
  @ObservationIgnored public var onPresence: (Bool) -> Void = { _ in }
  public var isOnScreen: Bool { isHere }

  /// Out of sight for a moment: what was typed is gone.
  public func hide() {
    guard case let .pin(step, _, problem, false) = view else { return }
    typed = ""
    show(.pin(step, digits: 0, problem: problem, busy: false))
  }

  public func touched() { folder.touched() }

  /// A picture could not be had: the server may have closed it.
  public func check() { folder.check() }

  public func retry() { start(prompt: true) }

  private func clear() {
    asking?.cancel()
    forgetTyped()
    view = .checking
    facts = nil
  }

  private func forgetTyped() {
    typed = ""
    before = ""
    fresh = ""
  }

  private func show(_ next: LockedView) { view = next }

  private func start(prompt: Bool) {
    asking?.cancel()
    forgetTyped()
    view = .checking
    asking = Task { [weak self, folder, keeper] in
      guard let self else { return }
      guard isOnline else { return show(.missing(.offline)) }
      let facts: PinFacts
      do {
        facts = try await folder.facts()
      } catch {
        if Task.isCancelled { return }
        return show(.missing((error as? AppError)?.kind ?? .bug))
      }
      if Task.isCancelled { return }
      self.facts = facts
      biometrics = keeper.state()
      guard facts.hasPin else {
        // Whatever was kept is of a PIN that is no more.
        keeper.forget()
        biometrics = keeper.state()
        return step(.new)
      }
      step(.enter)
      if prompt, biometrics == .on { await authenticate() }
    }
  }

  private func step(_ step: PinStep, _ problem: PinProblem? = nil) {
    typed = ""
    show(.pin(step, digits: 0, problem: problem, busy: false))
  }

  // MARK: Keys

  public func digit(_ digit: Int) {
    guard (0...9).contains(digit), case let .pin(step, _, problem, false) = view, typed.count < PinCode.length else { return }
    typed.append(String(digit))
    show(.pin(step, digits: typed.count, problem: typed.isEmpty ? problem : nil, busy: false))
    if typed.count == PinCode.length { submit(step) }
  }

  public func erase() {
    guard case let .pin(step, _, problem, false) = view, !typed.isEmpty else { return }
    typed.removeLast()
    show(.pin(step, digits: typed.count, problem: typed.isEmpty ? problem : nil, busy: false))
  }

  private func submit(_ step: PinStep) {
    let entered = typed
    switch step {
    case .enter, .enterForBiometrics: ask(step) { await $0.open(step, entered) }
    case .new:
      fresh = entered
      self.step(.confirmNew)
    case .confirmNew: if entered == fresh { ask(step) { await $0.create(entered) } } else { again(.new, .notTheSame) }
    case .current:
      before = entered
      self.step(.changeTo)
    case .changeTo:
      fresh = entered
      self.step(.confirmChange)
    case .confirmChange: if entered == fresh { ask(step) { await $0.change(self.before, entered) } } else { again(.changeTo, .notTheSame) }
    }
  }

  private func again(_ step: PinStep, _ problem: PinProblem) {
    fresh = ""
    self.step(step, problem)
  }

  private func ask(_ step: PinStep, _ work: @escaping @MainActor (LockedModel) async -> Void) {
    show(.pin(step, digits: typed.count, problem: nil, busy: true))
    asking = Task { [weak self] in if let self { await work(self) } }
  }

  private func open(_ step: PinStep, _ typed: String) async {
    guard let pin = PinCode(typed) else { return self.step(step, .wrong) }
    let answer = await folder.open(pin)
    switch answer {
    case .done:
      if step == .enterForBiometrics {
        switch await keeper.save(pin) {
        case .done: onMessage(.biometricsOn)
        case .cancelled: break
        case .lockedOut: onMessage(.biometricsLockedOut)
        case .unavailable: onMessage(.biometricsUnavailable)
        case .failed: onMessage(.biometricsFailed)
        }
        biometrics = keeper.state()
      }
      home()
    case .wrong: self.step(step, .wrong)
    case .noPin: none()
    case .hasPin: self.step(step, .failed)
    case let .failed(kind): self.step(step, Self.problem(kind))
    }
  }

  private func create(_ typed: String) async {
    guard let pin = PinCode(typed) else { return again(.new, .failed) }
    switch await folder.create(pin) {
    case .done:
      onMessage(.pinMade)
      knows(hasPin: true)
      // It was typed twice just now.
      _ = await folder.open(pin)
      home()
    // Made on another device meanwhile.
    case .hasPin:
      knows(hasPin: true)
      step(.enter)
    case let .failed(kind): again(.new, Self.problem(kind))
    case .wrong, .noPin: again(.new, .failed)
    }
  }

  private func change(_ from: String, _ typed: String) async {
    guard let pin = PinCode(from), let to = PinCode(typed) else { return again(.current, .failed) }
    switch await folder.change(pin, to: to) {
    case .done:
      // What is kept is the old one.
      keeper.forget()
      biometrics = keeper.state()
      onMessage(.pinChanged)
      home()
    case .wrong:
      forgetTyped()
      step(.current, .wrong)
    case .noPin: none()
    case .hasPin: again(.changeTo, .failed)
    case let .failed(kind): again(.changeTo, Self.problem(kind))
    }
  }

  private func none() {
    keeper.forget()
    biometrics = keeper.state()
    knows(hasPin: false)
    forgetTyped()
    step(.new)
  }

  private func knows(hasPin: Bool) { facts?.hasPin = hasPin }

  static func problem(_ kind: AppError.Kind) -> PinProblem { kind.isServerAway ? .offline : .failed }

  private func home() {
    forgetTyped()
    if folder.isOpen.value { show(.open) } else { step(.enter) }
  }

  // MARK: Face ID and Touch ID (30.2)

  public func useBiometrics() {
    guard case .pin(.enter, _, _, false) = view else { return }
    switch biometrics {
    case .on:
      asking?.cancel()
      asking = Task { [weak self] in await self?.authenticate() }
    case .off: step(.enterForBiometrics)
    case .none: break
    }
  }

  /// From within the folder.
  public func turnBiometrics(_ on: Bool) {
    if !on {
      keeper.forget()
      biometrics = keeper.state()
    } else if biometrics == .off {
      step(.enterForBiometrics)
    }
  }

  private func authenticate() async {
    let pin: PinCode
    switch await keeper.read() {
    case let .pin(kept): pin = kept
    // The keys are there.
    case .cancelled: return
    case .changed:
      biometrics = keeper.state()
      return step(.enter, .biometricsChanged)
    case .lockedOut: return step(.enter, .lockedOut)
    case .failed: return step(.enter, .authenticationFailed)
    }
    guard case let .pin(step, _, _, _) = view else { return }
    show(.pin(step, digits: 0, problem: nil, busy: true))
    switch await folder.open(pin) {
    case .done: home()
    // Changed elsewhere.
    case .wrong:
      keeper.forget()
      biometrics = keeper.state()
      self.step(.enter, .wrong)
    case .noPin: none()
    case .hasPin: self.step(.enter, .failed)
    case let .failed(kind): self.step(.enter, Self.problem(kind))
    }
  }

  // MARK: The PIN itself

  public func changePin() {
    forgetTyped()
    step(.current)
  }

  public func resetPin() {
    forgetTyped()
    show(.reset(problem: nil, busy: false))
  }

  /// The password is the caller's, and is not kept here.
  public func reset(password: String) {
    guard case .reset(_, false) = view, !password.isEmpty else { return }
    show(.reset(problem: nil, busy: true))
    asking = Task { [weak self, folder] in
      let answer = await folder.reset(password: password)
      guard let self else { return }
      switch answer {
      case .done, .noPin:
        none()
        onMessage(.pinReset)
      case .wrong: show(.reset(problem: .wrongPassword, busy: false))
      case .hasPin: show(.reset(problem: .failed, busy: false))
      case let .failed(kind): show(.reset(problem: Self.problem(kind), busy: false))
      }
    }
  }

  /// Whether there is a step back within the page; without one the page goes.
  public var canGoBack: Bool {
    switch view {
    case let .pin(step, _, _, _): step != .enter && step != .new && step != .confirmNew
    case .reset: true
    default: false
    }
  }

  public func back() {
    guard canGoBack else { return }
    asking?.cancel()
    home()
  }

  /// Whether the app switcher and an inactive app see a cover instead (30.4): whenever the folder or its question is on screen.
  public static func covers(isOpen: Bool, pageShown: Bool) -> Bool { isOpen || pageShown }
}
