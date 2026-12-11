import CoreAPI
import CoreHTTP
import CoreModel
import Foundation
import Synchronization

/// Outlives the process: the server may still hold the session elevated after the app ended while the folder was open. Holds
/// no secret, only that the server has to be told to lock.
public protocol OpenMark: Sendable {
  func isSet() -> Bool
  func set(_ open: Bool)
}

public struct LockedTiming: Sendable {
  /// Nobody touched the folder for this long: it closes, as Flutter's page does nothing of the sort but the server's elevation
  /// ends after a while anyway.
  public var idle: Duration
  /// The server ends the elevation by itself when nothing asked for it; while the folder is in use it is asked this often.
  public var check: Duration
  /// Telling the server to lock failed: again after this.
  public var retry: Duration

  public init(idle: Duration = .seconds(15 * 60), check: Duration = .seconds(4 * 60), retry: Duration = .seconds(30)) {
    self.idle = idle
    self.check = check
    self.retry = retry
  }
}

/// The locked folder against the server (30): `GET /auth/status`, the PIN calls of `/auth/pin-code` and the session's elevation
/// with `POST /auth/session/unlock` and `/lock`. The PIN goes into a request body and nowhere else.
public final class LiveLockedFolder: LockedFolderPort {
  public let isOpen = LiveValue(false)

  private struct State {
    /// Counts closings: what was asked for before one does not open after it.
    var closings = 0
    var touchedAt = 0.0
    /// Whose elevation the server has to be told to end.
    var owed: Session?
    var lockTask: Task<Void, Never>?
    var openTasks: [Task<Void, Never>] = []
  }

  private let sessions: any SessionPort
  private let link: LiveValue<ServerLink?>
  private let transport: @Sendable (Session) -> any HTTPTransport
  private let mark: any OpenMark
  private let timing: LockedTiming
  private let now: @Sendable () -> Double
  private let sleep: @Sendable (Duration) async throws -> Void
  private let log: @Sendable (String, AppError) -> Void
  private let state = Mutex(State())
  /// One request at a time, so that the server hears them in the order they were meant.
  private let talk = OneAtATime()
  private let tasks = Mutex<[Task<Void, Never>]>([])

  /// `now` in seconds that only go on. `log` hears what failed, never what was sent.
  public init(
    _ sessions: any SessionPort, link: LiveValue<ServerLink?>, mark: any OpenMark,
    transport: @escaping @Sendable (Session) -> any HTTPTransport, timing: LockedTiming = LockedTiming(),
    now: @escaping @Sendable () -> Double = { ProcessInfo.processInfo.systemUptime },
    sleep: @escaping @Sendable (Duration) async throws -> Void = { try await Task.sleep(for: $0) },
    log: @escaping @Sendable (String, AppError) -> Void = { _, _ in }
  ) {
    self.sessions = sessions
    self.link = link
    self.transport = transport
    self.mark = mark
    self.timing = timing
    self.now = now
    self.sleep = sleep
    self.log = log
    let first = Self.active(sessions)
    if let first, mark.isSet() { owe(first) }
    tasks.withLock {
      $0 = [
        Task { [weak self, state = sessions.state] in
          var before = first
          for await now in state.values() {
            let session: Session? = if case let .active(s) = now { s } else { nil }
            guard session != before else { continue }
            // Another account, or none: nothing of the last one stays open.
            if before != nil { self?.shutAndForgetOwed() }
            before = session
            guard let self, let session, mark.isSet(), !isOpen.value else { continue }
            owe(session)
          }
        },
        Task { [weak self, link] in
          var was = link.value?.isAvailable == true
          for await now in link.values() {
            let isUp = now?.isAvailable == true
            // What cannot be loaded is not kept open either (4.12).
            if !isUp { self?.close() }
            if isUp, !was { self?.retryLock() }
            was = isUp
          }
        },
      ]
    }
  }

  deinit {
    tasks.withLock { $0.forEach { $0.cancel() } }
    state.withLock { state in
      state.lockTask?.cancel()
      state.openTasks.forEach { $0.cancel() }
    }
  }

  // MARK: The port

  public func facts() async throws -> PinFacts {
    guard let session = Self.active(sessions) else { throw AppError.unauthorized }
    let began = state.withLock { $0.closings }
    let answer = try await json(session, ApiRequest(method: "GET", path: ["auth", "status"]))
    guard let hasPin = answer["pinCode"] as? Bool else { throw AppError.unsupported }
    // An elevation nobody here knows of, such as one of a process that ended.
    if answer["isElevated"] as? Bool == true, !isOpen.value {
      let isNew = state.withLock { $0.closings == began && $0.owed == nil }
      if isNew { owe(session) }
    }
    return PinFacts(hasPin: hasPin, hasPassword: answer["password"] as? Bool ?? false)
  }

