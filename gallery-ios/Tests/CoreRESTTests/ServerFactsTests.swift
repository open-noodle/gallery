@testable import CoreHTTP
@testable import CoreREST
import CoreAPI
import CoreModel
import Foundation
import Synchronization
import Testing

/// Android's `ServerFactsTest`: Capabilities and compatibility, against what the three servers really answer.
struct ServerFactsTests {
  private func facts(_ server: String) throws -> ServerFacts {
    ServerFacts(
      version: try JSONDecoder().decode(ServerVersion.self, from: recorded(server, "version")),
      features: try JSONDecoder().decode(ServerFeatures.self, from: recorded(server, "features")),
      config: try JSONDecoder().decode(ServerConfig.self, from: recorded(server, "config"))
    )
  }

  private func can(_ facts: ServerFacts) -> Set<Capability> { Set(Capability.allCases.filter { facts.capabilities.contains($0) }) }

  @Test func eachServerOffersWhatItHas() throws {
    #expect(
      try can(facts("gallery-5.11.1")) == [
        .memories, .trash, .map, .declaredSyncTypes, .sharedSpaces, .spaceAlbums, .viewerFavorites, .albumEditors, .spaceAlbumFolders,
        .spaceAlbumHiding, .lockedFolder,
      ])
    #expect(
      try can(facts("gallery-5.2.0")) == [.memories, .trash, .map, .sharedSpaces, .spaceAlbums, .albumEditors, .lockedFolder],
      "by version where nothing is declared")
    #expect(try can(facts("immich-3.4.2")) == [.memories, .trash, .map, .albumEditors, .lockedFolder], "no fork feature on stock Immich")
    for server in ["gallery-5.11.1", "gallery-5.2.0", "immich-3.4.2"] {
      let facts = try facts(server)
      #expect(facts.isComplete && facts.capabilities.loaded && facts.config?.oauthButtonText == "Sign in with Test IdP", "\(server)")
    }
  }

  /// The PIN and the elevated session came with Immich 1.133: an older server shows no locked folder.
  @Test func theLockedFolderCameWithImmich1133() {
    func has(_ version: ServerVersion) -> Bool {
      ServerFacts(version: version, features: ServerFeatures()).capabilities.contains(.lockedFolder)
    }
    #expect(!has(ServerVersion(1, 132, 3)) && has(ServerVersion(1, 133, 0)) && has(ServerVersion(5, 0, 0)))
  }

  /// 5.1 has albums in spaces and no folders, and takes a link into a folder by putting it at the top: only a declaration says so.
  @Test func albumFoldersAreThereOnlyWhereDeclared() {
    func folders(_ version: ServerVersion, _ types: Set<String>?) -> Bool {
      ServerFacts(version: version, features: ServerFeatures(syncRequestTypes: types)).capabilities.contains(.spaceAlbumFolders)
    }
    #expect(folders(ServerVersion(5, 11, 1), ["SharedSpacesV1", "SharedSpaceAlbumsV1", "SharedSpaceAlbumFoldersV1"]))
    #expect(!folders(ServerVersion(6, 0, 0), nil), "never by version")
    #expect(!folders(ServerVersion(5, 11, 1), ["SharedSpacesV1", "SharedSpaceAlbumsV1"]))
    let noAlbums = ServerFacts(version: ServerVersion(5, 11, 1), features: ServerFeatures(syncRequestTypes: ["SharedSpacesV1", "SharedSpaceAlbumFoldersV1"]))
    #expect(!SpaceContext(noAlbums.capabilities).hasAlbumFolders, "folders without albums in spaces lead nowhere")
  }

  /// As the sync asks for them (`requestTypes`): a server that takes the call and never says what is hidden would undo it.
  @Test func anAlbumOfASpaceCanBeHiddenWhereDeclaredAndFrom56WhereNothingIs() {
    func hiding(_ version: ServerVersion, _ types: Set<String>?) -> Bool {
      ServerFacts(version: version, features: ServerFeatures(syncRequestTypes: types, peopleStatistics: false)).capabilities.contains(.spaceAlbumHiding)
    }
    #expect(hiding(ServerVersion(5, 6, 0), nil) && !hiding(ServerVersion(5, 5, 9), nil))
    #expect(hiding(ServerVersion(5, 3, 0), ["SharedSpaceAlbumHiddensV1"]) && !hiding(ServerVersion(5, 11, 1), ["SharedSpaceAlbumsV1"]))
  }

  @Test func aDeclarationBeatsTheVersionBothWaysAndAnEmptyOneIsOne() {
    func spaces(_ version: ServerVersion, _ types: Set<String>?) -> Bool {
      ServerFacts(version: version, features: ServerFeatures(syncRequestTypes: types, peopleStatistics: false)).capabilities.contains(.sharedSpaces)
    }
    #expect(spaces(ServerVersion(3, 4, 2), ["SharedSpacesV1"]), "an unbranded server")
    #expect(!spaces(ServerVersion(6, 0, 0), []))
    #expect(!spaces(ServerVersion(5, 0, 0), nil), "5.0.0 has none")
    #expect(spaces(ServerVersion(5, 0, 1), nil))
  }

  @Test func whatCouldNotBeReadIsNeitherThereNorKnownToBeMissing() throws {
    let known = try facts("gallery-5.11.1"), older = try facts("gallery-5.2.0")
    for partial in [ServerFacts(), ServerFacts(version: known.version, config: known.config), ServerFacts(features: known.features)] {
      #expect(!partial.capabilities.loaded && can(partial).isEmpty)
    }
    #expect(known.updated(by: ServerFacts()) == known)
    let part = known.updated(by: ServerFacts(version: older.version, config: older.config))
    #expect(part.version?.major == 5 && part.version?.minor == 2 && part.features == known.features)
  }

  @Test func aFieldOfAnotherFormTakesNoOtherWithIt() throws {
    let features = try JSONDecoder().decode(ServerFeatures.self, from: Data(#"{"oauth":"yes","passwordLogin":false,"syncRequestTypes":7,"new":{}}"#.utf8))
    #expect(features.oauth == nil && features.passwordLogin == false && features.syncRequestTypes == nil)
    let config = try JSONDecoder().decode(ServerConfig.self, from: Data(#"{"loginPageMessage":null,"trashDays":"30","oauthButtonText":"x"}"#.utf8))
    #expect(config.loginPageMessage == nil && config.trashDays == nil && config.oauthButtonText == "x")
  }

  /// That a mark was sent counts, not what it says, and it is remembered with the rest.
  @Test func aMarkOfAnotherFormIsAMarkAndIsRemembered() throws {
    for (sent, kind) in [("{}", ServerKind.stock), (#"{"peopleStatistics":false}"#, .gallery), (#"{"peopleStatistics":"new"}"#, .gallery)] {
      let facts = ServerFacts(features: try JSONDecoder().decode(ServerFeatures.self, from: Data(sent.utf8)))
      #expect(facts.kind == kind, "\(sent)")
      #expect(try JSONDecoder().decode(ServerFacts.self, from: JSONEncoder().encode(facts)).kind == kind, "\(sent) kept")
    }
  }

  @Test func theVersionWarningIsTheFlutterApps() {
    func warning(_ server: String, _ app: String) -> VersionMismatch? { VersionMismatch(server: ServerVersion(server)!, app: ServerVersion(app)!) }
    #expect(warning("2.0.0", "1.200.0") == .appTooOld)
    #expect(warning("2.0.0", "2.0.0") == nil)
    #expect(warning("2.1.0", "2.0.0") == nil, "only the major counts")
    #expect(warning("1.200.0", "3.0.0") == .serverTooOld)
    #expect(warning("1.200.0", "2.0.0") == nil)
  }

  /// Gallery and Immich number on their own: 3.4.2 is not two majors behind 5.11.1.
  @Test func aStockServerIsComparedWithTheImmichThisAppIsBasedOn() {
    let speaks = SpokenVersions(gallery: ServerVersion(5, 11, 1), immich: ServerVersion(3, 4, 2))
    func warning(_ server: String, _ features: ServerFeatures?) -> VersionMismatch? {
      VersionMismatch(server: ServerFacts(version: ServerVersion(server)!, features: features), speaks: speaks)
    }
    let stock = ServerFeatures(), gallery = ServerFeatures(peopleStatistics: false)
    for fine in ["3.4.2", "3.9.0", "2.7.5"] { #expect(warning(fine, stock) == nil, "\(fine)") }
    for fine in ["4.58.0", "5.0.0", "5.12.0"] { #expect(warning(fine, gallery) == nil, "\(fine)") }
    #expect(warning("1.140.0", stock) == .serverTooOld)
    #expect(warning("4.0.0", stock) == .appTooOld && warning("5.0.1", stock) == .appTooOld && warning("6.0.0", gallery) == .appTooOld)
    #expect(warning("6.0.0", nil) == nil, "nobody knows whose number it is")
  }

  @Test func versionsAreReadAndComparedAsTheFlutterAppDoes() throws {
    for text in ["1.2.3", "v1.2.3", "V1.2.3", "1.2.3-debug", "1.2.3+build.5", "1.2.3-rc4"] { #expect(ServerVersion(text) == ServerVersion(1, 2, 3), "\(text)") }
    for text in ["1.2.3-rc.2", "v1.2.3-rc.2", "1.2.3-rc.2+build.5"] { #expect(ServerVersion(text) == ServerVersion(1, 2, 3, prerelease: 2), "\(text)") }
    for text in ["1.2", "a.b.c", "1.2.3.4", "", "99999999999999999999.1.1"] { #expect(ServerVersion(text) == nil, "\(text)") }
    #expect("\(ServerVersion(1, 2, 3)) \(ServerVersion(1, 151, 0, prerelease: 2))" == "1.2.3 1.151.0-rc.2")
    #expect(ServerVersion(2, 0, 0) > ServerVersion(1, 9, 9) && ServerVersion(1, 3, 0) > ServerVersion(1, 2, 9) && ServerVersion(1, 2, 4) > ServerVersion(1, 2, 3))
    #expect(ServerVersion(1, 2, 3, prerelease: 2) > ServerVersion(1, 2, 3, prerelease: 1), "a later candidate")
    #expect(ServerVersion(1, 2, 3) > ServerVersion(1, 2, 3, prerelease: 9), "the release after its candidates")
    #expect(ServerVersion(2, 0, 0) > ServerVersion(1, 2, 3, prerelease: 9), "a major beats any candidate")
    let candidate = try JSONDecoder().decode(ServerVersion.self, from: Data(#"{"major":5,"minor":12,"patch":0,"prerelease":1,"featureLevel":2}"#.utf8))
    #expect(candidate == ServerVersion(5, 12, 0, prerelease: 1))
  }

  /// Album pinning is Immich 4's feature level 4, said beside the version, as the sync asks for `AlbumsV3` and the Flutter app's
  /// `supportsAlbumPinning` has it. Nothing said, or of another form, is no pinning; what was kept keeps the level of its version.
  @Test func pinningIsFeatureLevelFourSaidWithTheVersion() async throws {
    struct Said: HTTPTransport {
      let version: String
      func execute(_ request: ApiRequest) async throws -> Data { Data((request.path.last == "version" ? version : "{}").utf8) }
    }
    func load(_ level: String?) async -> ServerFacts {
      await ServerFacts.load(Said(version: #"{"major":5,"minor":12,"patch":0"# + (level.map { #","featureLevel":\#($0)"# } ?? "") + "}"))
    }
    for (level, pins) in [("2", false), ("3", false), ("4", true), ("5", true), (#""4""#, false), (nil, false)] as [(String?, Bool)] {
      let facts = await load(level)
      #expect(facts.capabilities.loaded && facts.capabilities.contains(.albumPinning) == pins, "\(level ?? "none")")
    }
    let rc6 = await load("5")
    #expect(rc6.featureLevel == 5)
    #expect(rc6.updated(by: ServerFacts(features: ServerFeatures())).capabilities.contains(.albumPinning), "kept with its version")
    #expect(!rc6.updated(by: await load(nil)).capabilities.contains(.albumPinning), "a version said again without it")
    let kept = try JSONDecoder().decode(ServerFacts.self, from: JSONEncoder().encode(rc6))
    #expect(kept == rc6, "remembered for the next start")
    let before = try JSONDecoder().decode(ServerFacts.self, from: Data(#"{"version":{"major":5,"minor":12,"patch":0},"features":{}}"#.utf8))
    #expect(before.featureLevel == nil && !before.capabilities.contains(.albumPinning), "what an older app kept")
  }

  @Test(.timeLimit(.minutes(1))) func theLiveFactsFollowTheServerAsItComesAndTheAccountAsItGoes() async throws {
    let server = try await LocalServer()
    server.accounts(.number(1), "t0ken")
    let rig = try await SignInRig(SignInRig.Device())
    rig.foreground.set(true)
    guard case let .found(found) = try await rig.signIn.find(server.url("/")) else { throw URLError(.unknown) }
    _ = try await rig.signIn.withPassword(found, "a", "password")
    await eventually("reachable") { rig.connection.link.value?.state == .reachable }
    #expect(rig.facts.state.value.features == nil, "a server that answers with nothing")
    try server.facts()
    await rig.facts.refresh()
    #expect(rig.facts.state.value.isComplete)
    for what in ["version", "features", "config"] { server["/api/server/\(what)"] = nil }
    await rig.facts.refresh()
    #expect(rig.facts.state.value.isComplete, "kept")
    _ = await rig.signIn.signOut()
    #expect(rig.facts.state.value == ServerFacts())
  }
}

/// What the server can do is known before it answers, also after a restart, and only to its own account.
@Suite(.timeLimit(.minutes(1)))
struct RememberedFactsTests {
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
    let trash = Shared(true)
    func execute(_ request: ApiRequest) async throws -> Data {
      switch request.path.last {
      case "version": Data(#"{"major":5,"minor":12,"patch":0}"#.utf8)
      case "features": Data(#"{"trash":\#(trash.value),"syncRequestTypes":["SharedSpacesV1"]}"#.utf8)
      default: Data(#"{"trashDays":30}"#.utf8)
      }
    }
  }

  private let cache = Cache()
  private let server = Server()
  private let account = AccountKey(userId: .number(1), local: "here")
  private let away = ServerLink(address: "x", state: .unreachable), here = ServerLink(address: "x", state: .reachable)

  private func facts(_ account: AccountKey, _ link: ServerLink?) -> (LiveServerFacts, LiveValue<SessionState>, LiveValue<ServerLink?>) {
    let state = LiveValue(SessionState.active(Session(account: account, generation: 1))), link = LiveValue(link)
    return (LiveServerFacts(Sessions(state: state), link: link, cache: cache) { [server] _ in server }, state, link)
  }

  @Test func aStartWithoutTheServerKnowsWhatItKnew() async throws {
    let (first, _, _) = facts(account, here)
    await eventually("read") { first.state.value.isComplete }
    await eventually("kept") { (try? await cache.read(account, "facts")) != nil }
    let (second, _, link) = facts(account, away)
    await eventually("known") { second.state.value.isComplete }
    #expect(second.state.value.config?.trashDays == 30 && second.state.value.capabilities.contains(.trash))
    #expect(second.state.value.features?.syncRequestTypes == ["SharedSpacesV1"])
    // The server has changed its mind meanwhile: what it says now counts.
    server.trash.value = false
    link.set(here)
    await eventually("asked") { second.state.value.features?.trash == false }
    let (third, state, _) = facts(AccountKey(userId: .number(1), local: "another"), away)
    await aMoment()
    #expect(third.state.value == ServerFacts())
    state.set(.active(Session(account: account, generation: 2)))
    await eventually("and back") { third.state.value.isComplete }
    state.set(.signedOut)
    #expect(third.state.value == ServerFacts(), "nothing outlives its account")
  }

  @Test func whatALaterVersionLeftInTheCacheIsNotAnError() async throws {
    try await cache.write(account, "facts", "[1]")
    let (facts, _, _) = facts(account, nil)
    await aMoment()
    #expect(facts.state.value == ServerFacts())
  }
}
