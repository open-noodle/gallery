import CoreAPI
import CoreHTTP
import CoreModel
import Foundation
import Testing
@testable import CoreREST

/// What casting asks of the server (37.2): the two calls of the Flutter app, as it makes them.
struct CastCallsTests {
  typealias Server = PeopleCallsTests.Server
  static let a = RemoteId("11111111-1111-1111-1111-111111111111")!

  @Test func aReceiversSessionIsTheOneFlutterMakes() async throws {
    let server = Server { _ in #"{"id":"s","token":"tok","expiresAt":"2026-12-03T10:15:00.000Z","current":false}"# }
    let made = try await CastCalls(ApiCaller(server)).receiverSession()
    #expect(made.token == "tok")
    #expect(made.expires == Date(timeIntervalSince1970: 1_796_292_900))
    let sent = try #require(server.requests.first)
    #expect(sent.method == "POST" && sent.path == ["sessions"])
    #expect(sent.body.flatMap { String(data: $0, encoding: .utf8) } == #"{"deviceOS":"Google Cast","deviceType":"Cast","duration":900}"#)
  }

  @Test func aSessionWithoutATokenIsNone() async {
    await #expect(throws: AppError.self) { try await CastCalls(ApiCaller(Server { _ in #"{"id":"s"}"# })).receiverSession() }
    let noEnd = try? await CastCalls(ApiCaller(Server { _ in #"{"token":"t"}"# })).receiverSession()
    #expect(noEnd?.token == "t" && noEnd?.expires == nil)
  }

  @Test func theTypeIsTheOriginalsAndNoneWhenUnknown() async {
    let server = Server { _ in #"{"id":"x","originalMimeType":"image/heic"}"# }
    #expect(await CastCalls(ApiCaller(server)).mediaType(Self.a) == "image/heic")
    #expect(server.requests.first?.path == ["assets", Self.a.description] && server.requests.first?.method == "GET")
    #expect(await CastCalls(ApiCaller(Server { _ in #"{"originalMimeType":""}"# })).mediaType(Self.a) == nil)
    #expect(await CastCalls(ApiCaller(Server { _ in nil })).mediaType(Self.a) == nil)
  }
}
