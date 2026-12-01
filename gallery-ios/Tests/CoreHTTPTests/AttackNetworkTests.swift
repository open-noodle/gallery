@testable import CoreHTTP
import CoreAPI
import CoreModel
import CryptoKit
import Foundation
import Synchronization
import Testing

/// What a change of network, a broken connection and a 401 could do.
@Suite(.timeLimit(.minutes(3)))
struct AttackNetworkTests {
  /// A session over plain http whose connections go where `route` says.
  private final class Routed: Sendable {
    let rig: ConnectionRig
    let wire: Wire
    let relay: Relay
    let scope: RequestScope

    init(_ route: @escaping Relay.Route) async throws {
      rig = try await ConnectionRig()
      let relay = try await Relay(route)
      self.relay = relay
      let network = rig.network
      wire = Wire(ClientIdentity(version: "1", deviceModel: "m"), rig.log, nil, network, anchors: .init()) { relay.apply($0) }
      let home = rig.server.at("nas.lan")
      scope = RequestScope(server: home, token: "a-token", guardian: Places(network: network, resolve: { _ in [] }).guardian("home", allowPrivate: true))
    }

    func get(_ method: String = "GET") async -> String? {
      let url = scope.server.appending(["x"])
      return await kind { try await wire.send(Outgoing(url: url, method: method, body: method == "GET" ? nil : Data(), scope: scope, deadline: 8)) }
    }
  }

  // MARK: What URLSession repeats by itself

  /// The one attack that works: the server hangs up, the network is another one and nobody has told the app yet. `URLSession`
  /// opens a new connection by itself, to whoever has the address there, and sends the token.
  @Test func aRepeatedGETReachesWhoeverHasTheAddressWhenNobodyToldTheAppOfTheChange() async throws {
    let ports = Shared<(home: UInt16, cafe: UInt16)>((0, 0))
    let network = Shared<FakeNetwork?>(nil)
    let routed = try await Routed { _, _, _ in network.value?.place == "cafe" ? ports.value.cafe : ports.value.home }
    let rig = routed.rig
    ports.value = (rig.server.port, rig.other.port)
    network.value = rig.network
    rig.server["/api/x"] = { [network = rig.network] _ in
      network.place = "cafe"
      return Reply(hangsUp: true)
    }
    #expect(await routed.get() == "unreachable", "what came back is not believed")
    withKnownIssue("URLSession repeats a broken GET on a new connection", isIntermittent: true) {
      #expect(rig.secrets(at: rig.other).isEmpty)
    }
  }

  /// The same with a relay that asks before it connects.
  @Test func aRelayInTheProcessRefusesTheRepetition() async throws {
    let ports = Shared<(home: UInt16, cafe: UInt16)>((0, 0))
    let network = Shared<FakeNetwork?>(nil)
    let routed = try await Routed { _, _, _ in
      // What the app's own would ask: is this still the network the request was made on?
      network.value?.place == "home" ? ports.value.home : nil
    }
    let rig = routed.rig
    ports.value = (rig.server.port, rig.other.port)
    network.value = rig.network
    #expect(await routed.get() == nil, "it works through one")
    rig.server["/api/x"] = { [network = rig.network] _ in
      network.place = "cafe"
      return Reply(hangsUp: true)
    }
    #expect(await routed.get() == "unreachable")
    await aMoment()
    #expect(rig.other.requests.isEmpty && rig.server.sent("/api/x").count == 2)
  }

  /// What is repeated, on how many connections: nothing that changes something.
  @Test(arguments: ["GET", "POST", "PATCH", "PUT", "DELETE"])
  func whatIsRepeatedAndWhatIsNot(_ method: String) async throws {
    let port = Shared<UInt16>(0)
    let routed = try await Routed { _, _, _ in port.value }
    let rig = routed.rig
    port.value = rig.server.port
    rig.server.set("/api/x", Reply(hangsUp: true))
    _ = await routed.get(method)
    await aMoment()
    let sent = rig.server.sent("/api/x").count
    #expect(method == "GET" ? (1...3).contains(sent) : sent == 1, "\(method) \(sent)")
    #expect(routed.relay.connections <= 3)
  }

