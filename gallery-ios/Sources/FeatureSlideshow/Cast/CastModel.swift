import CoreAPI
import CoreModel
import Foundation
import GalleryStrings
import Observation

/// A receiver found on the local network.
public struct CastDevice: Hashable, Sendable, Identifiable {
  public let id: String
  public let name: String
  public init(id: String, name: String) {
    self.id = id
    self.name = name
  }
}

/// One open connection to a receiver.
public protocol CastLine: Sendable {
  var incoming: AsyncStream<CastEnvelope> { get }
  func send(_ e: CastEnvelope)
  func close()
}

/// The local network: what receivers there are, and a connection to one.
public protocol CastNetwork: Sendable {
  /// Receivers that can show pictures, as long as the stream is listened to.
  func devices() -> AsyncStream<[CastDevice]>
  func open(_ device: CastDevice) async throws -> any CastLine
}

/// A short session of the server's for the receiver alone, which opens the links itself (Flutter: 15 minutes).
public struct CastKey: Sendable {
  public let token: String
  public let expires: Date?
  public init(token: String, expires: Date?) {
    self.token = token
    self.expires = expires
  }
}

public struct CastPorts: Sendable {
  public let network: any CastNetwork
  /// `POST /sessions`, the call Flutter makes.
  public let key: @Sendable () async throws -> CastKey
  /// The original's type, which the receiver is told (`GET /assets/{id}`, as Flutter).
  public let mediaType: @Sendable (RemoteId) async -> String?
  /// The server's address with `/api`; nil when signed out.
  public let server: @Sendable () -> String?
  public var now: @Sendable () -> Date = { Date() }
  public var wait: @Sendable (Double) async -> Void = { try? await Task.sleep(for: .seconds($0)) }
  public init(
    network: any CastNetwork, key: @escaping @Sendable () async throws -> CastKey, mediaType: @escaping @Sendable (RemoteId) async -> String?,
    server: @escaping @Sendable () -> String?
  ) {
    self.network = network
    self.key = key
    self.mediaType = mediaType
    self.server = server
  }
}

/// Casting (37.2), as the Flutter app's `CastNotifier`: discovery, one receiver, the photo or video of the viewer on it, and
/// the video's controls. Per account: the app makes one with the account's session and drops it with it.
@MainActor @Observable public final class CastModel {
  public private(set) var devices: [CastDevice] = []
  public private(set) var isSearching = false
  /// Being connected to, or connected.
  public private(set) var receiver: CastDevice?
  public private(set) var isCasting = false
  public private(set) var media = CastMediaStatus()
  /// The photo on the receiver.
  public private(set) var current: RemoteId?
  /// Whether it is a video, whose controls are offered.
  public private(set) var isVideo = false
  /// Said by the app's toasts.
  @ObservationIgnored public var say: (String) -> Void = { _ in }

  @ObservationIgnored private let ports: CastPorts
  @ObservationIgnored private let strings: Strings
  @ObservationIgnored private var talk = CastConversation()
  @ObservationIgnored private var line: (any CastLine)?
  @ObservationIgnored private var tasks: [String: Task<Void, Never>] = [:]
  @ObservationIgnored private var key: CastKey?
  /// What the viewer shows, for when a receiver comes.
  @ObservationIgnored private var shown: ViewerRow?
  @ObservationIgnored private var searchers = 0

  public init(_ ports: CastPorts, strings: Strings) {
    self.ports = ports
    self.strings = strings
  }

  /// The menu's and the bars' symbol (Flutter's `cast_rounded` and `cast_connected_rounded`).
  public static func symbol(isCasting: Bool) -> String { isCasting ? "tv.fill" : "tv" }

  // MARK: Finding receivers

  /// While a list is shown. Counted, so that two lists do not stop each other.
  public func search(_ on: Bool) {
    searchers = max(0, searchers + (on ? 1 : -1))
    if searchers == 0 {
      tasks.removeValue(forKey: "search")?.cancel()
      tasks.removeValue(forKey: "searched")?.cancel()
      isSearching = false
      return
    }
    guard tasks["search"] == nil else { return }
    isSearching = true
    let network = ports.network, wait = ports.wait
    // Bonjour says nothing while it finds nothing: after three seconds, as Flutter's search, the list says so.
    tasks["searched"] = Task { [weak self] in
      await wait(3)
      guard !Task.isCancelled else { return }
      self?.isSearching = false
    }
    tasks["search"] = Task { [weak self] in
      for await found in network.devices() {
        guard let self, !Task.isCancelled else { return }
        devices = found.sorted { utf16Order($0.name, $1.name) < 0 }
        isSearching = false
      }
      self?.isSearching = false
    }
  }

  // MARK: Connecting

  /// Leaves any other receiver first, as Flutter's list does.
  public func connect(_ device: CastDevice) {
    guard receiver?.id != device.id else { return }
    if receiver != nil { disconnect() }
    receiver = device
    let network = ports.network
    tasks["open"] = Task { [weak self] in
      do {
        let line = try await network.open(device)
        guard let self, !Task.isCancelled, receiver?.id == device.id else {
          line.close()
          return
        }
        listen(line)
      } catch {
        guard let self, receiver?.id == device.id else { return }
        ended()
      }
    }
  }

