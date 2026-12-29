@testable import CoreHTTP
@testable import CoreREST
import CoreAPI
import CoreModel
import Foundation
import Synchronization
import Testing

struct AccountFactsTests {
  @Test func theQuotaIsShownAndWithoutOneTheServersDisk() throws {
    var facts = AccountFacts()
    #expect(facts.usage == nil)
    facts.storage = try JSONDecoder().decode(
      ServerStorage.self, from: Data(#"{"diskUse":"42.0 GiB","diskSize":"100.0 GiB","diskUsagePercentage":42.5}"#.utf8)
    )
    #expect(facts.usage?.used == "42.0 GiB" && facts.usage?.total == "100.0 GiB" && facts.usage?.fraction == 0.425)
    var user = AccountUser()
    user.quotaSizeInBytes = 0
    facts.user = user
    #expect(facts.usage?.total == "100.0 GiB", "no quota")
    facts.user?.quotaSizeInBytes = 10 << 30
    facts.user?.quotaUsageInBytes = 5 << 30
    #expect(facts.usage?.used == "5.0 GiB" && facts.usage?.total == "10.0 GiB" && facts.usage?.fraction == 0.5)
    facts.user?.quotaUsageInBytes = 15 << 30
    #expect(facts.usage?.fraction == 1, "more than everything is a full bar")
  }

  @Test func sizesReadAsTheServerWritesThem() {
    let sizes: [(Int64, String)] = [
      (0, "0 B"), (1_023, "1023 B"), (1_024, "1.0 KiB"), (1_536, "1.5 KiB"), (1 << 30, "1.0 GiB"), (5 << 40, "5.0 TiB"), (.max, "8.0 EiB"),
    ]
    for (bytes, text) in sizes { #expect(formatBytes(bytes) == text) }
  }

  @Test func whatAServerSendsInAnotherFormTakesNothingWithIt() throws {
    let user = try JSONDecoder().decode(AccountUser.self, from: Data(#"""
      {"name":"A‮\nB","email":7,"isAdmin":"yes","quotaSizeInBytes":null,"profileImagePath":"x"}
      """#.utf8))
    #expect(user.email == "" && !user.isAdmin && user.profileImagePath == "x" && user.quotaSizeInBytes == nil)
    #expect(!user.name.contains("\n") && !user.name.contains("\u{202e}"), "the name is one line and as it reads")
    let storage = try JSONDecoder().decode(ServerStorage.self, from: Data(#"{"diskUse":1,"diskUsagePercentage":"x"}"#.utf8))
    #expect(storage == ServerStorage())
  }
}

struct VersionNoticeTests {
  private func notice(
    _ server: String?, newest: String? = nil, app: String = "5.11.1", newestApp: String? = nil, admin: Bool = false
  ) -> VersionNotice? {
    VersionNotice(
      ServerFacts(version: server.flatMap { ServerVersion($0) }, features: ServerFeatures()), newest: newest.flatMap { ServerVersion($0) },
      app: ServerVersion(app)!, newestApp: newestApp.flatMap { ServerVersion($0) }, isAdmin: admin
    )
  }

  @Test func onlyAnAdministratorIsToldThatTheServerIsOutOfDateAndOnlyOfAReleaseThereIs() {
    #expect(notice("5.11.1", newest: "5.12.0", admin: true) == .serverOutOfDate)
    #expect(notice("5.11.1", newest: "5.12.0") == nil)
    #expect(notice("5.10.0", admin: true) == nil, "older than the app, and nothing newer is known")
    #expect(notice("5.10.0", newest: "5.11.1", admin: true) == .serverOutOfDate)
  }

  /// The same the other way round: an app ahead of the newest server release does not mean that a newer server exists.
  @Test func anAppAheadOfTheNewestServerReleaseSaysNothing() {
    #expect(notice("6.0.0", newest: "6.0.0", app: "6.0.1", admin: true) == nil)
    #expect(notice("6.0.0", newest: "6.0.0", app: "6.1.0", admin: true) == nil)
    #expect(notice("6.0.0", newest: "5.12.0", app: "6.0.1", admin: true) == nil)
    #expect(notice("5.12.0", newest: "6.0.0", app: "6.0.1", admin: true) == .serverOutOfDate, "a release there is still is")
  }

  /// The app and the server are released apart: a server ahead of the app does not mean that a newer app exists.
  @Test func theAppIsOutOfDateOnlyWhenANewerAppExists() {
    #expect(notice("5.12.0") == nil && notice("6.0.0") == nil && notice("6.0.0", admin: true) == nil, "no newer app is known")
    #expect(notice("5.12.0", newest: "5.12.0") == nil, "the newest server is not the newest app")
    #expect(notice("5.12.0", newestApp: "5.11.1") == nil, "this app is the newest")
    #expect(notice("5.12.0", newestApp: "5.12.0") == .appOutOfDate && notice("6.0.0", newestApp: "6.0.0", admin: true) == .appOutOfDate)
  }

  @Test func everyoneIsToldThatTheAppIsOutOfDateButNotForAPatch() {
    #expect(notice("5.11.2", newestApp: "5.11.2") == nil && notice("5.11.1", newestApp: "5.11.1") == nil)
    #expect(notice("5.12.0", newest: "5.13.0", newestApp: "5.12.0") == nil, "the server's is asked first, and hidden from who cannot update it")
  }

  @Test func aServerThatSaysOtherThingsAndNoVersionIsOneThatCouldNotBeChecked() {
    #expect(notice(nil) == .unknown)
    #expect(VersionNotice(ServerFacts(), newest: nil, app: ServerVersion(5, 0, 0), isAdmin: true) == nil, "not read yet")
  }
}

@Suite(.timeLimit(.minutes(1)))
struct LiveAccountTests {
  private final class Cache: ServerCache {
    private let kept = Mutex<[String: String]>([:])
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

  private final class Server: HTTPTransport {
    let user = Shared(#"{"name":"Anna","email":"a@x","profileImagePath":"p","profileChangedAt":"1"}"#)
    let isUp = Shared(true)
    let sent = Shared<[ApiRequest]>([])
    let downloads = Shared<[String]>([])
    let refuses = Shared<AppError?>(nil)

    func execute(_ request: ApiRequest) async throws -> Data {
      if !isUp.value { throw AppError.unreachable }
      sent.change { $0.append(request) }
      if request.method == "POST", let error = refuses.value { throw error }
      return switch request.path {
      case ["users", "me"]: Data(user.value.utf8)
      case ["server", "storage"]: Data(#"{"diskUse":"1 GiB","diskSize":"2 GiB","diskUsagePercentage":50}"#.utf8)
      default: Data("{}".utf8)
      }
    }
  }

  private let cache = Cache()
  private let server = Server()
  private let anna = AccountKey(userId: .number(1), local: "anna"), ben = AccountKey(userId: .number(2), local: "ben")
  private let away = ServerLink(address: "x", state: .unreachable), here = ServerLink(address: "x", state: .reachable)

  private func make(
    _ account: AccountKey, _ link: ServerLink?
  ) -> (account: LiveAccount, state: LiveValue<SessionState>, link: LiveValue<ServerLink?>) {
    let state = LiveValue(SessionState.active(Session(account: account, generation: 1))), link = LiveValue(link), server = server
    let account = LiveAccount(Sessions(state: state), link: link, cache: cache, transport: { _ in server }) { _, path, query in
      if !server.isUp.value { throw AppError.unreachable }
      server.downloads.change { $0.append(path.joined(separator: "/") + " \(query.first?.1.first ?? "")") }
      return Data("picture \(server.downloads.value.count)".utf8)
    }
    return (account, state, link)
  }

  @Test func whoIsSignedInAndTheirPictureAreReadOnceTheServerAnswers() async throws {
    let rig = make(anna, away)
    await aMoment()
    #expect(rig.account.facts.value == AccountFacts() && server.sent.value.isEmpty)
    rig.link.set(here)
    await eventually("picture") { rig.account.picture.value != nil }
    #expect(rig.account.facts.value.user?.name == "Anna" && rig.account.facts.value.usage?.total == "2 GiB")
    #expect(server.downloads.value == ["users/\(anna.userId)/profile-image 1"])
    await rig.account.refresh()
    #expect(server.downloads.value.count == 1, "the same version is not fetched again")
    server.user.value = #"{"name":"Anna","profileImagePath":"p","profileChangedAt":"2"}"#
    await rig.account.refresh()
    #expect(server.downloads.value.count == 2 && rig.account.picture.value?.version == "2")
  }

  @Test func aStartWithoutTheServerKnowsThemStill() async throws {
    let first = make(anna, here)
    await eventually("picture") { first.account.picture.value != nil }
    server.isUp.value = false
    let second = make(anna, away)
    await eventually("known") { second.account.picture.value != nil }
    #expect(second.account.facts.value == first.account.facts.value && second.account.picture.value == first.account.picture.value)
    await second.account.refresh()
    #expect(second.account.facts.value.user?.name == "Anna", "what is shown stays when the server cannot be reached")
  }

  @Test func nobodySeesTheOneBefore() async throws {
    let rig = make(anna, here)
    await eventually("picture") { rig.account.picture.value != nil }
    server.isUp.value = false
    rig.state.set(.active(Session(account: ben, generation: 2)))
    #expect(rig.account.facts.value == AccountFacts() && rig.account.picture.value == nil)
    await aMoment()
    #expect(rig.account.facts.value == AccountFacts() && rig.account.picture.value == nil)
    rig.state.set(.signedOut)
    #expect(rig.account.facts.value == AccountFacts())
  }

  @Test func aPictureThatIsTakenAwayGoesForGood() async throws {
    let rig = make(anna, here)
    await eventually("picture") { rig.account.picture.value != nil }
    server.user.value = #"{"name":"Anna","profileImagePath":"","profileChangedAt":"3"}"#
    await rig.account.refresh()
    #expect(rig.account.picture.value == nil)
    let next = make(anna, away)
    await eventually("known") { next.account.facts.value.user != nil }
    await aMoment()
    #expect(next.account.picture.value == nil)
  }

  @Test func settingOneSendsTheFileAndReadsWhatTheServerMadeOfIt() async throws {
    let rig = make(anna, here)
    await eventually("picture") { rig.account.picture.value != nil }
    server.user.value = #"{"name":"Anna","profileImagePath":"p","profileChangedAt":"9"}"#
    try await rig.account.setPicture(jpeg: Data([0xFF, 0xD8, 0x00, 0x0D, 0x0A]))
    let request = try #require(server.sent.value.first { $0.method == "POST" })
    #expect(request.path == ["users", "profile-image"] && request.contentType.hasPrefix("multipart/form-data; boundary="))
    let boundary = try #require(request.contentType.split(separator: "=").last.map(String.init))
    let body = try #require(request.body)
    var expected = Data("--\(boundary)\r\nContent-Disposition: form-data; name=\"file\"; filename=\"profile-picture.jpg\"\r\n".utf8)
    expected += Data("Content-Type: image/jpeg\r\n\r\n".utf8) + Data([0xFF, 0xD8, 0x00, 0x0D, 0x0A]) + Data("\r\n--\(boundary)--\r\n".utf8)
    #expect(body == expected)
    #expect(rig.account.picture.value?.version == "9")
  }

  @Test func whenTheServerRefusesItTheOldOneStays() async throws {
    let rig = make(anna, here)
    await eventually("picture") { rig.account.picture.value != nil }
    server.refuses.value = .validation("too large")
    await #expect(throws: AppError.self) { try await rig.account.setPicture(jpeg: Data([1])) }
    #expect(rig.account.picture.value?.version == "1")
    rig.state.set(.signedOut)
    await #expect(throws: AppError.self) { try await rig.account.setPicture(jpeg: Data([1])) }
  }
}
