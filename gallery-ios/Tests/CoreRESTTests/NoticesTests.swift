@testable import CoreHTTP
@testable import CoreREST
import CoreAPI
import CoreModel
import Foundation
import Synchronization
import Testing

private let family = RemoteId.number(7)
/// 2026-12-14 12:00 in Berlin.
private let noon: Int64 = 1_797_246_000_000

/// A server of Gallery's notifications: what it was sent, and its answers by path.
private final class NoticeServer: HTTPTransport {
  let sent = Shared<[String]>([])
  let rows = Shared<[String]>([])
  let registeredAt = Shared("2026-12-10T00:00:00.000Z")
  /// The `PUT /notifications` refusals: by the ids sent.
  let refuse = Shared<@Sendable ([String]) -> AppError?>({ _ in nil })
  let spaceAnswer = Shared<AppError?>(nil)
  let read = Shared<[String]>([])

  func execute(_ request: ApiRequest) async throws -> Data {
    let query = request.query.map { "\($0.0)=\($0.1.joined(separator: ","))" }.joined(separator: "&")
    let body = request.body.map { String(decoding: $0, as: UTF8.self) } ?? ""
    let line = "\(request.method) \(request.path.joined(separator: "/"))" + (query.isEmpty ? "" : "?" + query) + (body.isEmpty ? "" : " " + body)
    sent.change { $0.append(line) }
    switch (request.method, request.path.joined(separator: "/")) {
    case ("POST", "gallery/notifications/devices/check-in"): return Data(#"{"registeredAt":"\#(registeredAt.value)"}"#.utf8)
    case (_, "gallery/notifications/preferences"):
      return Data(#"{"kinds":[{"kind":"spaceNewAssets","value":"on","allowedValues":["on","off"],"default":"on"},{"kind":"cleanup","value":"off","allowedValues":["on","off"],"default":"off"}]}"#.utf8)
    case ("GET", "notifications"): return Data(("[" + rows.value.joined(separator: ",") + "]").utf8)
    case ("PUT", "notifications"):
      let ids = ((parsedJSON(request.body ?? Data()) as? [String: Any])?["ids"] as? [String]) ?? []
      if let error = refuse.value(ids) { throw error }
      read.change { $0 += ids }
      return Data()
    case ("GET", "shared-spaces"):
      // Two spaces of one name; only the viewer's own member row carries its settings.
      let me = RemoteId.number(1), anna = RemoteId.number(2)
      return Data(#"""
        [{"id":"\#(family)","name":"Family","members":[{"userId":"\#(anna)"},{"userId":"\#(me)","notifyNewAssets":true,"notifyMutedUntil":"2026-12-21T00:00:00.000Z"}]},
         {"id":"\#(RemoteId.number(8))","name":"Family","members":[{"userId":"\#(me)","notifyNewAssets":false,"notifyMutedUntil":null}]},
         {"id":"\#(RemoteId.number(9))","name":"Book club","members":[]}]
        """#.utf8)
    case ("GET", "shared-spaces/\(family)"):
      if let error = spaceAnswer.value { throw error }
      return Data(#"{"id":"\#(family)","name":"Family","members":[{"userId":"\#(RemoteId.number(1))","notifyNewAssets":false,"notifyMutedUntil":"2026-12-21T00:00:00.000Z"}]}"#.utf8)
    default: return Data("{}".utf8)
    }
  }
}

private final class Cache: ServerCache {
  let kept = Mutex<[String: String]>([:])
  func read(_ account: AccountKey, _ key: String) async throws -> String? { kept.withLock { $0["\(account.local) \(key)"] } }
  func write(_ account: AccountKey, _ key: String, _ value: String) async throws { kept.withLock { $0["\(account.local) \(key)"] = value } }
  func clear(_: AccountKey) async throws { kept.withLock { $0 = [:] } }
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

/// The system's notifications, as a list.
final class FakeNoticeSystem: NoticeSystem {
  let state = Mutex((permission: NoticePermission.allowed, askedQuietly: 0, shown: [String: PlannedNotice](), withdrawn: [String](), all: 0))
  var shown: [String: PlannedNotice] { state.withLock { $0.shown } }
  func permission() async -> NoticePermission { state.withLock { $0.permission } }
  func askQuietly() async {
    state.withLock { state in
      state.askedQuietly += 1
      if state.permission == .notAsked { state.permission = .provisional }
    }
  }
  func post(_ notices: [PlannedNotice]) async { state.withLock { for notice in notices { $0.shown[notice.id] = notice } } }
  func withdraw(_ identifiers: [String]) async {
    state.withLock { state in
      for id in identifiers { state.shown[id] = nil }
      state.withdrawn += identifiers
    }
  }
  func withdrawAll() async {
    state.withLock { state in
      state.shown = [:]
      state.all += 1
    }
  }
}

func galleryRow(_ id: String, _ kind: String, _ fields: String, created: String = "2026-12-14T10:00:00.000Z") -> String {
  #"{"id":"\#(id)","type":"Custom","level":"info","title":"English \#(id)","createdAt":"\#(created)","data":{"gallery":{"v":1,"kind":"\#(kind)",\#(fields)}}}"#
}

func spaceRow(_ id: String, _ space: RemoteId, _ actor: String, _ count: Int, created: String = "2026-12-14T10:00:00.000Z") -> String {
  galleryRow(id, "spaceNewAssets", #""spaceId":"\#(space)","spaceName":"Family","actorIds":["id-\#(actor)"],"actorNames":["\#(actor)"],"actorCount":1,"count":\#(count)"#, created: created)
}

/// Gallery's notifications on this phone: what is asked of the server, and what is posted and withdrawn.
struct NoticesTests {
  private let server = NoticeServer()
  private let system = FakeNoticeSystem()
  private let cache = Cache()
  private let account = AccountKey(userId: .number(1), local: "here")
  private let facts: LiveValue<ServerFacts>
  private let state: LiveValue<SessionState>
  private let notices: LiveNotices

  init() {
    facts = LiveValue(ServerFacts(version: ServerVersion(5, 12, 0), features: Self.features(true)))
    state = LiveValue(.active(Session(account: account, generation: 1)))
    var parts = LiveNotices.Parts(
      sessions: Sessions(state: state), facts: facts, cache: cache, transport: { [server] _ in server }, system: system,
      times: { NoticeTimes(from: 0, until: 0, memoryAt: 9 * 60) }
    )
    parts.now = { noon }
    parts.zone = { TimeZone(identifier: "Europe/Berlin")! }
    notices = LiveNotices(parts)
  }

  private static func features(_ on: Bool?) -> ServerFeatures {
    var features = ServerFeatures()
    features.galleryNotifications = on
    return features
  }

  /// A new app against an older Gallery or stock Immich: no check-in, no polling.
  @Test func withoutTheCapabilityNothingIsAsked() async {
    facts.set(ServerFacts(version: ServerVersion(3, 4, 2), features: Self.features(nil)))
    await notices.run()
    facts.set(ServerFacts(version: ServerVersion(5, 11, 0), features: Self.features(false)))
    await notices.run()
    #expect(server.sent.value.isEmpty && system.shown.isEmpty && !notices.isAvailable)
  }

  @Test func aRunChecksInReadsTheSettingsAndTheUnreadRowsAndPosts() async throws {
    server.rows.value = [spaceRow("a", family, "Anna", 3)]
    await notices.run()
    #expect(server.sent.value == [
      #"POST gallery/notifications/devices/check-in {"permission":"allowed","platform":"ios"}"#,
      "GET gallery/notifications/preferences", "GET notifications?type=Custom&unread=true",
    ])
    let shown = try #require(system.shown["gallery.notice.space.\(family)"])
    #expect(shown.wording == .newPhotos(actors: ["Anna"], actorCount: 1, count: 3, space: "Family") && shown.rows == ["a"])
  }

  /// Until the moment of value, iOS delivers quietly: the device says so.
  @Test func neverAskedItAsksQuietlyAndChecksInAsProvisional() async {
    system.state.withLock { $0.permission = .notAsked }
    await notices.run()
    #expect(system.state.withLock { $0.askedQuietly } == 1)
    #expect(server.sent.value.first == #"POST gallery/notifications/devices/check-in {"permission":"provisional","platform":"ios"}"#)
  }

  @Test func refusedItChecksInAsDeniedAndPostsNothing() async {
    system.state.withLock { $0.permission = .denied }
    server.rows.value = [spaceRow("a", family, "Anna", 3)]
    await notices.run()
    #expect(server.sent.value == [#"POST gallery/notifications/devices/check-in {"permission":"denied","platform":"ios"}"#])
    #expect(system.shown.isEmpty)
  }

  @Test func rowsOfAnotherFormOrKindTakeNothingWithThem() throws {
    func row(_ text: String) -> NoticeRow? { (parsedJSON(Data(text.utf8)) as? [String: Any]).flatMap(NotificationCalls.row) }
    #expect(row(galleryRow("x", "favouritePerson", #""personId":"p""#)) == nil, "a kind of a newer server")
    #expect(row(#"{"id":"x","type":"Custom","title":"t","createdAt":"2026-12-14T10:00:00Z","data":{"other":1}}"#) == nil, "not Gallery's")
    #expect(row(galleryRow("x", "spaceInvite", #""spaceName":"F""#)) == nil, "no space to open")
    let bare = try #require(row(galleryRow("x", "spaceInvite", #""spaceId":"\#(family)""#)))
    #expect(bare.wording == .server("English x"), "the server's English where its fields are missing")
    let memory = try #require(row(galleryRow("m", "memory", #""memoryId":"\#(family)","memoryType":"on_this_day","yearsAgo":3,"assetCount":12,"expiresAt":"2026-12-15T00:00:00Z""#)))
    #expect(memory.target == .memory(family) && memory.wording == .memory(type: "on_this_day", yearsAgo: 3, count: 12) && memory.expiresAt == 1_797_292_800_000)
    #expect(try #require(row(galleryRow("c", "cleanup", #""newCount":12,"queues":{"blurry":12}"#))).wording == .cleanup(count: 12))
  }

  /// What was read on the web, or on another phone, goes from this one at the next run.
  @Test func aRowReadElsewhereIsWithdrawn() async {
    server.rows.value = [spaceRow("a", family, "Anna", 3), galleryRow("i", "spaceInvite", #""spaceId":"\#(family)","spaceName":"F","inviterName":"T""#)]
    await notices.run()
    #expect(system.shown.count == 2)
    server.rows.value = [spaceRow("a", family, "Anna", 3)]
    await notices.run()
    #expect(Set(system.shown.keys) == ["gallery.notice.space.\(family)"] && system.state.withLock { $0.withdrawn } == ["gallery.notice.row.i"])
  }

  /// Dismissed: its rows are told read; a refused batch goes row by row, a refused row counts as told, no answer waits.
  @Test func readRowsReachTheServerThroughAnOutbox() async throws {
    server.refuse.value = { _ in AppError.offline }
    _ = await notices.respond(NoticeResponse(id: "gallery.notice.space.\(family)", kind: .spaceNewAssets, target: .space(family), rows: ["a", "b"], action: .dismiss))
    #expect(server.read.value.isEmpty)
    server.refuse.value = { ids in ids.count > 1 ? .validation(nil) : ids == ["b"] ? .gone : nil }
    await notices.run()
    #expect(server.read.value == ["a"])
    server.refuse.value = { _ in nil }
    await notices.run()
    #expect(server.read.value == ["a"], "b was refused: it is not asked again")
    let marks = server.sent.value.filter { $0.hasPrefix("PUT notifications") }
    #expect(marks.count == 4 && marks.allSatisfy { $0.contains(#""readAt":"2026-12-14T11:00:00Z""#) })
  }

  @Test func turnOffAndMuteForAWeekChangeTheSettingAndReadTheRows() async {
    _ = await notices.respond(NoticeResponse(id: "s", kind: .spaceNewAssets, target: .space(family), rows: ["a"], action: .turnOff))
    _ = await notices.respond(NoticeResponse(id: "s", kind: .spaceNewAssets, target: .space(family), rows: ["b"], action: .muteWeek))
    _ = await notices.respond(NoticeResponse(id: "i", kind: .spaceInvite, target: .space(family), rows: ["c"], action: .turnOff))
    _ = await notices.respond(NoticeResponse(id: "m", kind: .memory, target: .memory(.number(9)), rows: ["d"], action: .turnOff))
    let changes = server.sent.value.filter { $0.hasPrefix("PATCH") }
    #expect(changes == [
      #"PATCH shared-spaces/\#(family)/members/me/preferences {"notifyNewAssets":false}"#,
      #"PATCH shared-spaces/\#(family)/members/me/preferences {"notifyMutedUntil":"2026-12-21T11:00:00Z"}"#,
      #"PATCH gallery/notifications/preferences {"values":{"spaceInvite":"off"}}"#,
      #"PATCH gallery/notifications/preferences {"values":{"memory":"off"}}"#,
    ])
    #expect(server.read.value == ["a", "b", "c", "d"])
  }

  @Test func openingLeadsThereOrSaysItIsNoLongerThere() async {
    func open(_ target: NoticeTarget) async -> NoticeOpening {
      await notices.respond(NoticeResponse(id: "x", kind: .spaceInvite, target: target, rows: ["r"], action: .open))
    }
    #expect(await open(.space(family)) == .route(.space(family)))
    #expect(await open(.cleanup) == .route(.cleanup))
    #expect(await open(.summary) == .app)
    server.spaceAnswer.value = .gone
    #expect(await open(.space(family)) == .unavailable)
    server.spaceAnswer.value = .forbidden
    #expect(await open(.space(family)) == .unavailable)
    server.spaceAnswer.value = .offline
    #expect(await open(.space(family)) == .route(.space(family)), "only an answer says it is gone")
    #expect(server.read.value == ["r", "r", "r", "r", "r", "r"])
  }

  @Test func signingOutWithdrawsEverything() async throws {
    server.rows.value = [spaceRow("a", family, "Anna", 3)]
    await notices.run()
    try await notices.endHook().onEnd(account, .signedOut)
    #expect(system.shown.isEmpty && system.state.withLock { $0.all } == 1)
  }

  /// The ledger is the account's: another one that signs in here starts with nothing posted.
  @Test func whatWasPostedIsKeptPerAccount() async {
    server.rows.value = [spaceRow("a", family, "Anna", 3)]
    await notices.run()
    #expect(cache.kept.withLock { $0.keys.sorted() } == ["here notices"])
    state.set(.active(Session(account: AccountKey(userId: .number(2), local: "other"), generation: 2)))
    await system.withdrawAll()
    await notices.run()
    #expect(system.shown.count == 1, "posted anew for the other account")
    #expect(cache.kept.withLock { $0.keys.sorted() } == ["here notices", "other notices"])
  }

  /// The space's page is open: its notification goes and is not posted again while it stays.
  @Test func theSpaceOnScreenHasNoNotification() async {
    server.rows.value = [spaceRow("a", family, "Anna", 3)]
    await notices.run()
    notices.looking(at: family)
    await eventually("withdrawn") { system.shown.isEmpty }
    server.rows.value = [spaceRow("a", family, "Anna", 3), spaceRow("b", family, "Tom", 1)]
    await notices.run()
    #expect(system.shown.isEmpty)
    await eventually("told") { server.read.value.contains("a") }
  }

  /// One row per space of the server's list, each with the viewer's own choice; a space without the viewer's row is on.
  @Test func eachSpaceOfTheListIsOneRowWithItsOwnChoice() async throws {
    let spaces = try await notices.spaces()
    #expect(spaces == [
      SpaceNotice(id: family, name: "Family", isOn: true, mutedUntil: 1_797_811_200_000),
      SpaceNotice(id: .number(8), name: "Family", isOn: false, mutedUntil: nil),
      SpaceNotice(id: .number(9), name: "Book club", isOn: true, mutedUntil: nil),
    ])
  }

  @Test func theSettingsReadTheViewersOwnRow() async throws {
    let space = try #require(try await notices.space(family))
    #expect(space == SpaceNotice(id: family, name: "Family", isOn: false, mutedUntil: 1_797_811_200_000))
    try await notices.setSpace(family, isOn: true, mutedUntil: nil)
    #expect(server.sent.value.last == #"PATCH shared-spaces/\#(family)/members/me/preferences {"notifyMutedUntil":null,"notifyNewAssets":true}"#)
    facts.set(ServerFacts())
    await #expect(throws: AppError.self) { try await notices.preferences() }
  }
}
