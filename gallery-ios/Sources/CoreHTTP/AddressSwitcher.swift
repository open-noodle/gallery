import CoreAPI
import CoreModel
import Foundation
import Synchronization

/// `address` is as it was typed, with a proxy's password in it. `endpoint`: where this account's server answered, up to `/api`.
struct StoredAddress: Codable, Hashable, Sendable, CustomStringConvertible, CustomReflectable {
  var id: Int
  var address: String
  var endpoint: String?

  var description: String { "StoredAddress(\(id))" }
  var customMirror: Mirror { Mirror(self, children: ["id": id]) }
}

/// `home` is the address of the sign-in with the generation `homeOf`.
struct StoredAddresses: Codable, Hashable, Sendable, CustomStringConvertible, CustomReflectable {
  var enabled = false
  var disclosed = false
  var wifi: String?
  var local: StoredAddress?
  var external: [StoredAddress] = []
  var home: String?
  var homeOf: Int64 = 0
  var nextId = 1

  var all: [StoredAddress] { (local.map { [$0] } ?? []) + external }

  var description: String { "StoredAddresses(…)" }
  var customMirror: Mirror { Mirror(self, children: []) }

  func edit(_ id: Int, _ change: (StoredAddress) -> StoredAddress) -> StoredAddresses {
    var copy = self
    if let one = local, one.id == id { copy.local = change(one) }
    copy.external = external.map { $0.id == id ? change($0) : $0 }
    return copy
  }
}

extension StoredAddresses {
  /// A field added later is absent from what earlier builds saved: it takes its default instead of losing all the settings.
  init(from decoder: any Decoder) throws {
    let c = try decoder.container(keyedBy: CodingKeys.self)
    let empty = StoredAddresses()
    enabled = try c.decodeIfPresent(Bool.self, forKey: .enabled) ?? empty.enabled
    disclosed = try c.decodeIfPresent(Bool.self, forKey: .disclosed) ?? empty.disclosed
    wifi = try c.decodeIfPresent(String.self, forKey: .wifi)
    local = try c.decodeIfPresent(StoredAddress.self, forKey: .local)
    external = try c.decodeIfPresent([StoredAddress].self, forKey: .external) ?? empty.external
    home = try c.decodeIfPresent(String.self, forKey: .home)
    homeOf = try c.decodeIfPresent(Int64.self, forKey: .homeOf) ?? empty.homeOf
    nextId = try c.decodeIfPresent(Int.self, forKey: .nextId) ?? empty.nextId
  }
}

/// Signing out takes the addresses, the name of the Wi-Fi and the consent with it; the server's end of the session does not.
public func clearAddresses(_ settings: NetworkSettings) -> SessionEndHook {
  SessionEndHook { _, reason in
    if reason.clears.contains(.endpointSwitching) { try settings.update { $0.addresses = StoredAddresses() } }
  }
}

/// Moves the session to the address that fits the network: when the app starts, with or without a screen, when it comes to the
/// front, when the network changes, and when the address in use does not answer.
///
/// Nothing secret goes to an address because of a Wi-Fi's name, which anybody can give theirs. What `connection` knows as the
/// account's is moved to by its rules (`standing`, `move`); an address that was only typed is found and asked by itself where
/// https proves who answers, and waits for the user's `check` otherwise.
public final class AddressSwitcher: ServerAddresses {
  private struct Running {
    /// Which check of an address is its last.
    var turn = 0
    var latest: [Int: Int] = [:]
    /// Where an address sends, whole.
    var targets: [Int: ServerURL] = [:]
    /// The look under way, which the next one calls off.
    var look: Task<Void, Never>?
    /// What the retries while the address in use does not answer are about.
    var lostKey: String?
    var retrying: Task<Void, Never>?
    var lastSeen: String?
  }

  private let sessions: SessionManager
  private let connection: ServerConnection
  private let stored: NetworkSettings
  private let network: any NetworkState
  private let foreground: LiveValue<Bool>
  private let wifi: any WifiName
  private let redactor: Redactor
  private let log: any AppLog
  private let pauses: (first: Duration, longest: Duration)
  private let pause: @Sendable (Duration) async -> Void
  private let choosing = AsyncMutex()
  private let running = Mutex(Running())

  public let settings: LiveValue<AddressSettings>
  public let checks = LiveValue<[Int: AddressCheck]>([:])

