import CoreAPI
import CoreModel
import Foundation
import GalleryStrings
import Synchronization
import Testing
@testable import FeatureSlideshow

let english = StringCatalog.shared.strings(.english)

/// Casting as the Flutter app's `CastNotifier` and `GCastService` do it (37.2), against a receiver played by the test.
@MainActor
struct CastModelTests {
  typealias N = CastConversation.Namespace

  final class Line: CastLine, @unchecked Sendable {
    let incoming: AsyncStream<CastEnvelope>
    let say: AsyncStream<CastEnvelope>.Continuation
    private let sent = Mutex<[CastEnvelope]>([])
    private let closed = Mutex(false)
    init() { (incoming, say) = AsyncStream.makeStream(of: CastEnvelope.self) }
    func send(_ e: CastEnvelope) { sent.withLock { $0.append(e) } }
    func close() {
      closed.withLock { $0 = true }
      say.finish()
    }
    var all: [CastEnvelope] { sent.withLock { $0 } }
    var isClosed: Bool { closed.withLock { $0 } }
    func types(_ namespace: String) -> [String] {
      all.filter { $0.namespace == namespace }.compactMap {
        (parsedJSON(Data($0.payload.utf8)) as? [String: Any])?["type"] as? String
      }
    }
    func loaded() -> [String] {
      all.filter { $0.namespace == N.media }.compactMap {
        ((parsedJSON(Data($0.payload.utf8)) as? [String: Any])?["media"] as? [String: Any])?["contentId"] as? String
      }
    }
  }

  final class Network: CastNetwork, @unchecked Sendable {
    let line = Line()
    let found: [CastDevice]
    init(_ found: [CastDevice]) { self.found = found }
    func devices() -> AsyncStream<[CastDevice]> {
      AsyncStream { $0.yield(found) }
    }
    func open(_ device: CastDevice) async throws -> any CastLine { line }
  }

  final class Server: @unchecked Sendable {
    let keys = Mutex(0)
    let types = Mutex<[RemoteId]>([])
    var expiresIn: TimeInterval = 900
  }

