import CoreAPI
import CoreHTTP
import CoreModel
import Foundation
import Synchronization

/// Read whenever the server starts to answer and when asked; until then what was known last. Nothing of one account's outlives it.
public final class LiveAccount: Account {
  public typealias Download = @Sendable (Session, _ path: [String], _ query: [(String, [String])]) async throws -> Data

  private struct Following {
    var session: Session?
    var reachable = false
    var account: AccountKey?
    var task: Task<Void, Never>?
  }

  public let facts = LiveValue(AccountFacts())
  public let picture = LiveValue<AccountPicture?>(nil)
  private let sessions: any SessionPort
  private let link: LiveValue<ServerLink?>
  private let transport: @Sendable (Session) -> any HTTPTransport
  private let download: Download
  private let cache: any ServerCache
  private let following = Mutex(Following())

  private static let factsKey = "account", pictureKey = "account-picture"
  /// Kept in the cache, so it has a size. The app sends pictures of 1024 pixels.
  static let largestPicture = 4 << 20

  public init(
    _ sessions: any SessionPort, link: LiveValue<ServerLink?>, cache: any ServerCache,
    transport: @escaping @Sendable (Session) -> any HTTPTransport, download: @escaping Download
  ) {
    self.sessions = sessions
    self.link = link
    self.cache = cache
    self.transport = transport
    self.download = download
    sessions.state.observe { [weak self] in self?.follow() }
    link.observe { [weak self] in self?.follow() }
    follow()
  }

  private var active: Session? { if case let .active(session) = sessions.state.value { session } else { nil } }

  private func follow() {
    let session = active, now = link.value
    let reachable = now?.state == .reachable && now?.isAvailable == true
    following.withLock { following in
      guard following.session != session || following.reachable != reachable else { return }
      following.session = session
      following.reachable = reachable
      let isOther = following.account != session?.account
      if isOther {
        following.account = session?.account
        facts.set(AccountFacts())
        picture.set(nil)
      }
      following.task?.cancel()
      following.task = session.map { session in
        Task { [weak self] in
          await self?.remember(session)
          if reachable { await self?.read(session) }
        }
      }
    }
  }

  private func isCurrent(_ session: Session, _ change: () -> Void) {
    following.withLock { if $0.account == session.account { change() } }
  }

  private func remember(_ session: Session) async {
    guard facts.value.user == nil else { return }
    func read<T: Decodable>(_ key: String) async -> T? {
      guard let text = try? await cache.read(session.account, key) else { return nil }
      return try? JSONDecoder().decode(T.self, from: Data(text.utf8))
    }
    let known: AccountFacts? = await read(Self.factsKey), kept: AccountPicture? = await read(Self.pictureKey)
    isCurrent(session) {
      // What the server has said meanwhile counts more.
      if let known, facts.value.user == nil { facts.set(known) }
      if let kept, picture.value == nil, hasPicture { picture.set(kept) }
    }
  }

  private var hasPicture: Bool { !(facts.value.user?.profileImagePath ?? "").isEmpty }

  public func refresh() async { if let session = active { await read(session) } }

  public func setPicture(jpeg: Data) async throws {
    guard let session = active else { throw AppError.unauthorized }
    let boundary = "gallery-\(UUID().uuidString)"
    var body = Data("--\(boundary)\r\n".utf8)
    body += Data("Content-Disposition: form-data; name=\"file\"; filename=\"profile-picture.jpg\"\r\n".utf8)
    body += Data("Content-Type: image/jpeg\r\n\r\n".utf8)
    body += jpeg
    body += Data("\r\n--\(boundary)--\r\n".utf8)
    let request = ApiRequest(
      method: "POST", path: ["users", "profile-image"], body: body, contentType: "multipart/form-data; boundary=\(boundary)"
    )
    let outcome = try await sessions.run(session, work: { [transport] in try await transport(session).execute(request) }) { _ in }
    if outcome == .dropped { throw AppError.unauthorized }
    await read(session)
  }

  private func read(_ session: Session) async {
    _ = try? await sessions.run(session, work: { [transport] in
      async let user: AccountUser? = Self.get(transport(session), ["users", "me"])
      async let storage: ServerStorage? = Self.get(transport(session), ["server", "storage"])
      return await AccountFacts(user: user, storage: storage)
    }) { [self] (newer: AccountFacts) in
      var known: AccountFacts?
      var isGone = false
      isCurrent(session) {
        facts.set(AccountFacts(user: newer.user ?? facts.value.user, storage: newer.storage ?? facts.value.storage))
        known = facts.value
        isGone = newer.user != nil && !hasPicture
        if isGone { picture.set(nil) }
      }
      guard let known, let text = try? JSONEncoder().encode(known) else { return }
      try await cache.write(session.account, Self.factsKey, String(decoding: text, as: UTF8.self))
      if isGone { try await cache.write(session.account, Self.pictureKey, "") }
    }
    await readPicture(session)
  }

  private func readPicture(_ session: Session) async {
    guard hasPicture, let version = facts.value.user?.profileChangedAt, picture.value?.version != version else { return }
    _ = try? await sessions.run(session, work: { [download] in
      try await download(session, ["users", "\(session.account.userId)", "profile-image"], [("d", [version])])
    }) { [self] (data: Data) in
      guard !data.isEmpty, data.count <= Self.largestPicture else { return }
      let new = AccountPicture(version: version, data: data)
      isCurrent(session) { picture.set(new) }
      guard let text = try? JSONEncoder().encode(new) else { return }
      try await cache.write(session.account, Self.pictureKey, String(decoding: text, as: UTF8.self))
    }
  }

  private static func get<T: Decodable>(_ transport: any HTTPTransport, _ path: [String]) async -> T? {
    guard let data = try? await transport.execute(ApiRequest(method: "GET", path: path)), isShallowJSON(data) else { return nil }
    return try? JSONDecoder().decode(T.self, from: data)
  }
}
