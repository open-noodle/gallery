import CoreAPI
import CoreHTTP
import CoreModel
import Foundation
import Testing
@testable import CoreREST

/// Links, partners and activity against what three real servers answered: current Gallery, an older Gallery (5.1) and stock
/// Immich, recorded for Android (`gallery-android/tools/record_sharing.py`, commit 90eaed5b609) and copied to
/// gallery-ios/fixtures/sharing_contract. Every recording is replayed, each once; a request that was not recorded fails.
struct SharingContractTests {
  static let servers = ["gallery", "old", "immich"]

  struct Recorded {
    let server: String
    let all: [Contract]
    let world: [String: String]

    init(_ server: String) {
      self.server = server
      let dir = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
        .appendingPathComponent("fixtures/sharing_contract/\(server)")
      var all: [Contract] = []
      var world: [String: String] = [:]
      for file in (try? FileManager.default.contentsOfDirectory(atPath: dir.path).sorted()) ?? [] where file.hasSuffix(".json") {
        guard let data = try? Data(contentsOf: dir.appendingPathComponent(file)), let json = parsedJSON(data) as? [String: Any] else {
          continue
        }
        if file == "world.json" {
          world = json.compactMapValues { $0 as? String }
          continue
        }
        guard let request = json["request"] as? [String: Any], let response = json["response"] as? [String: Any],
              let status = response["status"] as? Int else { continue }
        all.append(Contract(name: String(file.dropLast(5)), request: request, status: status, answer: response["body"]))
      }
      self.all = all
      self.world = world
    }

    func id(_ label: String) -> RemoteId { RemoteId(world[label] ?? "") ?? RemoteId(high: 0, low: 0) }
    /// The recorder put ids where it needed unique words (slugs).
    func text(_ label: String) -> String { world[label] ?? "" }
    var names: [String] { all.map { String($0.name.dropFirst(4)) } }

    /// A server that answers these recordings once each.
    func serving(_ names: String...) -> ContractServer {
      ContractServer(all.filter { names.contains(String($0.name.dropFirst(4))) }, onceEach: true)
    }
  }

  /// What each walk served, to check that every recording is used.
  final class Served: @unchecked Sendable {
    private let lock = NSLock()
    private var names: Set<String> = []
    func add(_ server: ContractServer, expected: Int, _ where: String) {
      #expect(server.unmatched == [], "\(`where`)")
      #expect(server.served.count == expected, "\(`where`) \(server.served)")
      lock.withLock { names.formUnion(server.served) }
    }
    var all: Set<String> { lock.withLock { names } }
  }

  static func at(_ text: String) -> Int64 { serverMillis(text) ?? -1 }

  // MARK: Links (26)

