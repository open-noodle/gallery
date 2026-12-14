import CoreAPI
import CoreHTTP
import CoreModel
import CoreREST
import FeatureSettings
import Foundation
import GalleryStrings
import Synchronization
import Testing
import UserNotifications

/// The offset of `gallery-android/tools/testserver.sh` (`GNA_SET=ios-notify GNA_PORT_OFFSET=… up gallery immich`), given to the
/// test runner as `TEST_RUNNER_GNA_TESTSERVERS`.
private let offset = ProcessInfo.processInfo.environment["GNA_TESTSERVERS"].flatMap { Int($0) }

/// Gallery's notifications end to end: the app's own calls (`LiveNotices`, `NotificationCalls`) against a real Gallery server built
/// from this branch, and the app's own poster (`SystemNotices`) into this simulator's notification center. Rows are made by the
/// server's admin endpoint (`POST /admin/notifications`) as the producers write them.
/// Run: NoticeTests in the PhotoLibrary scheme, with `TEST_RUNNER_GNA_TESTSERVERS` set.
@Suite(.serialized, .enabled(if: offset != nil, "GNA_TESTSERVERS is the port offset of the servers; it is not set"))
struct NoticeEndToEndTests {
  static let gallery = "http://127.0.0.1:\(24811 + (offset ?? 0))"
  static let immich = "http://127.0.0.1:\(24813 + (offset ?? 0))"
  private let center = UNUserNotificationCenter.current()