  public func disconnect() {
    guard receiver != nil else { return }
    let line = line
    talk.closing().forEach { line?.send($0) }
    ended()
    let wait = ports.wait
    // The receiver is given a moment to read the stop before the connection goes (Flutter waits 500 ms).
    Task {
      await wait(0.5)
      line?.close()
    }
  }

  private func listen(_ line: any CastLine) {
    self.line = line
    talk = CastConversation()
    talk.opening().forEach(line.send)
    tasks["read"] = Task { [weak self] in
      for await e in line.incoming {
        guard let self, !Task.isCancelled else { return }
        heard(e)
      }
      // The receiver went away or the network did.
      guard let self, !Task.isCancelled, self.line != nil else { return }
      ended()
      line.close()
    }
    let wait = ports.wait
    tasks["beat"] = Task { [weak self] in
      while !Task.isCancelled {
        await wait(5)
        guard let self, !Task.isCancelled, let line = self.line else { return }
        line.send(talk.ping())
      }
    }
  }

  private func heard(_ e: CastEnvelope) {
    let (answer, events) = talk.heard(e)
    answer.forEach { line?.send($0) }
    for event in events {
      switch event {
      case .connected:
        isCasting = true
        if let shown { show(shown) }
      case .closed:
        let line = line
        ended()
        line?.close()
      case let .media(status):
        media = status
        if status.finished { tasks.removeValue(forKey: "poll")?.cancel() }
      case .failed:
        media = CastMediaStatus()
      }
    }
  }

  private func ended() {
    for name in ["open", "read", "beat", "poll", "load"] { tasks.removeValue(forKey: name)?.cancel() }
    line = nil
    talk = CastConversation()
    receiver = nil
    isCasting = false
    current = nil
    isVideo = false
    media = CastMediaStatus()
  }

  // MARK: What is on the receiver

  /// The photo the viewer shows now; nil once it closed. A photo that is only on this device stops what plays, with a word.
  public func show(_ row: ViewerRow?) {
    shown = row
    guard isCasting, let row else { return }
    // A locked photo's address never leaves the phone (30). What played stops, so the receiver shows no earlier one instead.
    if row.visibility == .locked {
      stop()
      return
    }
    guard let id = row.ref.remote else {
      stop()
      say(strings(S.local_asset_cast_failed))
      return
    }
    guard id != current else { return }
    current = id
    isVideo = row.isVideo
    media = CastMediaStatus()
    let ports = ports, video = row.isVideo
    tasks.removeValue(forKey: "poll")?.cancel()
    tasks["load"] = Task { [weak self] in
      guard let self, let server = ports.server(), let key = await validKey() else { return }
      let type = await ports.mediaType(id)
      guard !Task.isCancelled, current == id, let type else { return }
      let url = Self.link(server, id, video: video, token: key.token)
      talk.load(url, contentType: type).forEach { line?.send($0) }
      // The receiver says little by itself about a video (Flutter asks every 500 ms).
      if video { poll(id) }
    }
  }

  private func poll(_ id: RemoteId) {
    let wait = ports.wait
    tasks["poll"] = Task { [weak self] in
      while !Task.isCancelled {
        guard let self, isCasting, current == id else { return }
        talk.command(.status).forEach { line?.send($0) }
        await wait(0.5)
      }
    }
  }

  private func validKey() async -> CastKey? {
    if let key, let expires = key.expires, expires.addingTimeInterval(-10) > ports.now() { return key }
    guard let made = try? await ports.key() else { return nil }
    key = made
    return made
  }

  /// The fullsize picture or the playback of the server, with the session's key, which the receiver opens without headers.
  nonisolated static func link(_ server: String, _ id: RemoteId, video: Bool, token: String) -> String {
    var allowed = CharacterSet.urlQueryAllowed
    allowed.remove(charactersIn: "&=+?#/")
    let key = token.addingPercentEncoding(withAllowedCharacters: allowed) ?? ""
    return video
      ? "\(server)/assets/\(id)/video/playback?sessionKey=\(key)"
      : "\(server)/assets/\(id)/thumbnail?size=fullsize&edited=true&sessionKey=\(key)"
  }

  // MARK: A video's controls

  public func play() { talk.command(.play).forEach { line?.send($0) } }
  public func pause() { talk.command(.pause).forEach { line?.send($0) } }

  public func toggle() {
    switch media.state {
    case .playing: pause()
    case .paused: play()
    default: break
    }
  }

  public func seek(to seconds: Double) { talk.seek(to: seconds).forEach { line?.send($0) } }

  /// Nothing on the receiver, still connected.
  public func stop() {
    talk.command(.stop).forEach { line?.send($0) }
    tasks.removeValue(forKey: "poll")?.cancel()
    tasks.removeValue(forKey: "load")?.cancel()
    current = nil
    isVideo = false
    media = CastMediaStatus()
  }
}