  private static let home = 0
  private static let longest = 2_000
  /// Android's: where the system does not say the name of the Wi-Fi by then, there is none.
  private static let wifiPatience = Duration.seconds(1)

  public init(
    _ sessions: SessionManager, _ connection: ServerConnection, _ stored: NetworkSettings, _ network: any NetworkState,
    foreground: LiveValue<Bool>, wifi: any WifiName, redactor: Redactor, log: any AppLog,
    pauses: (first: Duration, longest: Duration) = (.seconds(30), .seconds(300)),
    pause: @escaping @Sendable (Duration) async -> Void = { try? await Task.sleep(for: $0) }
  ) {
    self.sessions = sessions
    self.connection = connection
    self.stored = stored
    self.network = network
    self.foreground = foreground
    self.wifi = wifi
    self.redactor = redactor
    self.log = log
    self.pauses = pauses
    self.pause = pause
    settings = LiveValue(Self.shown(stored.state.addresses))
    for one in stored.state.addresses.all { remember(one) }
    stored.observe { [weak self] in
      guard let self else { return }
      let addresses = self.now
      let now = Self.shown(addresses)
      if self.settings.value != now { self.settings.set(now) }
      self.forgetAllBut(Set(addresses.all.map(\.id)))
    }
    network.onChange { [weak self] in self?.request() }
    sessions.state.observe { [weak self] in
      self?.lookAgain()
      self?.followLost()
    }
    foreground.observe { [weak self] in
      self?.lookAgain()
      self?.followLost()
    }
    connection.link.observe { [weak self] in self?.followLost() }
    // A process without a screen looks once, when it starts.
    lookAgain()
    followLost()
  }

  deinit {
    running.withLock { running in
      running.retrying?.cancel()
      running.look?.cancel()
    }
  }

  private var now: StoredAddresses { stored.state.addresses }
  private var isOn: Bool { now.enabled && now.disclosed }

  // MARK: When

  /// When the session or the screen changes.
  private func lookAgain() {
    let active = sessions.active?.session
    let key = active.map { "\($0.generation) \(foreground.value)" }
    let changed = running.withLock { running in
      defer { running.lastSeen = key }
      return running.lastSeen != key
    }
    if changed, active != nil { request() }
  }

  /// Looks now, as Android's `collectLatest` does: the look under way is called off, and ends before this one starts.
  private func request() {
    let look = Task { [weak self] in _ = await self?.choose() }
    running.withLock { running in
      running.look?.cancel()
      running.look = look
    }
  }

  /// While the address in use does not answer, it looks again and again, less often each time; without a screen once.
  private func followLost() {
    let active = sessions.active?.session
    let link = connection.link.value
    // Also where something else answers there, or this network may not use it.
    let lost = link.map { !$0.isAvailable && !$0.offline } ?? false
    let up = foreground.value
    let key = active.map { "\($0.generation) \(lost) \(up)" }
    let start = running.withLock { running -> Bool in
      guard running.lostKey != key else { return false }
      running.lostKey = key
      running.retrying?.cancel()
      running.retrying = nil
      return active != nil && lost
    }
    guard start else { return }
    let task = Task { [weak self, pauses, pause] in
      var next = pauses.first
      while !Task.isCancelled {
        guard let found = await self?.choose(), !found else { return }
        await pause(next)
        next = min(next * 2, pauses.longest)
        guard self?.foreground.value == true else { return }
      }
    }
    running.withLock { running in
      if running.lostKey == key, running.retrying == nil { running.retrying = task } else { task.cancel() }
    }
  }

  /// What was said of an address that is gone is not said of the next one with its number: numbers start again after a sign-out.
  private func forgetAllBut(_ ids: Set<Int>) {
    if checks.value.keys.contains(where: { !ids.contains($0) }) { checks.update { $0 = $0.filter { ids.contains($0.key) } } }
    running.withLock { running in
      running.targets = running.targets.filter { ids.contains($0.key) }
      running.latest = running.latest.filter { ids.contains($0.key) }
    }
  }

  // MARK: Choosing

