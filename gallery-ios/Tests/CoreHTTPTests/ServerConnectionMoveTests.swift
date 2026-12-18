@testable import CoreHTTP
import CoreAPI
import CoreModel
import Foundation
import Testing

/// What automatic URL switching asks of the connection (Android's `ServerConnectionTest`, standing and move): not only whether
/// a move worked, but why not, and whether an address may be tried without the user at all.
@Suite(.timeLimit(.minutes(2)))
struct ServerConnectionMoveTests {
  @Test func aMoveSaysWhyItFailed() async throws {
    let rig = try await ConnectionRig()
    let session = try await rig.signIn(), there = rig.other.endpoint
    #expect(await rig.connection.move(session, there) == .noAnswer, "not one of the account's")
    rig.other.me("a-token", rig.alice)
    #expect(await rig.connection.allowing(session, there) == .yes)
    rig.other.me("a-token", rig.bob)
    #expect(await rig.connection.move(session, there) == .anotherServer)
    rig.other.set("/api/users/me", .json(#"{"message":"Invalid user token"}"#, 401))
    #expect(await rig.connection.move(session, there) == .anotherServer, "a server that does not know the token is not this one")
    rig.other.stop()
    #expect(await rig.connection.move(session, there) == .noAnswer)
    #expect(rig.store.value.secret?.endpoint == rig.server.endpoint.text, "it stayed where it was")
    rig.server.me("a-token", rig.alice)
    #expect(await rig.connection.move(session, rig.server.endpoint) == .yes)
  }

  @Test func allowingSaysWhoAnswered() async throws {
    let rig = try await ConnectionRig()
    let session = try await rig.signIn(), there = rig.other.endpoint
    rig.other.me("a-token", rig.bob)
    #expect(await rig.connection.allowing(session, there) == .anotherServer)
    #expect(rig.origins.all.isEmpty)
    rig.other.stop()
    #expect(await rig.connection.allowing(session, there) == .noAnswer)
    #expect(rig.store.value.secret?.origins == [rig.server.endpoint.origin])
  }

  @Test func theStandingOfAnAddressAsksNobody() async throws {
    let rig = try await ConnectionRig()
    let session = try await rig.signIn(), lan = rig.other.at("nas.lan")
    #expect(await rig.connection.standing(session, lan) == .unconfirmed, "never added")
    rig.other.me("a-token", rig.alice)
    #expect(await rig.connection.allow(session, lan))
    rig.other.forget()
    #expect(await rig.connection.standing(session, lan) == .usable, "verified on this network")
    rig.network.moveTo("friend")
    #expect(await rig.connection.standing(session, lan) == .newNetwork, "private, plain, and never seen on this one")
    #expect(await rig.connection.standing(session, rig.server.endpoint) == .usable, "this device is this device anywhere")
    #expect(rig.other.requests.isEmpty)
    let older = session
    try await rig.signIn()
    #expect(await rig.connection.standing(older, rig.server.endpoint) == .unconfirmed, "an older session has nothing")
  }

  @Test func theDiscoveryHoldsToTheNetworkItBeganOn() async throws {
    let rig = try await ConnectionRig()
    try await rig.signIn()
    rig.other.set("/.well-known/immich", .json(#"{"api":{"endpoint":"/api"}}"#))
    rig.other.set("/api/server/ping", .json(#"{"res":"pong"}"#))
    guard case let .found(endpoint) = try await rig.connection.discovery.resolve(ServerAddress.parse(rig.other.base)!) else {
      Issue.record("not found")
      return
    }
    #expect(endpoint.text == rig.other.endpoint.text)
    #expect(rig.secrets(at: rig.other).isEmpty, "a search sends nothing of the session")
  }
}
