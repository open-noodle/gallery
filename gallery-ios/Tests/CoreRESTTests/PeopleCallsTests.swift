import CoreAPI
import CoreHTTP
import CoreModel
import Foundation
import Synchronization
import Testing
@testable import CoreREST

/// What people calls send and how they read the answers. Flutter's `person_api_repository_test` and `people_service_test`
/// routing cases, against a server that records every request.
struct PeopleCallsTests {
  final class Server: HTTPTransport {
    let answer: @Sendable (ApiRequest) -> String?
    let seen = Mutex<[ApiRequest]>([])
    init(_ answer: @escaping @Sendable (ApiRequest) -> String?) { self.answer = answer }

    func execute(_ request: ApiRequest) async throws -> Data {
      seen.withLock { $0.append(request) }
      guard let text = answer(request) else { throw AppError.gone }
      return Data(text.utf8)
    }

    var requests: [ApiRequest] { seen.withLock { $0 } }
  }

  static let a = "11111111-1111-1111-1111-111111111111"
  static let b = "22222222-2222-2222-2222-222222222222"
  static let s = "33333333-3333-3333-3333-333333333333"
  static let asset = RemoteId("44444444-4444-4444-4444-444444444444")!

  static func value(_ r: ApiRequest, _ name: String) -> [String]? { r.query.first { $0.0 == name }?.1 }

