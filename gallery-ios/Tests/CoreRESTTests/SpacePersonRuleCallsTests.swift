import CoreAPI
@testable import CoreHTTP
import CoreModel
import Foundation
import Testing
@testable import CoreREST

struct SpacePersonRuleCallsTests {
  private static let spaceId = "11111111-1111-4111-8111-111111111111"
  private static let personId = "22222222-2222-4222-8222-222222222222"
  private static let first = "33333333-3333-4333-8333-333333333333"
  private static let second = "44444444-4444-4444-8444-444444444444"
  private static let profile = #"{"personGroupId":"\#(personId)","name":"Ann"}"#
  private let space = RemoteId(Self.spaceId)!
  private let person = RemoteId(Self.personId)!
  private let path = ["shared-spaces", Self.spaceId, "person-auto-add"]

  private static func off(_ supported: Bool? = true) -> String {
    let extra = supported.map { #","supportsIncludeExisting":\#($0)"# } ?? ""
    return #"{"state":"off","mode":"review","profile":null,"revision":null,"enabledAt":null,"pendingCount":0\#(extra)}"#
  }

  private static func rule(_ revision: String, state: String = "active", mode: String = "automatic", remaining: Int = 0) -> String {
    #"""
    {"state":"\#(state)","mode":"\#(mode)","revision":"\#(revision)","profile":\#(profile),"pendingCount":0,
     "enabledAt":"2026-01-02T03:04:05.000Z","supportsIncludeExisting":true,"existingRemaining":\#(remaining)}
    """#
  }

  private func checkBody(_ request: ApiRequest, _ expected: String) throws {
    func canonical(_ data: Data) throws -> String {
      let object = try JSONSerialization.jsonObject(with: data)
      return String(decoding: try JSONSerialization.data(withJSONObject: object, options: .sortedKeys), as: UTF8.self)
    }
    let body = try #require(request.body)
    let actual = try canonical(body)
    let wanted = try canonical(Data(expected.utf8))
    #expect(actual == wanted)
  }

  @Test func onlyAnExplicitServerFeatureEnablesAutoAdd() throws {
    for value in [true, false, nil] as [Bool?] {
      let json = value.map { #"{"spacePersonAutoAdd":\#($0)}"# } ?? "{}"
      let features = try JSONDecoder().decode(ServerFeatures.self, from: Data(json.utf8))
      let facts = ServerFacts(version: ServerVersion(6, 0, 0), features: features)
      #expect(facts.capabilities.contains(.spacePersonAutoAdd) == (value == true))
    }
  }

  @Test func aNewRuleSharesOnlyNewPhotosAndSendsAnExplicitNullRevision() async throws {
    let server = PeopleCallsTests.Server { $0.method == "GET" ? Self.off() : Self.rule(Self.first) }
    let calls = SpacePersonRuleCalls(ApiCaller(server))
    let off = try await calls.get(space)
    #expect(off.revision == nil && off.profile == nil)
    #expect(off.supportsIncludeExisting == true)
    let saved = try await calls.save(space, rule: off, person: person)
    #expect(saved.revision == RemoteId(Self.first) && saved.profile?.personGroupId == person)
    #expect(server.requests.map(\.method) == ["GET", "PUT"])
    #expect(server.requests.map(\.path) == [path, path])
    try checkBody(
      #require(server.requests.last),
      #"{"state":"active","mode":"automatic","personGroupId":"\#(Self.personId)","expectedRevision":null,"includeExisting":false}"#)
  }

  @Test func sharingExistingPhotosRequiresOptInAndUsesTheCurrentRevision() async throws {
    let server = PeopleCallsTests.Server { $0.method == "GET" ? Self.rule(Self.first) : Self.rule(Self.second, remaining: 3) }
    let calls = SpacePersonRuleCalls(ApiCaller(server))
    let current = try await calls.get(space)
    let saved = try await calls.save(space, rule: current, person: person, includeExisting: true)
    #expect(saved.revision == RemoteId(Self.second) && saved.existingRemaining == 3)
    #expect(server.requests.map(\.method) == ["GET", "PUT"])
    try checkBody(
      #require(server.requests.last),
      #"{"state":"active","mode":"automatic","personGroupId":"\#(Self.personId)","expectedRevision":"\#(Self.first)","includeExisting":true}"#)
  }

  @Test(arguments: [nil, false] as [Bool?])
  func anUnsupportedServerNeverReceivesTheOption(supported: Bool?) async throws {
    let server = PeopleCallsTests.Server { $0.method == "GET" ? Self.off(supported) : Self.rule(Self.first) }
    let calls = SpacePersonRuleCalls(ApiCaller(server))
    let off = try await calls.get(space)
    #expect(off.supportsIncludeExisting != true)
    _ = try await calls.save(space, rule: off, person: person, includeExisting: true)
    #expect(server.requests.map(\.method) == ["GET", "PUT"])
    try checkBody(
      #require(server.requests.last),
      #"{"state":"active","mode":"automatic","personGroupId":"\#(Self.personId)","expectedRevision":null}"#)
  }

  @Test(arguments: ["review", "automatic"])
  func pauseResumeAndDeleteUseSuccessiveRevisionsWithoutChangingModeOrImportingPhotos(mode: String) async throws {
    let server = PeopleCallsTests.Server { request in
      switch request.method {
      case "POST": Self.rule(Self.first, state: "paused", mode: mode)
      case "PUT": Self.rule(Self.second, mode: mode)
      case "DELETE": Self.off()
      default: nil
      }
    }
    let calls = SpacePersonRuleCalls(ApiCaller(server))
    let original = "55555555-5555-4555-8555-555555555555"
    let paused = try await calls.pause(space, revision: RemoteId(original)!)
    let resumed = try await calls.resume(space, rule: paused)
    let deleted = try await calls.delete(space, revision: #require(resumed.revision))
    #expect(deleted.revision == nil && deleted.profile == nil)
    let requests = server.requests
    try #require(requests.map(\.method) == ["POST", "PUT", "DELETE"])
    #expect(requests.map(\.path) == [path + ["pause"], path, path])
    try checkBody(requests[0], #"{"expectedRevision":"\#(original)"}"#)
    try checkBody(
      requests[1],
      #"{"state":"active","mode":"\#(mode)","personGroupId":"\#(Self.personId)","expectedRevision":"\#(Self.first)","includeExisting":false}"#)
    try checkBody(requests[2], #"{"expectedRevision":"\#(Self.second)"}"#)
  }

  private static func query(_ request: ApiRequest, _ name: String) -> [String?] {
    let url = ServerURL("https://photos.test/api")!.appending(request.path, query: request.query)
    return URLComponents(string: url.text)?.queryItems?.filter { $0.name == name }.map(\.value) ?? []
  }

  @Test func searchesTheSpacesEligiblePeopleAndForwardsTheOpaqueCursor() async throws {
    let server = PeopleCallsTests.Server { request in
      Self.query(request, "cursor").isEmpty
        ? #"{"items":[\#(Self.profile)],"nextCursor":"A+/="}"# : #"{"items":[],"nextCursor":null}"#
    }
    let calls = SpacePersonRuleCalls(ApiCaller(server))
    let first = try await calls.people(space, search: "Ann & Zoë", cursor: nil)
    #expect(first.items.map(\.personGroupId) == [person])
    #expect(first.nextCursor == "A+/=")
    let last = try await calls.people(space, search: "Ann & Zoë", cursor: first.nextCursor)
    #expect(last.items.isEmpty && last.nextCursor == nil)
    let requests = server.requests
    #expect(requests.map(\.method) == ["GET", "GET"])
    #expect(requests.allSatisfy { $0.path == path + ["people"] && Self.query($0, "search") == ["Ann & Zoë"] })
    #expect(requests.map { Self.query($0, "cursor") } == [[], ["A+/="]])
  }
}