  static let tv = CastDevice(id: "tv", name: "Living room")
  static let photo = RemoteId(high: 9, low: 9)
  static let status = #"""
    {"type":"RECEIVER_STATUS","status":{"applications":[{"appId":"CC1AD845","sessionId":"s-1","transportId":"t-1"}]}}
    """#

  private func harness(expiresIn: TimeInterval = 900) -> (CastModel, Network, Server, Box) {
    let network = Network([Self.tv, CastDevice(id: "b", name: "Bedroom")]), server = Server()
    var ports = CastPorts(
      network: network,
      key: {
        let n = server.keys.withLock { $0 += 1; return $0 }
        return CastKey(token: "key+\(n)/=", expires: Date().addingTimeInterval(expiresIn))
      },
      mediaType: { id in
        server.types.withLock { $0.append(id) }
        return "image/jpeg"
      },
      server: { "https://photos.example/api" }
    )
    // The heartbeat never comes in a test; the questions about a video come quickly.
    ports.wait = { s in try? await Task.sleep(for: .milliseconds(s < 1 ? 20 : 600_000)) }
    let model = CastModel(ports, strings: english)
    let box = Box()
    model.say = { text in box.said.append(text) }
    return (model, network, server, box)
  }

  final class Box { var said: [String] = [] }

  private func until(_ what: @MainActor () -> Bool) async {
    for _ in 0..<300 where !what() { try? await Task.sleep(for: .milliseconds(10)) }
  }

  private func row(_ id: RemoteId?, video: Bool = false, locked: Bool = false) -> ViewerRow {
    var r = ViewerRow(ref: AssetRef(row: RowKey(low: 1), remote: id, device: id == nil ? DeviceKey("d") : nil)!, createdAt: 0)
    r.isVideo = video
    if locked { r.visibility = .locked }
    return r
  }

  private func connected() async -> (CastModel, Network, Server, Box) {
    let (model, network, server, box) = harness()
    model.connect(Self.tv)
    await until { network.line.types(N.receiver).contains("LAUNCH") }
    network.line.say.yield(CastEnvelope("receiver-0", "sender-0", N.receiver, Self.status))
    await until { model.isCasting }
    return (model, network, server, box)
  }

  // MARK: cast_action_test.dart

  @Test func offersToCastWhenNothingIsConnected() {
    let (model, _, _, _) = harness()
    #expect(!model.isCasting && CastModel.symbol(isCasting: model.isCasting) == "tv")
  }

  @Test func switchesToTheConnectedSymbolOnceCastingStarts() async {
    let (model, _, _, _) = await connected()
    #expect(model.isCasting && model.receiver == Self.tv && CastModel.symbol(isCasting: model.isCasting) == "tv.fill")
  }

  @Test func switchesBackWhenCastingStops() async {
    let (model, network, _, _) = await connected()
    network.line.say.yield(CastEnvelope("receiver-0", "sender-0", N.connection, #"{"type":"CLOSE"}"#))
    await until { !model.isCasting }
    #expect(!model.isCasting && model.receiver == nil && CastModel.symbol(isCasting: model.isCasting) == "tv")
  }

  // MARK: The rest of 37.2

  @Test func receiversAreListedWhileAListIsShown() async {
    let (model, _, _, _) = harness()
    model.search(true)
    await until { !model.devices.isEmpty }
    #expect(model.devices.map(\.name) == ["Bedroom", "Living room"])
    model.search(false)
  }

  /// Bonjour is silent while it finds nothing; the list says "no devices" after a while instead of waiting for ever.
  @Test func aSearchThatFindsNothingEndsItsWaiting() async {
    final class Silent: CastNetwork, @unchecked Sendable {
      func devices() -> AsyncStream<[CastDevice]> { AsyncStream { _ in } }
      func open(_ device: CastDevice) async throws -> any CastLine { throw CastFailure.refused }
    }
    var ports = CastPorts(network: Silent(), key: { CastKey(token: "", expires: nil) }, mediaType: { _ in nil }, server: { nil })
    ports.wait = { s in try? await Task.sleep(for: .milliseconds(s == 3 ? 30 : 600_000)) }
    let model = CastModel(ports, strings: english)
    model.search(true)
    #expect(model.isSearching)
    await until { !model.isSearching }
    #expect(!model.isSearching && model.devices.isEmpty)
    model.search(false)
  }

  @Test func connectingIsNotCastingUntilTheMediaAppRuns() async {
    let (model, network, _, _) = harness()
    model.connect(Self.tv)
    await until { network.line.types(N.receiver).contains("LAUNCH") }
    #expect(model.receiver == Self.tv && !model.isCasting)
    #expect(network.line.types(N.connection) == ["CONNECT"])
  }

  /// While browsing: each photo the viewer shows goes to the receiver, once, as a fullsize picture with a session key.
  @Test func thePhotoOnScreenGoesToTheReceiverOnce() async throws {
    let (model, network, server, _) = await connected()
    model.show(row(Self.photo))
    await until { !network.line.loaded().isEmpty }
    model.show(row(Self.photo))
    try? await Task.sleep(for: .milliseconds(50))
    let links = network.line.loaded()
    #expect(links == ["https://photos.example/api/assets/\(Self.photo)/thumbnail?size=fullsize&edited=true&sessionKey=key%2B1%2F%3D"])
    #expect(server.types.withLock { $0 } == [Self.photo] && model.current == Self.photo)
    #expect(network.line.all.filter { $0.namespace == N.media }.allSatisfy { $0.destination == "t-1" })
  }

  @Test func whatWasShownBeforeTheReceiverRanGoesOnceItRuns() async {
    let (model, network, _, _) = harness()
    model.show(row(Self.photo))
    model.connect(Self.tv)
    await until { network.line.types(N.receiver).contains("LAUNCH") }
    #expect(network.line.loaded().isEmpty)
    network.line.say.yield(CastEnvelope("receiver-0", "sender-0", N.receiver, Self.status))
    await until { !network.line.loaded().isEmpty }
    #expect(network.line.loaded().count == 1)
  }

  /// "a device-only photo stops it with a message (e)".
  @Test func aPhotoOnlyOnThisDeviceStopsWhatPlaysWithAWord() async {
    let (model, network, _, box) = await connected()
    model.show(row(Self.photo))
    await until { !network.line.loaded().isEmpty }
    model.show(row(nil))
    #expect(network.line.types(N.media).last == "STOP")
    #expect(box.said == [english(S.local_asset_cast_failed)] && model.current == nil)
    // Back to a photo of the server: it is sent again.
    model.show(row(Self.photo))
    await until { network.line.loaded().count == 2 }
    #expect(network.line.loaded().count == 2)
  }

  /// A locked photo's address never leaves the phone (30): what played stops, and nothing is loaded in its place.
  @Test func aLockedPhotoIsNeverSentAndStopsWhatPlays() async {
    let (model, network, server, _) = await connected()
    model.show(row(Self.photo))
    await until { !network.line.loaded().isEmpty }
    model.show(row(RemoteId(high: 7, low: 7), locked: true))
    try? await Task.sleep(for: .milliseconds(50))
    #expect(network.line.loaded().count == 1 && network.line.types(N.media).last == "STOP")
    #expect(!server.types.withLock { $0 }.contains(RemoteId(high: 7, low: 7)) && model.current == nil)
  }

  @Test func theKeyIsMadeOnceAndAgainOnlyNearItsEnd() async {
    let (model, network, server, _) = await connected()
    for n in 1...3 {
      model.show(row(RemoteId(high: 1, low: UInt64(n))))
      await until { network.line.loaded().count == n }
    }
    #expect(server.keys.withLock { $0 } == 1)
    let late = harness(expiresIn: 5)
    late.0.connect(Self.tv)
    await until { late.1.line.types(N.receiver).contains("LAUNCH") }
    late.1.line.say.yield(CastEnvelope("receiver-0", "sender-0", N.receiver, Self.status))
    await until { late.0.isCasting }
    for n in 1...2 {
      late.0.show(row(RemoteId(high: 1, low: UInt64(n))))
      await until { late.1.line.loaded().count == n }
    }
    // Ten seconds of margin: a key of five is made again each time.
    #expect(late.2.keys.withLock { $0 } == 2)
  }

  /// "video with controls": its status is asked for until it ends, and its controls reach the receiver.
  @Test func aVideoIsFollowedAndControlled() async throws {
    let (model, network, _, _) = await connected()
    model.show(row(Self.photo, video: true))
    await until { network.line.types(N.media).filter { $0 == "GET_STATUS" }.count >= 2 }
    #expect(network.line.loaded() == ["https://photos.example/api/assets/\(Self.photo)/video/playback?sessionKey=key%2B1%2F%3D"])
    #expect(model.isVideo)
    let status = #"""
      {"type":"MEDIA_STATUS","status":[{"mediaSessionId":3,"playerState":"PLAYING","currentTime":4,"media":{"duration":20}}]}
      """#
    network.line.say.yield(CastEnvelope("t-1", "sender-0", N.media, status))
    await until { model.media.state == .playing }
    #expect(model.media.position == 4 && model.media.duration == 20)
    model.toggle()
    model.seek(to: 10)
    let media = network.line.types(N.media)
    #expect(media.contains("PAUSE") && media.contains("SEEK"))
    network.line.say.yield(CastEnvelope("t-1", "sender-0", N.media, #"{"type":"MEDIA_STATUS","status":[{"playerState":"IDLE","idleReason":"FINISHED"}]}"#))
    await until { model.media.finished }
    let asked = network.line.types(N.media).filter { $0 == "GET_STATUS" }.count
    try? await Task.sleep(for: .milliseconds(120))
    #expect(network.line.types(N.media).filter { $0 == "GET_STATUS" }.count <= asked + 1)
  }

  @Test func leavingStopsTheReceiversAppAndClosesTheLine() async {
    let (model, network, _, _) = await connected()
    model.disconnect()
    #expect(!model.isCasting && model.receiver == nil)
    #expect(network.line.types(N.receiver).last == "STOP")
    await until { network.line.isClosed }
    #expect(network.line.isClosed)
  }

  @Test func aLineThatEndsEndsTheCasting() async {
    let (model, network, _, _) = await connected()
    network.line.say.finish()
    await until { !model.isCasting }
    #expect(!model.isCasting && model.receiver == nil)
  }
}