  /// True when the session is at an address that answers now.
  @discardableResult
  public func choose() async -> Bool {
    await choosing.withLock {
      // Called off while it waited for the one before.
      guard !Task.isCancelled, let session = sessions.active?.session, isOn, network.isConnected else { return false }
      keepHome()
      let addresses = now
      let before = sessions.secret?.endpoint
      for candidate in await candidates(addresses) {
        // A retry that was called off: what it finds now is not an answer.
        guard isOn, !Task.isCancelled else { return false }
        guard await moveTo(session, candidate) else { continue }
        if sessions.secret?.endpoint != before { log.info("address", "now \(nameOf(candidate, addresses))") }
        _ = await connection.check()
        return true
      }
      return false
    }
  }

  private func candidates(_ addresses: StoredAddresses) async -> [StoredAddress] {
    var all: [StoredAddress] = []
    // Asked for only where it decides something.
    if let local = addresses.local, let name = addresses.wifi, await within(Self.wifiPatience, wifi.read) == name {
      all.append(local)
    }
    all += addresses.external
    if let home = addresses.home, !all.contains(where: { $0.endpoint == home }) {
      all.append(StoredAddress(id: Self.home, address: home, endpoint: home))
    }
    return all
  }

  private func nameOf(_ one: StoredAddress, _ addresses: StoredAddresses) -> String {
    if one.id == Self.home { return "where the sign-in was" }
    if one.id == addresses.local?.id { return "the local one" }
    return "number \((addresses.external.firstIndex { $0.id == one.id } ?? 0) + 1) of the others"
  }

  private func moveTo(_ session: Session, _ one: StoredAddress) async -> Bool {
    let known = one.endpoint.flatMap(ServerURL.init)
    let standing = if let known { await connection.standing(session, known) } else { ServerConnection.Standing.unconfirmed }
    let found: ServerURL
    switch standing {
    case .usable:
      found = known!
    case .newNetwork:
      say(one, .newNetwork)
      return false
    case .unconfirmed:
      guard let confirmed = await confirm(session, one) else { return false }
      found = confirmed
    }
    let answer = await connection.move(session, found)
    if !Task.isCancelled { say(one, Self.result(answer)) }
    return answer == .yes
  }

  /// Typed, and never asked: by itself only where the answer proves who gave it.
  private func confirm(_ session: Session, _ one: StoredAddress) async -> ServerURL? {
    guard let url = Self.parse(one.address), url.isHTTPS else { return nil }
    guard case let .found(found) = try? await connection.discovery.resolve(ServerAddress(url: url)), found.isHTTPS else {
      if !Task.isCancelled { say(one, .unreachable) }
      return nil
    }
    let answer = await connection.allowing(session, found)
    if answer == .yes { keep(one, found) } else if !Task.isCancelled { say(one, Self.result(answer)) }
    return answer == .yes ? found : nil
  }

  private static func result(_ answer: ServerConnection.Asked) -> AddressCheck {
    switch answer {
    case .yes: .works
    case .anotherServer: .anotherServer
    case .noAnswer: .unreachable
    }
  }

  private func say(_ one: StoredAddress, _ check: AddressCheck) {
    // It may have been changed, or removed, meanwhile.
    guard now.all.contains(where: { $0.id == one.id && $0.address == one.address }) else { return }
    checks.update { $0[one.id] = check }
  }

  private func keep(_ one: StoredAddress, _ endpoint: ServerURL) {
    redactor.remember(endpoint)
    change { all in
      all.edit(one.id) { kept in
        guard kept.address == one.address else { return kept }
        var copy = kept
        copy.endpoint = endpoint.text
        return copy
      }
    }
  }

  /// False where it could not be saved, and so is not.
  @discardableResult
  private func change(_ edit: (StoredAddresses) -> StoredAddresses) -> Bool {
    do {
      try stored.update { $0.addresses = edit($0.addresses) }
      return true
    } catch {
      log.warning("address", "could not be kept", error)
      return false
    }
  }

  /// The address the user gave when signing in is one of the server's, also when others are used.
  private func keepHome() {
    guard let active = sessions.active, now.homeOf != active.session.generation else { return }
    change {
      var copy = $0
      copy.home = active.secret.endpoint
      copy.homeOf = active.session.generation
      return copy
    }
  }

  // MARK: The user's

  public func setEnabled(_ on: Bool) async {
    if on { keepHome() }
    let home = now.home
    change {
      var copy = $0
      copy.enabled = on
      return copy
    }
    if on {
      request()
    } else if let home {
      await goHome(home)
    }
  }

