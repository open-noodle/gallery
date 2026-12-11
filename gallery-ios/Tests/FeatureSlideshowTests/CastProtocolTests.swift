import CoreModel
import Foundation
import Testing
@testable import FeatureSlideshow

/// The Cast protocol's frames and talk (37.2), without a receiver.
struct CastProtocolTests {
  typealias N = CastConversation.Namespace

  private func json(_ e: CastEnvelope) -> [String: Any] { parsedJSON(Data(e.payload.utf8)) as? [String: Any] ?? [:] }

  private func from(_ source: String, _ namespace: String, _ payload: String) -> CastEnvelope {
    CastEnvelope(source, "sender-0", namespace, payload)
  }

  private static let status = #"""
    {"type":"RECEIVER_STATUS","status":{"applications":[{"appId":"CC1AD845","sessionId":"s-1","transportId":"t-1"}]}}
    """#

  // MARK: Frames

  @Test func aFrameIsReadBackAsItWasWritten() throws {
    let e = CastEnvelope("sender-0", "receiver-0", N.receiver, #"{"type":"LAUNCH","name":"Café ☕︎ \#(String(repeating: "x", count: 300))"}"#)
    let frame = CastWire.frame(e)
    #expect(CastWire.length(frame.prefix(4)) == frame.count - 4)
    #expect(CastWire.read(frame.dropFirst(4)) == e)
  }

  /// The bytes of `castv2`'s own `CastMessage` for a PING, as Google's protobuf writes them.
  @Test func theBytesAreThoseOfTheProtocol() {
    let frame = CastWire.frame(CastEnvelope("a", "b", "n", "{}"))
    let expected: [UInt8] = [0, 0, 0, 17, 0x08, 0, 0x12, 1, 97, 0x1a, 1, 98, 0x22, 1, 110, 0x28, 0, 0x32, 2, 123, 125]
    #expect([UInt8](frame) == expected)
  }

  @Test func fieldsItDoesNotKnowArePassedOverAndBrokenOnesRefused() {
    let body = Data(CastWire.frame(CastEnvelope("a", "b", "n", "{}")).dropFirst(4))
    // A binary payload (7), a fixed 32 (field 9) and a fixed 64 (field 10) before the rest.
    let extra = Data([0x3a, 2, 1, 2, 0x4d, 1, 2, 3, 4, 0x51, 1, 2, 3, 4, 5, 6, 7, 8])
    #expect(CastWire.read(extra + body) == CastEnvelope("a", "b", "n", "{}"))
    #expect(CastWire.read(body.dropLast()) == nil)
    #expect(CastWire.read(Data([0x12, 200])) == nil)
    #expect(CastWire.read(Data([0x0f])) == nil)
    // Without its text it is a message for device authentication, which nothing here asks for.
    #expect(CastWire.read(Data([0x12, 1, 97, 0x1a, 1, 98, 0x22, 1, 110])) == nil)
  }

  @Test func aFrameLargerThanAnyReceiverSendsIsNotRead() {
    #expect(CastWire.length(Data([0, 1, 0, 0])) == 65536)
    #expect(CastWire.length(Data([0, 1, 0, 1])) == nil)
    #expect(CastWire.length(Data([255, 255, 255, 255])) == nil)
    #expect(CastWire.length(Data([0, 0, 1])) == nil)
  }

  // MARK: Talk

  @Test func itConnectsAndLaunchesGooglesMediaReceiver() {
    var talk = CastConversation()
    let out = talk.opening()
    #expect(out.map(\.destination) == ["receiver-0", "receiver-0"])
    #expect(out.map(\.namespace) == [N.connection, N.receiver])
    #expect(json(out[0])["type"] as? String == "CONNECT")
    #expect(json(out[1])["type"] as? String == "LAUNCH" && json(out[1])["appId"] as? String == "CC1AD845")
    #expect(!talk.isConnected)
  }

  @Test func aPingIsAnswered() {
    var talk = CastConversation()
    let (answer, events) = talk.heard(from("receiver-0", N.heartbeat, #"{"type":"PING"}"#))
    #expect(answer.count == 1 && answer[0].destination == "receiver-0" && json(answer[0])["type"] as? String == "PONG")
    #expect(events.isEmpty)
    #expect(json(talk.ping())["type"] as? String == "PING")
  }

  @Test func theMediaAppIsJoinedOnceWhenItRuns() {
    var talk = CastConversation()
    let (answer, events) = talk.heard(from("receiver-0", N.receiver, Self.status))
    #expect(answer.count == 1 && answer[0].destination == "t-1" && json(answer[0])["type"] as? String == "CONNECT")
    #expect(events == [.connected] && talk.isConnected && talk.transport == "t-1")
    let again = talk.heard(from("receiver-0", N.receiver, Self.status))
    #expect(again.answer.isEmpty && again.events.isEmpty)
  }

  @Test func anotherAppOnTheScreenOrAClosedConnectionEndsIt() {
    var talk = CastConversation()
    _ = talk.heard(from("receiver-0", N.receiver, Self.status))
    let other = #"{"type":"RECEIVER_STATUS","status":{"applications":[{"appId":"YouTube","sessionId":"y","transportId":"y"}]}}"#
    #expect(talk.heard(from("receiver-0", N.receiver, other)).events == [.closed])
    #expect(!talk.isConnected)
    // Before anything ran, an empty status says nothing.
    var fresh = CastConversation()
    #expect(fresh.heard(from("receiver-0", N.receiver, #"{"type":"RECEIVER_STATUS","status":{}}"#)).events.isEmpty)
    var closing = CastConversation()
    _ = closing.heard(from("receiver-0", N.receiver, Self.status))
    #expect(closing.heard(from("t-1", N.connection, #"{"type":"CLOSE"}"#)).events == [.closed])
    // Another sender's close is not ours.
    var stays = CastConversation()
    _ = stays.heard(from("receiver-0", N.receiver, Self.status))
    #expect(stays.heard(from("somebody", N.connection, #"{"type":"CLOSE"}"#)).events.isEmpty && stays.isConnected)
  }

  @Test func nothingIsLoadedBeforeTheMediaAppRunsAndThenToIt() throws {
    var talk = CastConversation()
    #expect(talk.load("http://x/y", contentType: "image/jpeg").isEmpty)
    #expect(talk.command(.play).isEmpty && talk.seek(to: 3).isEmpty)
    _ = talk.heard(from("receiver-0", N.receiver, Self.status))
    let load = try #require(talk.load("http://server/api/assets/a/thumbnail?size=fullsize&sessionKey=k", contentType: "image/heic").first)
    #expect(load.destination == "t-1" && load.namespace == N.media)
    let media = try #require(json(load)["media"] as? [String: Any])
    #expect(media["contentId"] as? String == "http://server/api/assets/a/thumbnail?size=fullsize&sessionKey=k")
    #expect(media["contentUrl"] as? String == media["contentId"] as? String)
    #expect(media["contentType"] as? String == "image/heic" && media["streamType"] as? String == "BUFFERED")
    #expect(json(load)["autoplay"] as? Bool == true)
  }

  @Test func whatTheReceiverPlaysIsReadAndItsSessionUsed() throws {
    var talk = CastConversation()
    _ = talk.heard(from("receiver-0", N.receiver, Self.status))
    let said = #"""
      {"type":"MEDIA_STATUS","status":[{"mediaSessionId":7,"playerState":"PLAYING","currentTime":12.5,"media":{"duration":60}}]}
      """#
    let events = talk.heard(from("t-1", N.media, said)).events
    var expected = CastMediaStatus()
    expected.state = .playing
    expected.position = 12.5
    expected.duration = 60
    #expect(events == [.media(expected)])
    let pause = try #require(talk.command(.pause).first)
    #expect(json(pause)["type"] as? String == "PAUSE" && json(pause)["mediaSessionId"] as? Int == 7)
    let seek = try #require(talk.seek(to: 30).first)
    #expect(json(seek)["currentTime"] as? Double == 30 && json(seek)["mediaSessionId"] as? Int == 7)
    let done = talk.heard(from("t-1", N.media, #"{"type":"MEDIA_STATUS","status":[{"playerState":"IDLE","idleReason":"FINISHED"}]}"#))
    if case let .media(status) = done.events.first { #expect(status.finished && status.state == .idle) } else { Issue.record("no status") }
    #expect(talk.heard(from("t-1", N.media, #"{"type":"LOAD_FAILED"}"#)).events == [.failed])
    #expect(talk.heard(from("t-1", N.media, "not json")).events.isEmpty)
  }

  @Test func leavingStopsTheMediaAppAndCloses() {
    var talk = CastConversation()
    _ = talk.heard(from("receiver-0", N.receiver, Self.status))
    let out = talk.closing()
    #expect(json(out[0])["type"] as? String == "STOP" && json(out[0])["sessionId"] as? String == "s-1")
    #expect(out.dropFirst().map(\.destination) == ["t-1", "receiver-0"])
    #expect(out.dropFirst().allSatisfy { json($0)["type"] as? String == "CLOSE" })
    #expect(!talk.isConnected)
  }

  /// Flutter's `isDisplay`: a speaker is no receiver for photos; a name it lacks is "Google Cast".
  @Test func onlyReceiversWithAScreenAreListed() {
    #expect(CastRecord(name: "svc", txt: ["ca": "4101", "fn": "Living room", "id": "abc"]).device == CastDevice(id: "abc", name: "Living room"))
    #expect(CastRecord(name: "svc", txt: ["ca": "2052", "fn": "Speaker"]).device == nil)
    #expect(CastRecord(name: "svc", txt: ["fn": "Unknown"]).device == nil)
    #expect(CastRecord(name: "svc", txt: ["ca": "5"]).device == CastDevice(id: "svc", name: "Google Cast"))
  }
}
