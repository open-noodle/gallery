import CoreHTTP
import CoreModel
import Foundation
import Testing
@testable import CoreREST

/// What the details send (23), as Flutter's `asset_api.repository.dart` and `tag.action.dart` send it.
struct PhotoFactsCallsTests {
  typealias Server = PeopleCallsTests.Server
  static let a = RemoteId("11111111-1111-1111-1111-111111111111")!
  static let b = RemoteId("22222222-2222-2222-2222-222222222222")!
  static let t = RemoteId("33333333-3333-3333-3333-333333333333")!

  private func body(_ r: ApiRequest) -> String { r.body.flatMap { String(data: $0, encoding: .utf8) } ?? "" }

  @Test func descriptionRatingAndDateGoWhereFlutterSendsThem() async throws {
    let server = Server { _ in "{}" }
    let calls = PhotoFactsCalls(ApiCaller(server))
    try await calls.setDescription(Self.a, "A day")
    try await calls.setRating(Self.a, 4)
    try await calls.setRating(Self.a, nil)
    try await calls.setTakenAt([Self.a, Self.b], TakenAt(year: 2024, month: 5, day: 1, hour: 13, minute: 45, offset: 7200))
    let sent = server.requests
    #expect(sent.map(\.method) == ["PUT", "PUT", "PUT", "PUT"])
    #expect(sent.prefix(3).allSatisfy { $0.path == ["assets", Self.a.description] })
    #expect(body(sent[0]) == #"{"description":"A day"}"#)
    #expect(body(sent[1]) == #"{"rating":4}"#)
    #expect(body(sent[2]) == #"{"rating":null}"#, "null clears it; leaving it out would keep it")
    #expect(sent[3].path == ["assets"])
    #expect(body(sent[3]) == #"{"dateTimeOriginal":"2024-05-01T13:45:00+02:00","ids":["\#(Self.a)","\#(Self.b)"]}"#)
  }

  @Test func tagsAreCreatedAppliedAndTakenOff() async throws {
    let server = Server { r in
      switch (r.method, r.path) {
      case ("GET", ["tags"]): #"[{"id":"\#(Self.t)","name":"Child","value":"Parent/Child","createdAt":"","updatedAt":""},{"id":"x"}]"#
      case ("PUT", ["tags"]): #"[{"id":"\#(Self.t)","value":"New"}]"#
      case ("PUT", ["tags", "assets"]): #"{"count":2}"#
      default: #"[{"id":"\#(Self.a)","success":true},{"id":"\#(Self.b)","success":false,"error":"no_permission"}]"#
      }
    }
    let calls = PhotoFactsCalls(ApiCaller(server))
    #expect(try await calls.tags() == [PhotoTag(id: Self.t, value: "Parent/Child")], "one that cannot be read is left out")
    #expect(try await calls.createTags(["New"]).map(\.value) == ["New"])
    #expect(try await calls.tag([Self.a, Self.b], with: [Self.t]) == 2)
    #expect(try await calls.untag([Self.a, Self.b], Self.t) == 1, "only what the server did counts")
    let sent = server.requests
    #expect(body(sent[1]) == #"{"tags":["New"]}"#)
    #expect(body(sent[2]) == #"{"assetIds":["\#(Self.a)","\#(Self.b)"],"tagIds":["\#(Self.t)"]}"#)
    #expect(sent[3].method == "DELETE" && sent[3].path == ["tags", Self.t.description, "assets"])
    #expect(body(sent[3]) == #"{"ids":["\#(Self.a)","\#(Self.b)"]}"#)
  }

  /// Stock Immich has no `canEdit`; an older server no tags; a broken tag is dropped, not the photo.
  @Test func detailsMakeDoWithWhatTheServerSays() async throws {
    let gallery = #"{"ownerId":"\#(Self.b)","canEdit":true,"exifInfo":{"description":"Hi","rating":0},"tags":[{"id":"\#(Self.t)","value":"T"},{"oops":1}]}"#
    let d = try await PhotoFactsCalls(ApiCaller(Server { _ in gallery })).details(Self.a)
    #expect(d.canEdit == true && d.owner == Self.b && d.description == "Hi")
    #expect(d.rating == nil, "older servers said 0 for none")
    #expect(d.tags.map(\.value) == ["T"])
    let stock = try await PhotoFactsCalls(ApiCaller(Server { _ in #"{"ownerId":"\#(Self.b)"}"# })).details(Self.a)
    #expect(stock.canEdit == nil && stock.tags.isEmpty && stock.rating == nil)
  }

  @Test func albumsAreAskedByPhoto() async throws {
    let server = Server { _ in #"[{"id":"\#(Self.t)","albumName":"Summer","assetCount":3},{"id":"bad"}]"# }
    let albums = try await PhotoFactsCalls(ApiCaller(server)).albums(with: Self.a)
    #expect(albums.map(\.name) == ["Summer"])
    #expect(server.requests.first?.query.first { $0.0 == "assetId" }?.1 == [Self.a.description])
  }
}
