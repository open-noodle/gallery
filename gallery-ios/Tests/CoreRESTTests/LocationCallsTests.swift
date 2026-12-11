import CoreHTTP
import CoreModel
import Foundation
import Testing
@testable import CoreREST

/// What moving photos sends (24.4), as Flutter's `asset_api.repository.dart` `updateLocation` sends it.
struct LocationCallsTests {
  typealias Server = PeopleCallsTests.Server
  static let a = RemoteId("11111111-1111-1111-1111-111111111111")!
  static let b = RemoteId("22222222-2222-2222-2222-222222222222")!

  @Test func onePutForAllThePhotosWithBothCoordinates() async throws {
    let server = Server { _ in "{}" }
    try await LocationCalls(ApiCaller(server)).setLocation([Self.a, Self.b], Coordinate(latitude: 45.4642, longitude: -9.19))
    let sent = server.requests
    #expect(sent.map(\.method) == ["PUT"])
    #expect(sent.first?.path == ["assets"])
    let body = sent.first?.body.flatMap { String(data: $0, encoding: .utf8) } ?? ""
    #expect(body == #"{"ids":["\#(Self.a)","\#(Self.b)"],"latitude":45.4642,"longitude":-9.19}"#)
  }

  @Test func nothingIsSentForNoPhoto() async throws {
    let server = Server { _ in "{}" }
    try await LocationCalls(ApiCaller(server)).setLocation([], Coordinate(latitude: 1, longitude: 2))
    #expect(server.requests.isEmpty)
  }

  /// A refusal reaches the caller, which puts nothing in place of it.
  @Test func aRefusalIsThrown() async {
    let server = Server { _ in nil }
    await #expect(throws: (any Error).self) {
      try await LocationCalls(ApiCaller(server)).setLocation([Self.a], Coordinate(latitude: 1, longitude: 2))
    }
  }
}