  @Test(arguments: servers) func links(_ server: String) async throws {
    let r = Recorded(server), served = Served()
    func calls(_ s: ContractServer, knows: Bool = server == "gallery") -> SharedLinkCalls {
      SharedLinkCalls(s.caller) { knows }
    }

    var s = r.serving("links")
    let all = try await calls(s).links()
    served.add(s, expected: 1, "links")
    #expect(all.count == (server == "old" ? 5 : 6))
    let summer = try #require(all.first { $0.id == r.id("link") })
    #expect(summer.options.description == "Summer" && summer.options.slug == r.text("slug"))
    #expect(summer.options.expiresAt == Self.at("2031-02-03T04:05:06Z"))
    #expect(!summer.isOfAlbum && summer.albumName == nil && summer.thumbnail == r.id("a") && summer.photos == 1)
    let alps = try #require(all.first { $0.id == r.id("ofAlbum") })
    #expect(alps.isOfAlbum && alps.albumName == "Alps" && alps.options.allowUpload && alps.options.expiresAt == nil)
    #expect(all.contains { !$0.options.showMetadata && !$0.options.allowDownload })
    #expect(all.allSatisfy { $0.key.count > 20 && $0.createdAt > Self.at("2026-01-01T00:00:00Z") })

    s = r.serving("links-none")
    #expect(try await calls(s).links().isEmpty)
    served.add(s, expected: 1, "links-none")

    s = r.serving("link-create")
    let options = LinkOptions(description: "Summer", password: "secret", slug: r.text("slug"), expiresAt: Self.at("2031-02-03T04:05:06Z"))
    let made = try await calls(s).create(LinkDraft(assets: [r.id("a"), r.id("b")], options: options))
    #expect(made.id == r.id("link") && made.options == options && made.thumbnail == r.id("a"))
    served.add(s, expected: 1, "link-create")

    s = r.serving("link-create-private")
    let draft = LinkDraft(assets: [r.id("b")], options: LinkOptions(allowDownload: true, showMetadata: false))
    #expect(try await calls(s).create(draft).options.allowDownload == false, "an original shows its metadata")
    served.add(s, expected: 1, "link-create-private")

    s = r.serving("link-create-album")
    let album = try await calls(s).create(LinkDraft(album: r.id("album"), options: LinkOptions(allowUpload: true)))
    #expect(album.id == r.id("ofAlbum") && album.isOfAlbum)
    served.add(s, expected: 1, "link-create-album")

    // The server lets an album's editors make a link; the app offers it to its owner, as Flutter does (SharingRights).
    s = r.serving("link-create-album-as-editor")
    _ = try await calls(s).create(LinkDraft(album: r.id("bensAlbum")))
    served.add(s, expected: 1, "link-create-album-as-editor")

    // As if this server knew links of spaces: Gallery takes it, Immich ignores the space, the older Gallery refuses the
    // whole link, which is why the space is left out there.
    s = r.serving("link-create-space")
    let space = LinkDraft(assets: [r.id("a"), r.id("bens")], space: r.id("space"), contributed: 1)
    let spaced = await Result { try await calls(s, knows: true).create(space) }
    if server == "old" {
      #expect(spaced.failure == Failure(.validation("Not found or no asset.share access")))
    } else {
      #expect(spaced.failure == nil)
    }
    served.add(s, expected: 1, "link-create-space")
    s = r.serving("link-create-space-album")
    _ = try await calls(s, knows: true).create(LinkDraft(album: r.id("album"), space: r.id("space")))
    served.add(s, expected: 1, "link-create-space-album")

    s = r.serving("link-create-not-mine")
    let refused = await Result { try await calls(s).create(LinkDraft(assets: [r.id("secret")])) }
    #expect(refused.failure == Failure(.validation("Not found or no asset.share access")))
    served.add(s, expected: 1, "link-create-not-mine")

    s = r.serving("link-create-slug-taken")
    let taken = await Result { try await calls(s).create(LinkDraft(assets: [r.id("a")], options: LinkOptions(slug: r.text("slug")))) }
    #expect(isSlugTaken(taken.failure.map(\.app)))
    served.add(s, expected: 1, "link-create-slug-taken")

    s = r.serving("link-edit-unknown")
    let unknown = SharedLink(id: r.id("stranger"), key: "k")
    var no = unknown.options
    no.description = "No"
    let missing = await Result { try await calls(s).edit(unknown, from: unknown.options, to: no) }
    #expect(missing.failure == Failure(.validation("Shared link not found")))
    served.add(s, expected: 1, "link-edit-unknown")

    let before = LinkOptions(description: "Summer", password: "secret", slug: "x", expiresAt: Self.at("2031-02-03T04:05:06Z"))
    s = r.serving("link-edit")
    let link = SharedLink(id: r.id("link"), key: "k", albumName: "kept", photos: 2, thumbnail: r.id("a"), options: before)
    let now = LinkOptions(
      description: "Autumn", password: "other", slug: r.text("other"), expiresAt: Self.at("2031-03-03T04:05:06Z"), allowUpload: true,
      allowDownload: true, showMetadata: false)
    let changed = try await calls(s).edit(link, from: before, to: now)
    var expected = now
    expected.allowDownload = false
    #expect(changed.options == expected)
    #expect(changed.albumName == "kept" && changed.photos == 2 && changed.thumbnail == r.id("a"), "what the answer does not say")
    served.add(s, expected: 1, "link-edit")

    s = r.serving("link-edit-clear")
    let cleared = try await calls(s).edit(SharedLink(id: r.id("link"), key: "k", options: before), from: before, to: LinkOptions())
    #expect(cleared.options.description == "" && cleared.options.password == "" && cleared.options.slug == "")
    #expect(cleared.options.expiresAt == nil)
    served.add(s, expected: 1, "link-edit-clear")

    s = r.serving("link-edit-one")
    let closed = LinkOptions(allowDownload: false, showMetadata: false)
    let one = try await calls(s).edit(SharedLink(id: r.id("link"), key: "k", options: closed), from: closed, to: LinkOptions())
    #expect(one.options.allowDownload && one.options.showMetadata)
    served.add(s, expected: 1, "link-edit-one")

    s = r.serving("links-edited")
    let edited = try await calls(s).links()
    #expect(edited.first { $0.id == r.id("link") }?.options.description == "")
    served.add(s, expected: 1, "links-edited")

    for name in ["link-delete", "link-delete-again"] {
      s = r.serving(name)
      try await calls(s).delete(r.id("ofAlbum"))
      served.add(s, expected: 1, name)
    }
    #expect(served.all.map { String($0.dropFirst(4)) }.sorted() == r.names.filter { $0.hasPrefix("link") }.sorted())
  }

