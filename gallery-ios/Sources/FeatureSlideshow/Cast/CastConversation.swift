import CoreModel
import Foundation

/// What a receiver says about what it plays (`MEDIA_STATUS`).
public struct CastMediaStatus: Hashable, Sendable {
  public enum State: String, Sendable { case idle, playing, paused, buffering }
  public var state = State.idle
  /// The video ran to its end, which stops the asking.
  public var finished = false
  public var position: Double?
  public var duration: Double?
  public init() {}
}

public enum CastEvent: Hashable, Sendable {
  /// The receiver's media app runs and listens.
  case connected
  /// Gone: closed by the receiver, by somebody else's phone, or the app stopped.
  case closed
  case media(CastMediaStatus)
  /// The receiver could not load what it was given.
  case failed
}

/// The talk of one connection (CASTV2), without the connection: what to send, and what what was heard means. The Flutter
/// app's `cast` package and `GCastRepository` / `GCastService`, in one place so that it can be tested whole.
public struct CastConversation: Sendable {
  public enum Namespace {
    public static let connection = "urn:x-cast:com.google.cast.tp.connection"
    public static let heartbeat = "urn:x-cast:com.google.cast.tp.heartbeat"
    public static let receiver = "urn:x-cast:com.google.cast.receiver"
    public static let media = "urn:x-cast:com.google.cast.media"
  }

  /// Google's own media receiver, as Flutter's.
  public static let mediaApp = "CC1AD845"
  static let me = "sender-0", device = "receiver-0"

  /// The media app's address on the receiver, once it runs.
  public private(set) var transport: String?
  private var session: String?
  public private(set) var mediaSession: Int?
  private var request = 0

  public init() {}

  public var isConnected: Bool { transport != nil }

  /// Connect, then start the media app.
  public mutating func opening() -> [CastEnvelope] {
    [
      message(Self.device, Namespace.connection, ["type": "CONNECT"]),
      message(Self.device, Namespace.receiver, ["type": "LAUNCH", "appId": Self.mediaApp, "requestId": nextRequest()]),
    ]
  }

  /// Every few seconds, or the receiver drops the connection.
  public func ping() -> CastEnvelope { message(Self.device, Namespace.heartbeat, ["type": "PING"]) }

  /// Stops the media app and leaves.
  public mutating func closing() -> [CastEnvelope] {
    var out: [CastEnvelope] = []
    if let session {
      out.append(message(Self.device, Namespace.receiver, ["type": "STOP", "sessionId": session, "requestId": nextRequest()]))
    }
    if let transport { out.append(message(transport, Namespace.connection, ["type": "CLOSE"])) }
    out.append(message(Self.device, Namespace.connection, ["type": "CLOSE"]))
    transport = nil
    session = nil
    mediaSession = nil
    return out
  }

  /// A photo or a video, from a link the receiver opens itself. Nothing until the media app runs.
  public mutating func load(_ url: String, contentType: String) -> [CastEnvelope] {
    guard let transport else { return [] }
    let media: [String: Any] = ["contentId": url, "contentUrl": url, "streamType": "BUFFERED", "contentType": contentType]
    return [message(transport, Namespace.media, ["type": "LOAD", "media": media, "autoplay": true, "requestId": nextRequest()])]
  }

  public enum Command: String, Sendable { case play = "PLAY", pause = "PAUSE", stop = "STOP", status = "GET_STATUS" }

  public mutating func command(_ command: Command) -> [CastEnvelope] {
    guard let transport else { return [] }
    var body: [String: Any] = ["type": command.rawValue, "requestId": nextRequest()]
    if let mediaSession { body["mediaSessionId"] = mediaSession }
    if command == .stop { mediaSession = nil }
    return [message(transport, Namespace.media, body)]
  }

  public mutating func seek(to seconds: Double) -> [CastEnvelope] {
    guard let transport, let mediaSession else { return [] }
    return [message(transport, Namespace.media, [
      "type": "SEEK", "mediaSessionId": mediaSession, "currentTime": max(0, seconds), "requestId": nextRequest(),
    ])]
  }

  /// What a message from the receiver means, and what has to be answered.
  public mutating func heard(_ e: CastEnvelope) -> (answer: [CastEnvelope], events: [CastEvent]) {
    guard let body = parsedJSON(Data(e.payload.utf8)) as? [String: Any], let type = body["type"] as? String else { return ([], []) }
    switch (e.namespace, type) {
    case (Namespace.heartbeat, "PING"):
      return ([message(e.source, Namespace.heartbeat, ["type": "PONG"])], [])
    case (Namespace.connection, "CLOSE"):
      // From the receiver itself or from the media app: either way nothing listens any more.
      guard e.source == Self.device || e.source == transport else { return ([], []) }
      let was = transport != nil || session != nil
      transport = nil
      session = nil
      mediaSession = nil
      return ([], was || e.source == Self.device ? [.closed] : [])
    case (Namespace.receiver, "RECEIVER_STATUS"):
      return receiverStatus(body)
    case (Namespace.media, "MEDIA_STATUS"):
      guard let first = (body["status"] as? [Any])?.first as? [String: Any] else { return ([], []) }
      return ([], [.media(mediaStatus(first))])
    case (Namespace.media, "LOAD_FAILED"), (Namespace.media, "LOAD_CANCELLED"), (Namespace.media, "INVALID_REQUEST"):
      return ([], [.failed])
    default:
      return ([], [])
    }
  }

  private mutating func receiverStatus(_ body: [String: Any]) -> (answer: [CastEnvelope], events: [CastEvent]) {
    let apps = ((body["status"] as? [String: Any])?["applications"] as? [Any])?.compactMap { $0 as? [String: Any] } ?? []
    let ours = apps.first { $0["appId"] as? String == Self.mediaApp }
    guard let ours, let id = ours["transportId"] as? String, let session = ours["sessionId"] as? String else {
      // Another app took the screen, or ours was stopped elsewhere.
      guard transport != nil else { return ([], []) }
      transport = nil
      self.session = nil
      mediaSession = nil
      return ([], [.closed])
    }
    self.session = session
    guard transport != id else { return ([], []) }
    transport = id
    return ([message(id, Namespace.connection, ["type": "CONNECT"])], [.connected])
  }

  private mutating func mediaStatus(_ s: [String: Any]) -> CastMediaStatus {
    var status = CastMediaStatus()
    switch s["playerState"] as? String {
    case "PLAYING": status.state = .playing
    case "PAUSED": status.state = .paused
    case "BUFFERING": status.state = .buffering
    default: status.state = .idle
    }
    status.finished = status.state == .idle && s["idleReason"] as? String == "FINISHED"
    if let id = s["mediaSessionId"] as? Int { mediaSession = id }
    status.position = (s["currentTime"] as? NSNumber)?.doubleValue
    status.duration = ((s["media"] as? [String: Any])?["duration"] as? NSNumber)?.doubleValue
    return status
  }

  private mutating func nextRequest() -> Int {
    request += 1
    return request
  }

  private func message(_ to: String, _ namespace: String, _ body: [String: Any]) -> CastEnvelope {
    let data = (try? JSONSerialization.data(withJSONObject: body, options: [.sortedKeys, .withoutEscapingSlashes])) ?? Data("{}".utf8)
    return CastEnvelope(Self.me, to, namespace, String(decoding: data, as: UTF8.self))
  }
}