  public func create(_ pin: PinCode) async -> PinAnswer {
    await detached { await self.talk.run { await self.tell("POST", ["auth", "pin-code"], ["pinCode": pin.digitsForServer]) } }
  }

  public func change(_ pin: PinCode, to: PinCode) async -> PinAnswer {
    await detached {
      await self.talk.run {
        await self.tell("PUT", ["auth", "pin-code"], ["pinCode": pin.digitsForServer, "newPinCode": to.digitsForServer])
      }
    }
  }

  public func reset(password: String) async -> PinAnswer {
    await detached {
      await self.talk.run {
        let answer = await self.tell("DELETE", ["auth", "pin-code"], ["password": password])
        if answer == .done {
          // The server has locked every session of the user's.
          self.shutAndForgetOwed()
          self.mark.set(false)
        }
        return answer
      }
    }
  }

  public func open(_ pin: PinCode) async -> PinAnswer {
    let began = state.withLock { $0.closings }
    return await detached {
      await self.talk.run {
        guard let session = Self.active(self.sessions) else { return .failed(.unauthorized) }
        let wasMarked = self.mark.isSet()
        // Before it is asked: a process that ends meanwhile leaves the server elevated, and the next one locks it.
        self.mark.set(true)
        let answer = await self.tell("POST", ["auth", "session", "unlock"], ["pinCode": pin.digitsForServer], session)
        switch answer {
        case .done: if !self.opening(session, began) { self.owe(session) }
        // It may have heard it and only its answer was lost.
        case .failed: self.owe(session)
        default: if !wasMarked { self.mark.set(false) }
        }
        return answer
      }
    }
  }

  public func close() {
    guard shut() else { return }
    if let session = Self.active(sessions) { owe(session) }
  }

  public func touched() { state.withLock { $0.touchedAt = now() } }

  public func check() {
    guard isOpen.value else { return }
    Task { await ask() }
  }

  // MARK: Open and closed

  private func opening(_ session: Session, _ began: Int) -> Bool {
    let opened = state.withLock { state -> Bool in
      guard state.closings == began, Self.active(sessions) == session else { return false }
      state.touchedAt = now()
      state.owed = nil
      state.lockTask?.cancel()
      state.lockTask = nil
      return true
    }
    guard opened else { return false }
    isOpen.set(true)
    let idle = Task { [weak self] () -> Void in await self?.watchIdle() }
    let asking = Task { [weak self] () -> Void in await self?.watchServer() }
    state.withLock { $0.openTasks = [idle, asking] }
    return true
  }

  /// True when it was open.
  @discardableResult private func shut() -> Bool {
    let running = state.withLock { state in
      state.closings += 1
      defer { state.openTasks = [] }
      return state.openTasks
    }
    running.forEach { $0.cancel() }
    let was = isOpen.value
    isOpen.set(false)
    return was
  }

  private func shutAndForgetOwed() {
    shut()
    state.withLock { state in
      state.owed = nil
      state.lockTask?.cancel()
      state.lockTask = nil
    }
  }

  private func watchIdle() async {
    while !Task.isCancelled {
      let rest = state.withLock { $0.touchedAt } + seconds(timing.idle) - now()
      if rest <= 0 { return close() }
      do { try await sleep(.milliseconds(Int64(rest * 1000) + 1)) } catch { return }
    }
  }

  private func watchServer() async {
    while !Task.isCancelled {
      do { try await sleep(timing.check) } catch { return }
      await ask()
    }
  }

  /// Closes here what the server has closed by itself.
  private func ask() async {
    guard let session = Self.active(sessions) else { return }
    let began = state.withLock { $0.closings }
    let elevated: Bool?
    do {
      elevated = try await json(session, ApiRequest(method: "GET", path: ["auth", "status"]))["isElevated"] as? Bool
    } catch let error as AppError {
      return log("status", error)
    } catch {
      return
    }
    if elevated == false, state.withLock({ $0.closings == began }) { close() }
  }

  // MARK: Telling the server to lock

  private func owe(_ session: Session) {
    state.withLock { state in
      state.owed = session
      state.lockTask?.cancel()
      state.lockTask = Task { [weak self] () -> Void in await self?.lockServer(session) }
    }
  }

  private func retryLock() {
    guard let session = state.withLock({ $0.owed }) else { return }
    owe(session)
  }