  @Test func everybodyIsAskedWithSpacesWithoutHiddenAndPaged() async throws {
    let server = Server { r in
      let page = Self.value(r, "page")?.first ?? "?"
      if page == "1" { return #"{"people":[{"id":"\#(Self.a)","name":"Ann","isHidden":false}],"hasNextPage":true,"total":2,"hidden":0}"# }
      return #"{"people":[{"id":"\#(Self.b)","name":"Ben","isHidden":false}],"hasNextPage":false,"total":2,"hidden":0}"#
    }
    let people = try await PeopleCalls(ApiCaller(server)).everybody(.pets)
    #expect(people.map(\.name) == ["Ann", "Ben"])
    for r in server.requests {
      #expect(r.method == "GET" && r.path == ["people"])
      #expect(Self.value(r, "withSharedSpaces") == ["true"] && Self.value(r, "withHidden") == ["false"])
      #expect(Self.value(r, "type") == ["pet"], "on every page")
      #expect(Self.value(r, "size") == ["1000"])
    }
    #expect(server.requests.count == 2)
    let all = Server { _ in #"{"people":[],"hasNextPage":true,"total":0,"hidden":0}"# }
    _ = try await PeopleCalls(ApiCaller(all)).everybody(.all)
    #expect(all.requests.count == 1, "an empty page ends it even when more are said to come")
    #expect(Self.value(all.requests[0], "type") == nil)
  }

  @Test func aServerThatNeverEndsIsFollowedOnlySoFar() async throws {
    let server = Server { _ in #"{"people":[{"id":"\#(Self.a)","name":"A"}],"hasNextPage":true}"# }
    _ = try await PeopleCalls(ApiCaller(server)).everybody(.all)
    #expect(server.requests.count == PeopleCalls.mostPages)
  }

  /// The web's picker: the same list and the same call, each at the endpoint of the profile.
  @Test func facesAreReadAndChosenWhereThePersonIs() async throws {
    let own = PersonRef(RemoteId(Self.a)!), spaced = PersonRef(RemoteId(Self.a)!, space: RemoteId(Self.s)), face = RemoteId(Self.b)!
    let server = Server { r in
      if r.method == "PUT" { return #"{"id":"\#(Self.a)","name":"Ann","updatedAt":"2026-01-01"}"# }
      if r.path.first == "faces" { return #"[{"id":"\#(Self.s)","person":null},{"id":"\#(Self.b)","person":{"id":"\#(Self.a)"}}]"# }
      if r.path.contains("assets") { return #"[{"id":"\#(Self.s)","spacePersonId":null},{"id":"\#(Self.b)","spacePersonId":"\#(Self.a)"}]"# }
      return #"{"faces":[{"id":"\#(Self.b)","assetId":"\#(Self.s)","isRepresentative":true,"fileCreatedAt":"2026-01-01T00:00:00.000Z"},{"id":"x"}],"hasNextPage":true}"#
    }
    let calls = PeopleCalls(ApiCaller(server))
    for ref in [own, spaced] {
      let page = try await calls.faces(of: ref, page: 2)
      #expect(page.faces == [PersonFace(face, takenAt: "2026-01-01T00:00:00.000Z", isPicture: true)] && page.hasMore)
      #expect(try await calls.face(of: ref, on: Self.asset) == face)
      #expect(try await calls.setPicture(ref, to: face)?.ref == ref)
    }
    let space = ["shared-spaces", Self.s]
    #expect(
      server.requests.map(\.path) == [
        ["people", Self.a, "faces"], ["faces"], ["people", Self.a, "representative-face"],
        space + ["people", Self.a, "faces"], space + ["assets", Self.asset.description, "faces"], space + ["people", Self.a, "representative-face"],
      ])
    #expect(Self.value(server.requests[0], "page") == ["2"] && Self.value(server.requests[1], "id") == [Self.asset.description])
    #expect(try JSONDecoder().decode([String: String].self, from: server.requests[2].body ?? Data()) == ["assetFaceId": Self.b])
  }

  /// `_toPerson`: a space profile carries its space; favorite, count, type and a missing date survive.
  @Test func aPersonIsReadAsTheServerNamesItsProfile() async throws {
    let answer = #"""
      {"people":[
        {"id":"\#(Self.a)","name":"Ann","isFavorite":true,"numberOfAssets":7,"type":"pet","birthDate":"2019-02-03",
         "primaryProfile":{"id":"\#(Self.a)","spaceId":"\#(Self.s)","type":"space-person"}},
        {"id":"\#(Self.b)","name":"Ben","primaryProfile":{"id":"\#(Self.b)","type":"person"}},
        {"id":"\#(Self.b)","name":"Hidden","isHidden":true},
        {"id":"not an id","name":"Broken"},
        {"name":"no id at all"}
      ],"hasNextPage":false}
      """#
    let people = try await PeopleCalls(ApiCaller(Server { _ in answer })).everybody(.all)
    #expect(people.count == 2)
    let ann = try #require(people.first)
    #expect(ann.ref == PersonRef(RemoteId(Self.a)!, space: RemoteId(Self.s)))
    #expect(ann.isFavorite && ann.photos == 7 && ann.isPet && ann.birthDate == BirthDay(year: 2019, month: 2, day: 3))
    let ben = people[1]
    #expect(ben.ref.space == nil && !ben.isFavorite && ben.photos == nil && ben.updatedAt == nil)
  }

  /// Stock Immich's answer lacks every fork field; the list still reads.
  @Test func aStockServersPeopleRead() async throws {
    let answer = #"{"people":[{"id":"\#(Self.a)","name":"Ann","birthDate":null,"thumbnailPath":"x","isHidden":false}],"total":1,"hidden":0}"#
    let people = try await PeopleCalls(ApiCaller(Server { _ in answer })).everybody(.all)
    #expect(people.map(\.name) == ["Ann"])
  }

  @Test func aSpacesPeopleArePagedByOffsetUntilAShortPage() async throws {
    let full = (0..<PeopleCalls.spacePage).map { n in
      #"{"id":"\#(String(format: "%08d-1111-1111-1111-111111111111", n))","name":"P\#(n)","spaceId":"\#(Self.s)","assetCount":\#(n)}"#
    }
    let server = Server { r in
      Self.value(r, "offset") == ["0"] ? "[" + full.joined(separator: ",") + "]" : #"[{"id":"\#(Self.b)","name":"Last","isHidden":true}]"#
    }
    let people = try await PeopleCalls(ApiCaller(server)).people(of: RemoteId(Self.s)!, .people)
    #expect(people.count == PeopleCalls.spacePage, "the hidden one is left out")
    #expect(people.allSatisfy { $0.ref.space == RemoteId(Self.s) })
    #expect(server.requests.map { Self.value($0, "offset") ?? [] } == [["0"], ["100"]])
    #expect(server.requests.allSatisfy { $0.path == ["shared-spaces", Self.s, "people"] && Self.value($0, "type") == ["person"] })
  }

  @Test func thePhotosOfASpacesPersonAreAskedOfTheSpace() async throws {
    let server = Server { _ in #"["\#(Self.a)","no id","\#(Self.b)"]"# }
    let photos = try await PeopleCalls(ApiCaller(server)).photos(of: RemoteId(Self.b)!, in: RemoteId(Self.s)!)
    #expect(photos == [RemoteId(Self.a)!, RemoteId(Self.b)!])
    #expect(server.requests.map(\.method) == ["GET"])
    #expect(server.requests.map(\.path) == [["shared-spaces", Self.s, "people", Self.b, "assets"]])
  }

  /// `getAssetPeople`: a space's person needs both its profile id and the space the photo came through.
  @Test func whoIsOnAPhotoIsTheSpacesWhereItCameThroughOne() async throws {
    let spaced = #"""
      {"resolvedSpaceId":"\#(Self.s)","people":[
        {"id":"\#(Self.a)","name":"Ann","spacePersonId":"\#(Self.b)"},
        {"id":"\#(Self.b)","name":"Hidden","isHidden":true}]}
      """#
    let one = try await PeopleCalls(ApiCaller(Server { _ in spaced })).people(on: Self.asset, ownedByViewer: false)
    #expect(one.map(\.ref) == [PersonRef(RemoteId(Self.b)!, space: RemoteId(Self.s))])
    let plain = #"{"people":[{"id":"\#(Self.a)","name":"Ann","spacePersonId":"\#(Self.b)"}]}"#
    let own = try await PeopleCalls(ApiCaller(Server { _ in plain })).people(on: Self.asset, ownedByViewer: true)
    #expect(own.map(\.ref) == [PersonRef(RemoteId(Self.a)!)], "no space, so the owner path")
    #expect(own.first?.isOthers == false)
    let theirs = try await PeopleCalls(ApiCaller(Server { _ in plain })).people(on: Self.asset, ownedByViewer: false)
    #expect(theirs.first?.isOthers == true, "a partner's own person is not the viewer's to change")
  }

  /// The routing rule: a space's person goes to the space endpoint and nowhere else; the viewer's own to theirs. Mutation-checked
  /// once by sending both to `people/{id}`: these expectations failed.
  @Test(arguments: [true, false])
  func aChangeGoesToItsProfilesEndpointOnly(rename: Bool) async throws {
    let server = Server { r in
      r.path.first == "people"
        ? #"{"id":"\#(r.path[1])","name":"New"}"# : #"{"id":"\#(r.path[3])","name":"New","spaceId":"\#(Self.s)"}"#
    }
    let calls = PeopleCalls(ApiCaller(server))
    let own = PersonRef(RemoteId(Self.a)!), spaced = PersonRef(RemoteId(Self.a)!, space: RemoteId(Self.s))
    for ref in [own, spaced] {
      if rename { _ = try await calls.rename(ref, to: "New") } else {
        _ = try await calls.setBirthday(ref, to: BirthDay(year: 1990, month: 4, day: 21))
      }
    }
    let sent = server.requests
    #expect(sent.map(\.method) == ["PUT", "PUT"])
    #expect(sent[0].path == ["people", Self.a])
    #expect(sent[1].path == ["shared-spaces", Self.s, "people", Self.a])
    #expect(!sent.dropFirst().contains { $0.path.first == "people" }, "a space's person never reaches the owner endpoint")
    let body = try #require(sent[1].body.flatMap { String(data: $0, encoding: .utf8) })
    #expect(body == (rename ? #"{"name":"New"}"# : #"{"birthDate":"1990-04-21"}"#))
  }

  private static func body(_ r: ApiRequest) -> String { r.body.flatMap { String(data: $0, encoding: .utf8) } ?? "" }

  @Test func whoHasTheNameIsAskedAmongThoseTheWebAsks() async throws {
    let me = PersonRef(RemoteId(Self.a)!), space = RemoteId(Self.s)!
    let spaced = #"{"id":"\#(Self.b)","name":"zoë","primaryProfile":{"id":"\#(Self.b)","spaceId":"\#(Self.s)","type":"space-person"}}"#
    let own = #"{"id":"\#(Self.s)","name":"Zoe","isHidden":true}"#
    let server = Server { r in
      r.path.first == "search"
        ? #"[{"id":"\#(Self.a)","name":"Zoe"},{"id":"\#(Self.b)","name":"Zoe Lind"},\#(spaced),\#(own)]"#
        : #"[{"id":"\#(Self.a)","name":"Zoe"},{"id":"\#(Self.b)","name":"Zoe","alias":"Auntie"}]"#
    }
    let calls = PeopleCalls(ApiCaller(server))
    // Never the one being named, nor one whose name only begins so.
    #expect(try await calls.namesake(of: me, named: "Zoe", in: .everybody)?.ref == PersonRef(RemoteId(Self.b)!, space: space))
    // The details of one's own photo merge own people only.
    #expect(try await calls.namesake(of: me, named: "Zoe", in: .own)?.ref == PersonRef(space))
    let inSpace = try await calls.namesake(of: PersonRef(me.id, space: space), named: "ZOE", in: .space(space))
    #expect(inSpace?.ref == PersonRef(RemoteId(Self.b)!, space: space) && inSpace?.name == "Zoe", "the name others see, no nickname")
    #expect(try await calls.namesake(of: PersonRef(me.id, space: space), named: "Auntie", in: .space(space)) == nil)
    let sent = server.requests
    #expect(sent[0].path == ["search", "person"] && Self.value(sent[0], "name") == ["Zoe"])
    #expect(Self.value(sent[0], "withSharedSpaces") == ["true"] && Self.value(sent[0], "withHidden") == ["true"])
    #expect(Self.value(sent[1], "withHidden") == nil)
    #expect(sent[2].path == ["shared-spaces", Self.s, "people"] && Self.value(sent[2], "named") == ["true"])
  }

  /// The one who has the name is in the path or the target, and so the one who stays.
  @Test func aMergeGoesWhereBothAre() async throws {
    let server = Server { r in r.path.first == "people" && r.path.last == "merge" ? #"[{"id":"\#(Self.a)","success":true}]"# : "" }
    let calls = PeopleCalls(ApiCaller(server))
    let a = RemoteId(Self.a)!, b = RemoteId(Self.b)!, s = RemoteId(Self.s)!
    #expect(try await calls.merge(PersonRef(a), into: PersonRef(b), confirmed: false) == .merged)
    #expect(try await calls.merge(PersonRef(a, space: s), into: PersonRef(b, space: s), confirmed: true) == .merged)
    #expect(try await calls.merge(PersonRef(a, space: s), into: PersonRef(b), confirmed: false) == .merged)
    let sent = server.requests
    #expect(sent.map(\.method) == ["POST", "POST", "POST"])
    #expect(sent[0].path == ["people", Self.b, "merge"] && Self.body(sent[0]) == #"{"ids":["\#(Self.a)"]}"#)
    #expect(sent[1].path == ["shared-spaces", Self.s, "people", Self.b, "merge"])
    #expect(Self.body(sent[1]) == #"{"confirmCrossOwner":true,"ids":["\#(Self.a)"]}"#)
    #expect(sent[2].path == ["people", "same-person"])
    #expect(
      Self.body(sent[2])
        == #"{"sources":[{"id":"\#(Self.a)","spaceId":"\#(Self.s)","type":"space-person"}],"target":{"id":"\#(Self.b)","type":"person"}}"#)
  }

  final class Refusing: HTTPTransport {
    let error: AppError
    init(_ error: AppError) { self.error = error }
    func execute(_ request: ApiRequest) async throws -> Data { throw error }
  }

  @Test func whyNothingWasMergedIsReadFromTheServersCode() async throws {
    let a = PersonRef(RemoteId(Self.a)!), b = PersonRef(RemoteId(Self.b)!)
    let said: [(String, MergeAnswer)] = [
      ("cross_owner_merge_confirmation_required", .needsConfirmation), ("cross_owner_merge_blocked", .refused(.acrossOwners)),
      ("merge_not_accessible", .refused(.notAccessible)), ("merge_conflict", .refused(.conflict)),
    ]
    for (code, answer) in said {
      #expect(try await PeopleCalls(ApiCaller(Refusing(.validation(code)))).merge(a, into: b, confirmed: false) == answer, "\(code)")
    }
    await #expect(throws: AppError.self) { try await PeopleCalls(ApiCaller(Refusing(.forbidden))).merge(a, into: b, confirmed: false) }
    // The viewer's own people: the server says so in an answer.
    let not = Server { _ in #"[{"id":"\#(Self.a)","success":false,"error":"no_permission"}]"# }
    #expect(try await PeopleCalls(ApiCaller(not)).merge(a, into: b, confirmed: false) == .refused(.other))
  }

  /// In a space the viewer's own nickname for somebody is the name they see, as the list built from the space people
  /// streams has it. A blank one is none.
  @Test func inASpaceTheViewersNicknameIsTheNameTheySee() async throws {
    let server = Server { r in
      r.path.count == 3
        ? #"[{"id":"\#(Self.a)","name":"Carl","alias":"Uncle"},{"id":"\#(Self.b)","name":"Bella","alias":null},"#
          + #"{"id":"55555555-5555-5555-5555-555555555555","name":"Dora","alias":"  "}]"#
        : #"{"id":"\#(Self.a)","name":"Carl","alias":"Uncle"}"#
    }
    let calls = PeopleCalls(ApiCaller(server))
    #expect(try await calls.people(of: RemoteId(Self.s)!, .all).map(\.name) == ["Uncle", "Bella", "Dora"])
    #expect(try await calls.person(PersonRef(RemoteId(Self.a)!, space: RemoteId(Self.s))).name == "Uncle")
  }

  @Test func aPersonIsReadFromItsProfilesEndpoint() async throws {
    let server = Server { r in
      r.path.count == 2 ? #"{"id":"\#(Self.a)","name":"Own"}"# : #"{"id":"\#(Self.a)","name":"Spaced","spaceId":"\#(Self.s)"}"#
    }
    let calls = PeopleCalls(ApiCaller(server))
    #expect(try await calls.person(PersonRef(RemoteId(Self.a)!)).name == "Own")
    let spaced = try await calls.person(PersonRef(RemoteId(Self.a)!, space: RemoteId(Self.s)))
    #expect(spaced.name == "Spaced" && spaced.ref.space == RemoteId(Self.s))
    #expect(server.requests.map(\.path) == [["people", Self.a], ["shared-spaces", Self.s, "people", Self.a]])
  }
}