  private func goHome(_ home: String) async {
    guard let url = ServerURL(home) else { return }
    await choosing.withLock {
      guard let active = sessions.active, !now.enabled, active.secret.endpoint != home else { return }
      if await connection.use(active.session, url) { _ = await connection.check() }
    }
  }

  public func disclose() async {
    change {
      var copy = $0
      copy.disclosed = true
      return copy
    }
    request()
  }

  public func setWifi(_ name: String) async {
    let trimmed = name.trimmingCharacters(in: .whitespacesAndNewlines)
    change {
      var copy = $0
      copy.wifi = trimmed.isEmpty ? nil : trimmed
      return copy
    }
    request()
  }

  public func addressOf(_ text: String) -> String? { Self.parse(text)?.forDisplay }

  public func originOf(_ id: Int) -> String? {
    guard let one = now.all.first(where: { $0.id == id }) else { return nil }
    return (one.endpoint.flatMap(ServerURL.init) ?? Self.parse(one.address))?.origin
  }

  @discardableResult
  public func setLocal(_ text: String?) async -> Int? {
    guard let text else {
      let gone = now.local?.id
      change {
        var copy = $0
        copy.local = nil
        return copy
      }
      if let gone { checks.update { $0[gone] = nil } }
      return nil
    }
    guard let url = Self.parse(text) else { return nil }
    if let local = now.local, Self.isSame(text, url, local) { return local.id }
    return put(text, url) { all, one in
      var copy = all
      copy.local = one
      return copy
    }
  }

  @discardableResult
  public func addExternal(_ text: String) async -> Int? {
    guard let url = Self.parse(text) else { return nil }
    return put(text, url) { all, one in
      var copy = all
      copy.external.append(one)
      return copy
    }
  }

  @discardableResult
  public func changeExternal(_ id: Int, _ text: String) async -> Bool {
    guard let url = Self.parse(text), let before = now.external.first(where: { $0.id == id }) else { return false }
    if Self.isSame(text, url, before) { return true }
    redactor.remember(url)
    let typed = text.trimmingCharacters(in: .whitespacesAndNewlines)
    guard change({ $0.edit(id) { _ in StoredAddress(id: id, address: typed) } }) else { return false }
    checks.update { $0[id] = nil }
    request()
    return true
  }

  /// The address as it was shown, which hides a proxy's password, keeps the one that was saved; a password typed is new.
  private static func isSame(_ text: String, _ url: ServerURL, _ one: StoredAddress) -> Bool {
    guard url.forDisplay == shown(one).address else { return false }
    return url.password.isEmpty || parse(one.address)?.password == url.password
  }

  private func put(_ text: String, _ url: ServerURL, into: (StoredAddresses, StoredAddress) -> StoredAddresses) -> Int? {
    redactor.remember(url)
    let typed = text.trimmingCharacters(in: .whitespacesAndNewlines)
    var id = 0
    let saved = change { all in
      id = all.nextId
      var copy = all
      copy.nextId = id + 1
      return into(copy, StoredAddress(id: id, address: typed))
    }
    guard saved else { return nil }
    request()
    return id
  }

  public func removeExternal(_ id: Int) async {
    change {
      var copy = $0
      copy.external.removeAll { $0.id == id }
      return copy
    }
    checks.update { $0[id] = nil }
  }

  public func moveExternal(_ id: Int, to: Int) async {
    change { all in
      guard let one = all.external.first(where: { $0.id == id }) else { return all }
      var copy = all
      copy.external.removeAll { $0.id == id }
      copy.external.insert(one, at: min(max(to, 0), copy.external.count))
      return copy
    }
  }

  public func check(_ id: Int, yes: AddressCheck?) async {
    guard var one = now.all.first(where: { $0.id == id }) else { return }
    if case let .redirect(_, to) = yes {
      // What was asked about, and nothing that another answer named since.
      guard checks.value[id] == yes, let target = running.withLock({ $0.targets[id] }), target.inASCII == to else { return }
      let before = one.address
      change { $0.edit(id) { $0.address == before ? StoredAddress(id: id, address: target.text) : $0 } }
      guard let moved = now.all.first(where: { $0.id == id && $0.address == target.text }) else { return }
      one = moved
    }
    let mine = running.withLock { running in
      running.turn += 1
      running.latest[id] = running.turn
      return running.turn
    }
    let address = one
    let tell = { [self] (check: AddressCheck) in
      if running.withLock({ $0.latest[id] == mine }) { say(address, check) }
    }
    tell(.checking)
    let plainIsFine = if case .plainHTTP = yes { true } else { false }
    do {
      let answer = try await ask(one, plainIsFine: plainIsFine)
      tell(Task.isCancelled ? .unchecked : answer)
    } catch is CancellationError {
      tell(.unchecked)
    } catch {
      log.warning("address", "could not be checked", error)
      tell(.unreachable)
    }
  }