  /// The body that keeps these from being repeated arrives as any other.
  @Test(arguments: ["PUT", "DELETE"])
  func whatIsNotRepeatedIsSentAsGiven(_ method: String) async throws {
    let rig = try await ConnectionRig()
    let session = try await rig.signIn(nil, rig.server.at("nas.lan"))
    for body in [nil, #"{"ids":["\u{E4}"]}"#] {
      rig.server.forget()
      #expect(await rig.call(method, "x", body, of: session) == nil)
      let sent = try #require(rig.server.sent("/api/x").first)
      #expect(sent.method == method && sent.text == body ?? "" && sent["Content-Length"] == "\(Data((body ?? "").utf8).count)" && sent["Transfer-Encoding"] == nil)
    }
    rig.server.set("/api/x", .json(#"{"message":"x"}"#, 401).with("WWW-Authenticate", "Basic realm=x"))
    #expect(await rig.call(method, "x", "{}", of: session) == "unauthorized")
    rig.server.set("/api/x", .json("{}", 403))
    #expect(await rig.call(method, "x", "{}", of: session) == "forbidden")
    #expect(rig.server.sent("/api/x").count == 3)
  }

  /// A machine that asks for other credentials than the app has gets none.
  @Test(arguments: ["Basic realm=x", "Digest realm=x, nonce=y, qop=auth", "NTLM", "Negotiate", "Bearer"])
  func aChallengeIsNotAnswered(_ challenge: String) async throws {
    let rig = try await ConnectionRig()
    let session = try await rig.signIn()
    rig.server.set("/api/x", .json(#"{"message":"x"}"#, 401).with("WWW-Authenticate", challenge))
    #expect(await rig.get(of: session) == "unauthorized")
    rig.server.set("/api/y", .json("{}", 407).with("Proxy-Authenticate", challenge))
    _ = await rig.get("y", of: session)
    #expect(rig.server.requests.allSatisfy { $0["Authorization"] == nil && $0["Proxy-Authorization"] == nil })
    #expect(rig.server.sent("/api/x").count == 1)
    _ = await rig.connection.check()
    rig.server.set("/api/socket.io", .json("{}", 401).with("WWW-Authenticate", challenge))
    #expect(await kind { try await rig.connection.openSocket(session, ["socket.io"]) } == "unreachable")
    #expect(rig.server.sent("/api/socket.io").count <= 1)
  }

  /// An answer that began is not asked for again.
  @Test func aGETWhoseAnswerBrokeOffIsNotRepeated() async throws {
    let seen = Events()
    let raw = try await RawServer { connection, _ in
      seen.add("request")
      _ = await connection.write(Data("HTTP/1.1 200 X\r\nContent-Type: application/json\r\nContent-Length: 100\r\n\r\n{".utf8))
    }
    let rig = try await ConnectionRig()
    let base = raw.endpoint, wire = rig.wire
    await #expect(throws: ServerUnavailable.self) { try await wire.send(Outgoing(url: base, scope: RequestScope(server: base, token: "t"), deadline: 8)) }
    await aMoment()
    #expect(seen.all.count == 1)
  }

  /// Sign-in has connections of its own, and asks who the token belongs to over them.
  @Test func signInsOwnGETIsNotRepeatedOnceTheAppIsInTheBackground() async throws {
    let rig = try await ConnectionRig()
    let other = rig.wire.another()
    rig.foreground.set(true)
    let base = rig.server.at("nas.lan")
    let transport = SignInTransport(
      other, rig.network, base, headers: [], token: "a-token", cookies: nil,
      guardian: Places(network: rig.network, resolve: { _ in [] }).guardian("home", allowPrivate: true), deadline: 8
    )
    rig.server["/api/who"] = { [foreground = rig.foreground] _ in
      foreground.set(false)
      return Reply(hangsUp: true)
    }
    #expect(await kind { try await transport.execute(ApiRequest(method: "GET", path: ["who"])) } == "unreachable")
    await aMoment()
    #expect(rig.server.sent("/api/who").count == 1)
  }

  /// Nobody has told the app yet: a socket that opened on another network is not the server's.
  @Test func aSocketFromAnotherNetworkIsNotBelieved() async throws {
    let rig = try await ConnectionRig()
    let session = try await rig.signIn(nil, rig.server.at("nas.lan"))
    let upgrade = Reply(code: 101, headers: [("Upgrade", "websocket"), ("Connection", "Upgrade")])
    rig.server["/api/socket.io"] = { [network = rig.network] request in
      network.place = "cafe"
      return upgrade.with("Sec-WebSocket-Accept", Self.accept(request["Sec-WebSocket-Key"] ?? ""))
    }
    #expect(await kind { try await rig.connection.openSocket(session, ["socket.io"]) } == "unreachable")
    rig.network.place = "home"
    rig.server["/api/socket.io"] = { request in upgrade.with("Sec-WebSocket-Accept", Self.accept(request["Sec-WebSocket-Key"] ?? "")) }
    _ = await rig.connection.check()
    #expect(await kind { try await rig.connection.openSocket(session, ["socket.io"]) } == nil, "one of its own is")
  }

  private static func accept(_ key: String) -> String {
    Data(Insecure.SHA1.hash(data: Data((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").utf8))).base64EncodedString()
  }

  // MARK: 401

  /// A gateway's refusal in JSON. Its server marks what it says itself (`x-correlation-id`, `global-exception.filter.ts`).
  @Test(arguments: [#"{"message":"Unauthorized"}"#, #"{"message":"No API key found in request"}"#, #"{"message":["x"]}"#, #"{"error":"x"}"#, ""])
  func aProxys401InJSONEndsNothing(_ body: String) async throws {
    let rig = try await ConnectionRig()
    let session = try await rig.signIn()
    let reply = Reply(code: 401, headers: [("Content-Type", "application/json")], body: Data(body.utf8))
    rig.server.set("/api/x", reply)
    rig.server.set("/api/users/me", reply)
    #expect(await rig.get(of: session) == "unauthorized")
    await eventually("asked") { !rig.server.sent("/api/users/me").isEmpty }
    await aMoment()
    #expect(rig.sessions.state.value == .active(session))
    // The server's own, of now and of before 5.0.
    rig.server.set("/api/users/me", Reply(code: 401, headers: [("Content-Type", "application/json")], body: Data(
      #"{"message":"Invalid user token","error":"Unauthorized","statusCode":401,"correlationId":"abc"}"#.utf8
    )))
    _ = await rig.get(of: session)
    await eventually("ended") { rig.sessions.state.value == .expired(rig.alice) }
  }

  @Test func aFloodOf401sAsksAboutTheTokenAFewTimes() async throws {
    let rig = try await ConnectionRig()
    let session = try await rig.signIn()
    rig.server.set("/api/x", .json(#"{"message":"x"}"#, 401))
    await withTaskGroup(of: Void.self) { group in
      for _ in 1...200 { group.addTask { _ = await rig.get(of: session) } }
    }
    await aMoment()
    let asked = rig.server.sent("/api/users/me").count
    #expect((1...40).contains(asked), "\(asked)")
    #expect(rig.sessions.state.value == .active(session))
  }

  /// A 401 that the token is asked about while the user signs in again as the same account.
  @Test func a401OfTheOldTokenDoesNotEndTheSameAccountsNewSession() async throws {
    let rig = try await ConnectionRig()
    let old = try await rig.signIn()
    let asked = Latch(), hold = Latch()
    rig.server.set("/api/x", .json(#"{"message":"x"}"#, 401))
    rig.server["/api/users/me"] = { _ in
      asked.open()
      await hold.wait()
      return .json(#"{"message":"Invalid user token"}"#, 401)
    }
    _ = await rig.get(of: old)
    await asked.wait()
    let new = try await rig.signIn(token: "new-token")
    hold.open()
    await aMoment()
    #expect(rig.sessions.state.value == .active(new))
  }

  // MARK: Another server at the address

  @Test(arguments: [
    #"{"id":"OTHER"}"#, #"{"id":"ME","ID":"x"}x"#, #"{"user":{"id":"ME"}}"#, #"[{"id":"ME"}]"#, #"{"id":["ME"]}"#, #"{"id":" ME"}"#, #"{"id":"{ME}"}"#,
    #"{"id":"OTHER","id":"OTHER"}"#,
  ])
  func aServerThatDoesNotSayWhoTheUserIsGetsNothingElse(_ body: String) async throws {
    let rig = try await ConnectionRig()
    let session = try await rig.signIn(on: nil)
    rig.server.set("/api/users/me", .json(body.replacing("ME", with: "\(rig.alice.userId)").replacing("OTHER", with: "\(rig.bob.userId)")))
    #expect(await rig.get(of: session) == "unreachable")
    #expect(Set(rig.server.paths).isSubset(of: ["/api/users/me", "/api/server/ping"]))
    #expect(rig.sessions.state.value == .active(session))
  }
}