  // MARK: Partners (27)

  @Test(arguments: servers) func partners(_ server: String) async throws {
    let r = Recorded(server), served = Served()
    func step(_ name: String, _ want: AppError?, _ act: (PartnerCalls) async throws -> Void) async {
      let s = r.serving(name)
      let result = await Result { try await act(PartnerCalls(s.caller)) }
      #expect(result.failure == want.map(Failure.init), "\(server) \(name)")
      served.add(s, expected: 1, name)
    }
    await step("partner-add", nil) { try await $0.add(r.id("ben")) }
    await step("partner-add-again", .validation("Partner already exists")) { try await $0.add(r.id("ben")) }
    // The old server takes a stranger for a fault of its own.
    await step("partner-add-unknown", server == "old" ? .unreachable : .validation("Invalid user")) { try await $0.add(r.id("stranger")) }
    await step("partner-show", nil) { try await $0.show(r.id("eve"), inTimeline: true) }
    await step("partner-hide", nil) { try await $0.show(r.id("eve"), inTimeline: false) }
    await step("partner-show-not-mine", .validation("Not found or no partner.update access")) {
      try await $0.show(r.id("ben"), inTimeline: true)
    }
    await step("partner-remove", nil) { try await $0.remove(r.id("ben")) }
    await step("partner-remove-again", nil) { try await $0.remove(r.id("ben")) }
    #expect(served.all.map { String($0.dropFirst(4)) }.sorted() == r.names.filter { $0.hasPrefix("partner") }.sorted())
  }

  // MARK: Activity (28)

  @Test(arguments: servers) func activity(_ server: String) async throws {
    let r = Recorded(server), served = Served()
    let album = r.id("album")

    var s = r.serving("activities")
    let all = try await ActivityCalls(s.caller).activities(of: album, asset: nil)
    served.add(s, expected: 1, "activities")
    #expect(all.map(\.text) == ["Lovely", "This one", "", "", "Hello"])
    #expect(all.map(\.asset) == [nil, r.id("a"), r.id("a"), nil, nil])
    #expect(all.map(\.kind) == [.comment, .comment, .like, .like, .comment])
    #expect(all.map { $0.user?.name } == ["Me", "Me", "Me", "Me", "Ben"])
    #expect(all.allSatisfy { $0.album == album && $0.createdAt > 0 })
    #expect(all.like(by: r.id("me"), of: r.id("a"))?.id == r.id("like"))
    #expect(all.like(by: r.id("me"), of: nil)?.asset == nil, "the album's own")
    #expect(all.like(by: r.id("ben"), of: nil) == nil && all.like(by: nil, of: nil) == nil)

    s = r.serving("activities-asset")
    #expect(try await ActivityCalls(s.caller).activities(of: album, asset: r.id("a")).map(\.text) == ["This one", ""])
    served.add(s, expected: 1, "activities-asset")
    s = r.serving("activities-none")
    #expect(try await ActivityCalls(s.caller).activities(of: album, asset: nil).isEmpty)
    served.add(s, expected: 1, "activities-none")

    func step(_ name: String, _ want: AppError?, _ act: (ActivityCalls) async throws -> Void) async {
      let s = r.serving(name)
      let result = await Result { try await act(ActivityCalls(s.caller)) }
      #expect(result.failure == want.map(Failure.init), "\(server) \(name)")
      served.add(s, expected: 1, name)
    }
    await step("comment", nil) {
      let made = try await $0.comment(album, asset: nil, text: " Lovely\n")
      #expect(made?.text == "Lovely")
    }
    await step("comment-asset", nil) { _ = try await $0.comment(album, asset: r.id("a"), text: "This one") }
    await step("like", nil) { _ = try await $0.like(album, asset: nil) }
    await step("like-asset", nil) {
      let made = try await $0.like(album, asset: r.id("a"))
      #expect(made?.kind == .like)
    }
    await step("like-asset-again", nil) {
      let made = try await $0.like(album, asset: r.id("a"))
      #expect(made?.id == r.id("like"), "liked once")
    }
    await step("unlike", nil) { try await $0.removeActivity(r.id("like")) }
    await step("comment-delete", nil) { try await $0.removeActivity(r.id("comment")) }
    await step("comment-delete-as-owner", nil) { try await $0.removeActivity(r.id("theirs")) }
    let delete = AppError.validation("Not found or no activity.delete access")
    await step("comment-delete-not-mine", delete) { try await $0.removeActivity(r.id("onHis")) }
    await step("comment-delete-again", delete) { try await $0.removeActivity(r.id("comment")) }
    let create = AppError.validation("Not found or no activity.create access")
    await step("comment-disabled", create) { _ = try await $0.comment(album, asset: nil, text: "No") }
    await step("like-disabled", create) { _ = try await $0.like(album, asset: r.id("a")) }
    await step("activities-of-a-stranger", .validation("Not found or no album.read access")) {
      _ = try await $0.activities(of: r.id("stranger"), asset: nil)
    }
    let mine = r.names.filter { !$0.hasPrefix("link") && !$0.hasPrefix("partner") }
    #expect(served.all.map { String($0.dropFirst(4)) }.sorted() == mine.sorted())
    #expect(mine.count == 16)
  }

