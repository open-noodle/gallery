import CoreAPI
import CoreHTTP
import CoreModel
import Foundation
import Synchronization
import Testing
@testable import CoreREST

/// What Spatial Scene and video moments ask the server (38), as Flutter and the web ask it.
struct SceneCallsTests {
  typealias Server = PeopleCallsTests.Server
  static let a = RemoteId("11111111-1111-1111-1111-111111111111")!
  static let f = RemoteId("22222222-2222-2222-2222-222222222222")!
  static let p = RemoteId("33333333-3333-3333-3333-333333333333")!

  final class Media: Sendable {
    let seen = Mutex<[(path: [String], query: [(String, [String])])]>([])
    let answer: Data?
    init(_ answer: Data? = Data([1])) { self.answer = answer }
    var get: MediaGet {
      { path, query in
        self.seen.withLock { $0.append((path, query)) }
        return self.answer
      }
    }
    var asked: [(path: [String], query: [(String, [String])])] { seen.withLock { $0 } }
  }

  @Test func theFactsComeFromTheSinglePhotoRead() async throws {
    let server = Server { _ in #"{"id":"x","spatialScene":true,"spatialSceneChoice":null,"spatialSceneDepthMapCreatedAt":"2026-12-01T10:00:00.000Z"}"# }
    let facts = try await SceneCalls(ApiCaller(server), media: Media().get).facts(of: Self.a)
    #expect(facts == SpatialSceneFacts(offered: true, depthMapMadeAt: "2026-12-01T10:00:00.000Z"))
    #expect(server.requests.map(\.path) == [["assets", Self.a.description]] && server.requests[0].method == "GET")
  }

  /// A server from before the feature, stock Immich, or a field of another form: not offered, no error.
  @Test func absentMeansNotOffered() async throws {
    for body in [#"{"id":"x"}"#, #"{"spatialScene":"yes","spatialSceneDepthMapCreatedAt":7}"#, #"{"spatialScene":false}"#] {
      let facts = try await SceneCalls(ApiCaller(Server { _ in body }), media: Media().get).facts(of: Self.a)
      #expect(facts == .none, "\(body)")
    }
  }

  @Test func theDepthMapIsKeyedByThumbhashAndItsTime() async throws {
    let media = Media()
    let calls = SceneCalls(ApiCaller(Server { _ in "{}" }), media: media.get)
    #expect(await calls.depthMap(of: Self.a, thumbHash: Data([0xfb, 0xff]), version: "2026-12-01T10:00:00.000Z") == Data([1]))
    _ = await calls.depthMap(of: Self.a, thumbHash: nil, version: nil)
    #expect(media.asked[0].path == ["assets", Self.a.description, "depth"])
    #expect(media.asked[0].query.map(\.0) == ["c", "v"])
    #expect(media.asked[0].query.map(\.1) == [["+/8="], ["2026-12-01T10:00:00.000Z"]])
    #expect(media.asked[1].query.isEmpty)
    #expect(await SceneCalls(ApiCaller(Server { _ in "{}" }), media: Media(nil).get).depthMap(of: Self.a, thumbHash: nil, version: nil) == nil)
  }

  @Test func facesOfAVideoWithTheirPeople() async throws {
    let server = Server { _ in
      #"[{"id":"\#(Self.f)","person":{"id":"\#(Self.p)","name":"Anna"}},{"id":"\#(Self.a)","person":null},{"id":"bad"},{"nope":1}]"#
    }
    let faces = try await SceneCalls(ApiCaller(server), media: Media().get).faces(in: Self.a)
    #expect(faces == [VideoFace(id: Self.f, person: Self.p, personName: "Anna"), VideoFace(id: Self.a, person: nil)])
    #expect(server.requests[0].path == ["faces"] && PeopleCallsTests.value(server.requests[0], "id") == [Self.a.description])
  }

  @Test func momentsAsTheServerListsThemABrokenOneLeftOut() async throws {
    let server = Server { _ in
      #"{"sightings":[{"time":12.5,"score":0.8,"isBest":true,"box":{"x1":0.1,"y1":0.2,"x2":0.3,"y2":0.6}},"#
        + #"{"time":3,"box":{"x1":-1,"y1":0,"x2":2,"y2":0.5}},{"time":4,"box":{"x1":0.5,"y1":0.5,"x2":0.5,"y2":0.9}},{"time":"x"}]}"#
    }
    let moments = try #require(try await SceneCalls(ApiCaller(server), media: Media().get).moments(of: Self.f))
    #expect(moments.count == 2)
    #expect(moments[0] == VideoMoment(face: Self.f, time: 12.5, score: 0.8, isBest: true, box: MomentBox(x1: 0.1, y1: 0.2, x2: 0.3, y2: 0.6)))
    #expect(moments[1].box == MomentBox(x1: 0, y1: 0, x2: 1, y2: 0.5) && moments[1].score == 0 && !moments[1].isBest, "clamped to the frame")
    #expect(server.requests[0].path == ["faces", Self.f.description, "sightings"])
  }

  /// "Cannot GET": the route is missing, which is no error but no moments; another failure is one.
  @Test func aServerWithoutTheRouteHasNone() async throws {
    final class Missing: HTTPTransport {
      let error: AppError
      init(_ error: AppError) { self.error = error }
      func execute(_ request: ApiRequest) async throws -> Data { throw error }
    }
    #expect(try await SceneCalls(ApiCaller(Missing(.unsupported)), media: Media().get).moments(of: Self.f) == nil)
    await #expect(throws: AppError.self) { try await SceneCalls(ApiCaller(Missing(.unreachable)), media: Media().get).moments(of: Self.f) }
  }

  @Test func aCropIsFoundByTheTimeItWasListedAt() async {
    let media = Media()
    let calls = SceneCalls(ApiCaller(Server { _ in "{}" }), media: media.get)
    _ = await calls.crop(of: Self.f, at: 12.5)
    _ = await calls.crop(of: Self.f, at: 12)
    #expect(media.asked.map(\.path) == [["faces", Self.f.description, "sightings", "thumbnail"], ["faces", Self.f.description, "sightings", "thumbnail"]])
    #expect(media.asked.map { $0.query.first?.1 ?? [] } == [["12.5"], ["12"]])
  }
}