  @Test func postsCollapsesCapsMarksReadAndWithdrawsAgainstARealServer() async throws {
    let alice = try await Client.signIn(Self.gallery, "alice@test.local")
    let bob = try await Client.signIn(Self.gallery, "bob@test.local")
    let bobId = try #require(try await bob.json("GET", "/users/me")["id"] as? String)
    // Nothing of an earlier run: every unread row of Bob's is read.
    let old = try await bob.list("GET", "/notifications?unread=true").compactMap { $0["id"] as? String }
    if !old.isEmpty { _ = try await bob.send("PUT", "/notifications", ["ids": old, "readAt": serverText(millis: now())]) }
    let space = try #require(try await bob.json("POST", "/shared-spaces", ["name": "Family"])["id"] as? String)
    let spaceId = try #require(RemoteId(space))

    let (notices, facts) = try await Self.notices(bob, Self.gallery)
    _ = await facts.first { $0.capabilities.contains(.galleryNotifications) }
    let poster = SystemNotices(strings: StringCatalog.shared.strings(.english))
    poster.register()
    await poster.withdrawAll()
    try await center.requestAuthorization(options: [.alert, .sound, .badge, .provisional])
    // The host app is in front: as the app's own delegate does, what is posted goes to the list.
    center.delegate = InFront.shared

    // The settings: read and changed through the app's port, kept by the server.
    let kinds = try await notices.preferences()
    #expect(Set(kinds.map(\.kind)).isSuperset(of: ["spaceNewAssets", "spaceInvite", "memory", "cleanup"]))
    #expect(kinds.first { $0.kind == "memory" }?.value == "weekly")
    #expect(try await notices.set("cleanup", "on").first { $0.kind == "cleanup" }?.value == "on")
    #expect(try await bob.json("GET", "/gallery/notifications/preferences").description.contains("cleanup"))
    _ = try await notices.set("cleanup", "off")

    // A first run checks in: what was written before it is never posted.
    let before = try await alice.notify(bobId, "spaceInvite", ["spaceId": space, "spaceName": "Family", "inviterId": bobId, "inviterName": "Alice"])
    await notices.run()
    #expect(try await delivered().isEmpty)

    // Two rows of one space are one notification; an invite is another.
    let a = try await alice.notify(bobId, "spaceNewAssets", photos(space, "Anna", 3))
    let b = try await alice.notify(bobId, "spaceNewAssets", photos(space, "Tom", 20))
    let invite = try await alice.notify(bobId, "spaceInvite", ["spaceId": space, "spaceName": "Family", "inviterId": bobId, "inviterName": "Alice"])
    await notices.run()
    var shown = try await delivered()
    let pending = await center.pendingNotificationRequests().map(\.identifier)
    let status = await center.notificationSettings().authorizationStatus.rawValue
    #expect(Set(shown.keys) == ["gallery.notice.space.\(space)", "gallery.notice.row.\(invite)"], "\(shown.keys) \(pending) \(status)")
    let family = try #require(shown["gallery.notice.space.\(space)"])
    #expect(family.request.content.title == "New photos in a space" && family.request.content.body == "Tom and 1 other added 23 photos to Family")
    #expect(family.request.content.threadIdentifier == "space.\(space)" && family.request.content.categoryIdentifier == "gallery.spaceNewAssets")
    #expect(shown["gallery.notice.row.\(invite)"]?.request.content.body == "Alice invited you to Family")

    // A later batch of the same space takes the place of the one shown.
    let c = try await alice.notify(bobId, "spaceNewAssets", photos(space, "Anna", 2))
    await notices.run()
    shown = try await delivered()
    #expect(shown.count == 2 && shown["gallery.notice.space.\(space)"]?.request.content.body == "Anna and 1 other added 25 photos to Family")

    // Read on the web: withdrawn here at the next run.
    _ = try await bob.send("PUT", "/notifications", ["ids": [invite], "readAt": serverText(millis: now())])
    await notices.run()
    #expect(try await Set(delivered().keys) == ["gallery.notice.space.\(space)"])

    // Opened here: every row behind it is read on the server, and it leads to the space.
    let rows = try #require(shown["gallery.notice.space.\(space)"]).request
    let answer = try #require(NoticeCodec.response(id: rows.identifier, info: rows.content.userInfo, action: UNNotificationDefaultActionIdentifier))
    #expect(Set(answer.rows) == [a, b, c])
    #expect(await notices.respond(answer) == .route(.space(spaceId)))
    let unread = try await bob.list("GET", "/notifications?unread=true&type=Custom").compactMap { $0["id"] as? String }
    #expect(Set(unread).isDisjoint(with: [a, b, c]) && unread.contains(before))

    // Six at once are one summary.
    _ = try await bob.send("PUT", "/notifications", ["ids": [before], "readAt": serverText(millis: now())])
    await poster.withdrawAll()
    var six: [String] = []
    for n in 1...6 {
      six.append(try await alice.notify(bobId, "spaceInvite", ["spaceId": space, "spaceName": "Space \(n)", "inviterId": bobId, "inviterName": "Alice"]))
    }
    await notices.run()
    shown = try await delivered()
    #expect(Set(shown.keys) == [NoticePlanner.summaryId] && shown[NoticePlanner.summaryId]?.request.content.body == "You have 6 updates")

    // Dismissing it reads all six.
    let summary = try #require(shown[NoticePlanner.summaryId]).request
    let dismissed = try #require(NoticeCodec.response(id: summary.identifier, info: summary.content.userInfo, action: UNNotificationDismissActionIdentifier))
    _ = await notices.respond(dismissed)
    let left = try await bob.list("GET", "/notifications?unread=true&type=Custom").compactMap { $0["id"] as? String }
    #expect(Set(left).isDisjoint(with: six))

    // Signing out withdraws everything of Gallery's.
    let last = try await alice.notify(bobId, "spaceNewAssets", photos(space, "Anna", 1))
    await notices.run()
    #expect(!(try await delivered()).isEmpty)
    try await notices.endHook().onEnd(AccountKey(userId: try #require(RemoteId(bobId)), local: "bob"), .signedOut)
    #expect(try await delivered().isEmpty)
    _ = try await bob.send("PUT", "/notifications", ["ids": [last], "readAt": serverText(millis: now())])
    _ = try await bob.send("DELETE", "/shared-spaces/\(space)")
  }

  /// Stock Immich has no Gallery notifications: nothing is asked of it and nothing is posted.
  @Test func stockImmichIsAskedNothing() async throws {
    let bob = try await Client.signIn(Self.immich, "bob@test.local")
    let (notices, facts) = try await Self.notices(bob, Self.immich)
    _ = await facts.first { $0.features != nil }
    #expect(!notices.isAvailable)
    let asked = bob.asked.withLock { $0 }
    await notices.run()
    #expect(bob.asked.withLock { $0 } == asked, "no check-in, no polling")
  }

  // MARK: Helpers

  private func photos(_ space: String, _ actor: String, _ count: Int) -> [String: Any] {
    ["spaceId": space, "spaceName": "Family", "actorIds": ["id-\(actor)"], "actorNames": [actor], "actorCount": 1, "count": count]
  }

  private func now() -> Int64 { Int64(Date().timeIntervalSince1970 * 1000) }

  /// What the notification center shows of ours, by identifier. Delivery is asynchronous: waits for it to settle.
  private func delivered() async throws -> [String: UNNotification] {
    try await Task.sleep(for: .milliseconds(800))
    let all = await center.deliveredNotifications().filter { NoticePlanner.isOurs($0.request.identifier) }
    return Dictionary(all.map { ($0.request.identifier, $0) }, uniquingKeysWith: { first, _ in first })
  }

  private static func notices(_ client: Client, _ address: String) async throws -> (LiveNotices, LiveValue<ServerFacts>) {
    let account = AccountKey(userId: RemoteId(client.userId) ?? RemoteId(high: 0, low: 1), local: "bob")
    let session = Session(account: account, generation: 1)
    let state = LiveValue<SessionState>.fixed(.active(session)), link = LiveValue<ServerLink?>.fixed(ServerLink(address: address, state: .reachable))
    let facts = LiveServerFacts(Sessions(state: state), link: link, cache: nil) { _ in client }
    var parts = LiveNotices.Parts(
      sessions: Sessions(state: state), facts: facts.state, cache: Cache(), transport: { _ in client },
      system: SystemNotices(strings: StringCatalog.shared.strings(.english)), times: { NoticeTimes(from: 0, until: 0, memoryAt: 0) }
    )
    parts.log = { what, error in Issue.record("\(what): \(error)") }
    return (LiveNotices(parts), facts.state)
  }
}

/// As `NoticeDelegate` in the app: in front, Gallery's notifications are listed (not for the space on screen; none is here).
private final class InFront: NSObject, UNUserNotificationCenterDelegate, Sendable {
  static let shared = InFront()
  func userNotificationCenter(
    _: UNUserNotificationCenter, willPresent notification: UNNotification,
    withCompletionHandler completionHandler: @escaping (UNNotificationPresentationOptions) -> Void
  ) {
    completionHandler(NoticeCodec.shows(info: notification.request.content.userInfo, lookingAt: nil) ? [.list, .banner] : [])
  }
}

private struct Sessions: SessionPort {
  let state: LiveValue<SessionState>
  func signIn(_: AccountKey, _: SessionSecret) async throws -> Session { throw CancellationError() }
  func signOut() async throws {}
  func onUnauthorized(_: Session, fromVerifiedServer _: Bool) async {}
  func run<T: Sendable>(_: Session, work: @escaping @Sendable () async throws -> T, commit: @escaping @Sendable (T) async throws -> Void) async throws -> Outcome {
    try await commit(try await work())
    return .committed
  }
}

private final class Cache: ServerCache {
  let kept = Mutex<[String: String]>([:])
  func read(_ account: AccountKey, _ key: String) async throws -> String? { kept.withLock { $0["\(account.local) \(key)"] } }
  func write(_ account: AccountKey, _ key: String, _ value: String) async throws { kept.withLock { $0["\(account.local) \(key)"] = value } }
  func clear(_: AccountKey) async throws { kept.withLock { $0 = [:] } }
}

/// A signed-in user of a test server, as a transport: what the app's own client does with an answer's status, without its
/// network rules (the test server is plain http on this Mac).
private final class Client: HTTPTransport {
  let base: String
  let token: String
  let userId: String
  let asked = Mutex(0)

  private init(base: String, token: String, userId: String) {
    self.base = base
    self.token = token
    self.userId = userId
  }

  static func signIn(_ base: String, _ email: String) async throws -> Client {
    var request = URLRequest(url: URL(string: base + "/api/auth/login")!)
    request.httpMethod = "POST"
    request.setValue("application/json", forHTTPHeaderField: "Content-Type")
    request.httpBody = Data(#"{"email":"\#(email)","password":"password"}"#.utf8)
    let (data, _) = try await URLSession.shared.data(for: request)
    let json = try #require(parsedJSON(data) as? [String: Any])
    return Client(base: base, token: try #require(json["accessToken"] as? String), userId: json["userId"] as? String ?? "")
  }

  func execute(_ request: ApiRequest) async throws -> Data {
    asked.withLock { $0 += 1 }
    var parts = URLComponents(string: base + "/api/" + request.path.joined(separator: "/"))!
    let query = request.query.flatMap { name, values in values.map { URLQueryItem(name: name, value: $0) } }
    if !query.isEmpty { parts.queryItems = query }
    var call = URLRequest(url: parts.url!)
    call.httpMethod = request.method
    call.httpBody = request.body
    call.setValue(request.contentType, forHTTPHeaderField: "Content-Type")
    call.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
    // As the app says it is a Gallery client.
    call.setValue("ios", forHTTPHeaderField: "x-gallery-app")
    let (data, response) = try await URLSession.shared.data(for: call)
    let code = (response as? HTTPURLResponse)?.statusCode ?? 0
    switch code {
    case 200..<300: return data
    case 401: throw AppError.unauthorized
    case 403: throw AppError.forbidden
    case 404, 410: throw AppError.gone
    case 400..<500: throw AppError.validation(String(decoding: data, as: UTF8.self))
    default: throw AppError.unreachable
    }
  }

  @discardableResult
  func send(_ method: String, _ path: String, _ body: Any? = nil) async throws -> Data {
    let (route, query) = path.split(separator: "?", maxSplits: 1).map(String.init).splitQuery
    let data = try body.map { try JSONSerialization.data(withJSONObject: $0) }
    return try await execute(ApiRequest(method: method, path: route.split(separator: "/").map(String.init), query: query, body: data))
  }

  func json(_ method: String, _ path: String, _ body: Any? = nil) async throws -> [String: Any] {
    try #require(parsedJSON(try await send(method, path, body)) as? [String: Any])
  }

  func list(_ method: String, _ path: String) async throws -> [[String: Any]] {
    try #require(parsedJSON(try await send(method, path)) as? [Any]).compactMap { $0 as? [String: Any] }
  }

  /// A Gallery row for `user`, as the server's producers write it. Returns its id.
  func notify(_ user: String, _ kind: String, _ fields: [String: Any]) async throws -> String {
    var gallery = fields
    gallery["v"] = 1
    gallery["kind"] = kind
    let row = try await json("POST", "/admin/notifications", [
      "userId": user, "type": "Custom", "level": "info", "title": "\(kind) in English", "data": ["gallery": gallery],
    ])
    return try #require(row["id"] as? String)
  }
}

extension Array where Element == String {
  fileprivate var splitQuery: (String, [(String, [String])]) {
    let query = (count > 1 ? self[1] : "").split(separator: "&").map { pair -> (String, [String]) in
      let halves = pair.split(separator: "=", maxSplits: 1).map(String.init)
      return (halves[0], [halves.count > 1 ? halves[1] : ""])
    }
    return (first ?? "", query)
  }
}