  /// A server that answers everything, and keeps what was sent.
  final class Answering: HTTPTransport, @unchecked Sendable {
    private let lock = NSLock()
    private var bodies: [String] = []
    let answer: String
    init(_ answer: String) { self.answer = answer }
    var sent: [String] { lock.withLock { bodies } }
    func execute(_ request: ApiRequest) async throws -> Data {
      lock.withLock { bodies.append(request.body.map { String(decoding: $0, as: UTF8.self) } ?? "") }
      return Data(answer.utf8)
    }
  }

  @Test func withoutLinksOfSpacesALinkCoversTheViewersOwnAndIsNotMadeOfNothing() async throws {
    let server = Answering(#"{"id":"00000000-0000-4000-8000-000000000001","key":"k"}"#)
    let calls = SharedLinkCalls(ApiCaller(server)) { false }
    let a = RemoteId(high: 1, low: 1), bens = RemoteId(high: 1, low: 2), space = RemoteId(high: 1, low: 3)
    _ = try await calls.create(LinkDraft(assets: [a, bens], space: space, contributed: 1))
    #expect(server.sent == [#"{"allowDownload":true,"allowUpload":false,"assetIds":["\#(a)"],"showMetadata":true,"type":"INDIVIDUAL"}"#])
    let nothing = await Result { try await calls.create(LinkDraft(assets: [bens], space: space, contributed: 1)) }
    #expect(nothing.failure == Failure(.unsupported) && server.sent.count == 1)
    _ = try await calls.create(LinkDraft(album: a, space: space))
    #expect(server.sent.count == 2 && !server.sent.contains { $0.contains("spaceId") })
  }

  @Test func rowsOfOlderAndNewerServersAreReadForWhatTheySay() async throws {
    let id = "00000000-0000-4000-8000-000000000001"
    let server = Answering(#"""
      [{"id":"\#(id)","key":"bare","type":"INDIVIDUAL","assets":[]},{"key":"no id"},{"id":"\#(id)"},3,null,
       {"id":"\#(id)","key":"k","type":"SPACE","extra":{},"allowDownload":"yes","expiresAt":17,"assets":"many"}]
      """#)
    let all = try await SharedLinkCalls(ApiCaller(server)) { true }.links()
    #expect(all.map(\.key) == ["bare", "k"])
    #expect(all[0].options == LinkOptions(allowUpload: false, allowDownload: false, showMetadata: false), "a permission not there is none")
    #expect(!all[1].isOfAlbum && all[1].photos == nil && all[1].options.expiresAt == nil)
    let none = await Result { try await SharedLinkCalls(ApiCaller(Answering("{}"))) { true }.links() }
    #expect(none.failure == Failure(.unreachable), "what is no answer")
    let activities = try await ActivityCalls(ApiCaller(Answering(#"""
      [{"id":"\#(id)","type":"reaction"},{"id":"\#(id)","type":"comment","comment":"a‮b","user":{"id":"\#(id)","name":"N⁦"}}]
      """#))).activities(of: RemoteId(high: 2, low: 2), asset: nil)
    #expect(activities.map(\.text) == ["ab"] && activities.first?.user?.name == "N", "a kind not known is left out")
  }

  @Test func everyServerHasTheSameRecordings() {
    let names = Self.servers.map { Recorded($0).names }
    #expect(names[0].count == 41 && names.allSatisfy { $0 == names[0] })
  }
}

/// An `AppError` that compares, for expectations.
struct Failure: Equatable {
  let app: AppError
  init(_ app: AppError) { self.app = app }

  static func == (a: Failure, b: Failure) -> Bool { "\(a.app)" == "\(b.app)" }
}

extension Result where Failure == any Error {
  init(_ body: () async throws -> Success) async {
    do { self = .success(try await body()) } catch { self = .failure(error) }
  }

  var failure: CoreRESTTests.Failure? {
    guard case let .failure(error) = self else { return nil }
    return CoreRESTTests.Failure((error as? AppError) ?? .bug(error))
  }
}