  private func lockServer(_ session: Session) async {
    while !Task.isCancelled {
      guard link.value?.isAvailable == true else { return }
      let isOver = await talk.run { () -> Bool in
        guard !self.isOpen.value, self.state.withLock({ $0.owed }) == session else { return true }
        let answer = await self.tell("POST", ["auth", "session", "lock"], [:], session)
        if case let .failed(kind) = answer {
          self.log("lock", Self.error(kind))
          return false
        }
        self.state.withLock { if $0.owed == session { $0.owed = nil } }
        self.mark.set(false)
        return true
      }
      if isOver { return }
      do { try await sleep(timing.retry) } catch { return }
    }
  }

  // MARK: Requests

  private static func active(_ sessions: any SessionPort) -> Session? {
    if case let .active(session) = sessions.state.value { session } else { nil }
  }

  /// Goes on whatever becomes of the caller: an answer the server gave is acted on.
  private func detached<T: Sendable>(_ work: @escaping @Sendable () async -> T) async -> T { await Task { await work() }.value }

  private func tell(_ method: String, _ path: [String], _ fields: [String: String], _ session: Session? = nil) async -> PinAnswer {
    guard let session = session ?? Self.active(sessions) else { return .failed(.unauthorized) }
    do {
      let body = fields.isEmpty ? nil : try JSONEncoder.sorted.encode(fields)
      _ = try await send(session, ApiRequest(method: method, path: path, body: body))
      return .done
    } catch let error as AppError {
      return Self.answer(error)
    } catch {
      return .failed(.bug)
    }
  }

  /// Its words, in English on every server: a refusal has no other name.
  static func answer(_ error: AppError) -> PinAnswer {
    guard case let .validation(text) = error else { return .failed(error.kind) }
    let message = text ?? ""
    if message.hasPrefix("Wrong ") { return .wrong }
    if message == "User does not have a PIN code" { return .noPin }
    if message == "User already has a PIN code" { return .hasPin }
    return .failed(.validation)
  }

  private static func error(_ kind: AppError.Kind) -> AppError {
    switch kind {
    case .offline: .offline
    case .unreachable: .unreachable
    case .localNetworkNotAllowed: .localNetworkNotAllowed
    case .unverifiedNetwork: .unverifiedNetwork
    case .unauthorized: .unauthorized
    case .forbidden: .forbidden
    case .gone: .gone
    case .unsupported: .unsupported
    case .quota: .quota
    case .validation: .validation(nil)
    case .bug: .bug(UndecodableAnswer())
    }
  }

  private func json(_ session: Session, _ request: ApiRequest) async throws -> [String: Any] {
    let data = try await send(session, request)
    guard let found = parsedJSON(data) as? [String: Any] else { throw AppError.unreachable }
    return found
  }

  /// Within the session, and never for whoever signed in meanwhile.
  private func send(_ session: Session, _ request: ApiRequest) async throws -> Data {
    let got = Mutex<Data?>(nil)
    let transport = transport(session)
    let outcome = try await sessions.run(session, work: { try await transport.execute(request) }, commit: { data in
      got.withLock { $0 = data }
    })
    guard outcome == .committed, let data = got.withLock({ $0 }) else { throw AppError.unauthorized }
    return data
  }

  private func seconds(_ duration: Duration) -> Double {
    Double(duration.components.seconds) + Double(duration.components.attoseconds) / 1e18
  }
}

extension JSONEncoder {
  fileprivate static var sorted: JSONEncoder {
    let encoder = JSONEncoder()
    encoder.outputFormatting = [.sortedKeys, .withoutEscapingSlashes]
    return encoder
  }
}

/// Lets one in at a time, in the order they came.
final class OneAtATime: Sendable {
  private struct State {
    var busy = false
    var waiting: [CheckedContinuation<Void, Never>] = []
  }

  private let state = Mutex(State())

  func run<T: Sendable>(_ body: @Sendable () async -> T) async -> T {
    await enter()
    defer { leave() }
    return await body()
  }

  private func enter() async {
    await withCheckedContinuation { caller in
      let now = state.withLock { state -> Bool in
        if !state.busy {
          state.busy = true
          return true
        }
        state.waiting.append(caller)
        return false
      }
      if now { caller.resume() }
    }
  }

  private func leave() {
    let next = state.withLock { state -> CheckedContinuation<Void, Never>? in
      if state.waiting.isEmpty {
        state.busy = false
        return nil
      }
      return state.waiting.removeFirst()
    }
    next?.resume()
  }
}