  private func ask(_ one: StoredAddress, plainIsFine: Bool) async throws -> AddressCheck {
    guard let session = sessions.active?.session else { return .unreachable }
    if let known = one.endpoint.flatMap(ServerURL.init), await connection.standing(session, known) == .usable {
      let answer = await connection.allowing(session, known)
      // Over https its API may have moved, which the search finds out.
      if answer != .noAnswer || !known.isHTTPS { return answer == .yes ? works() : Self.result(answer) }
    }
    guard let url = Self.parse(one.address) else { return .notAServer }
    // The search already sends this server's headers and a proxy's password.
    func isExposed(_ url: ServerURL) -> Bool { !plainIsFine && !url.isHTTPS && !url.isLoopback }
    if isExposed(url) { return .plainHTTP(server: url.inASCII) }
    switch try await connection.discovery.resolve(ServerAddress(url: url)) {
    case let .found(endpoint):
      if isExposed(endpoint) { return .plainHTTP(server: endpoint.inASCII) }
      let answer = await connection.allowing(session, endpoint)
      if answer == .yes { keep(one, endpoint) }
      return answer == .yes ? works() : Self.result(answer)
    case let .elsewhere(to):
      // An API's path is part of where the server is; a page's is not.
      var target = to.clean
      target.query = nil
      if !target.path.hasSuffix("/api") { target.path = "" }
      redactor.remember(target)
      running.withLock { $0.targets[one.id] = target }
      return .redirect(from: url.inASCII, to: target.inASCII)
    case .unreachable: return .unreachable
    case .localNetworkDenied: return .localNetworkDenied
    case .handshake: return .handshake
    case .notAServer: return .notAServer
    }
  }

  private func works() -> AddressCheck {
    request()
    return .works
  }

  @discardableResult
  public func useCurrent() async -> Bool {
    guard now.disclosed, let endpoint = sessions.secret?.endpoint else { return false }
    let name = await wifi.read()
    change { all in
      var copy = all
      let same = all.local.flatMap { $0.endpoint == endpoint ? $0 : nil }
      copy.wifi = name ?? all.wifi
      if let same {
        copy.local = same
      } else {
        let address = endpoint.hasSuffix("/api") ? String(endpoint.dropLast(4)) : endpoint
        copy.local = StoredAddress(id: all.nextId, address: address, endpoint: endpoint)
        copy.nextId = all.nextId + 1
      }
      return copy
    }
    return name != nil
  }

  private func remember(_ one: StoredAddress) {
    if let url = Self.parse(one.address) { redactor.remember(url) }
    if let url = one.endpoint.flatMap(ServerURL.init) { redactor.remember(url) }
  }

  private static func shown(_ addresses: StoredAddresses) -> AddressSettings {
    AddressSettings(
      enabled: addresses.enabled, disclosed: addresses.disclosed, wifi: addresses.wifi, local: addresses.local.map(shown),
      external: addresses.external.map(shown)
    )
  }

  private static func shown(_ one: StoredAddress) -> KnownAddress { KnownAddress(id: one.id, address: parse(one.address)?.forDisplay ?? "") }

  /// With http or https in front, or a bare host, as at sign-in. A user name needs the scheme, or it is taken for one.
  static func parse(_ text: String) -> ServerURL? {
    let typed = text.trimmingCharacters(in: .whitespacesAndNewlines)
    guard typed.count <= longest, let form = try? Regex(#"(?i)(https?://[^\s/?#]\S*)|((\[[0-9a-f:.]+\]|[^\s/:?#@\[\]]+)(:\d+)?(/\S*)?)"#),
          (try? form.wholeMatch(in: typed)) != nil else { return nil }
    return ServerAddress.parse(typed)?.url
  }
}
