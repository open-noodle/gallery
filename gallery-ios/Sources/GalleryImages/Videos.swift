@preconcurrency import AVFoundation
import CoreAPI
import CoreHTTP
import CoreModel
import Foundation
import Synchronization
import UniformTypeIdentifiers

/// Where a video, or the moving part of a photo, can be played from.
public enum VideoPlace: Hashable, Sendable {
  /// `network`: from iCloud, if it is only there.
  case device(network: Bool)
  case server(RemoteId)
}

public enum VideoPlan {
  /// In the order they are tried. The device's copy first, whatever the setting says, because it costs nothing; a photo whose
  /// device copy does not move is moved by the server's.
  public static func places(_ row: ViewerRow, offline: Bool) -> [VideoPlace] {
    let motion = !row.isVideo
    let device = row.ref.device != nil && (!motion || row.isDeviceLive)
    let remote = motion ? row.motion : row.ref.remote
    var all: [VideoPlace] = []
    if device && !row.isInCloud { all.append(.device(network: false)) }
    if let remote, !offline { all.append(.server(remote)) }
    if device && row.isInCloud && !offline { all.append(.device(network: true)) }
    return all
  }
}

/// A video to play, and what it needs while it plays.
public struct PlayableVideo: Sendable {
  public let asset: AVAsset
  private let keep: (any Sendable)?

  public init(_ asset: AVAsset, keeping keep: (any Sendable)? = nil) {
    self.asset = asset
    self.keep = keep
  }
}

public protocol ViewerVideos: Sendable {
  /// Nil when there is nothing to play.
  func video(_ row: ViewerRow) async -> PlayableVideo?
}

/// The photo library's videos. `row` is a video, or a photo with a moving part.
public protocol DeviceVideos: Sendable {
  func video(_ row: ViewerRow, network: Bool) async throws -> AVAsset
}

public struct VideoLoader: ViewerVideos {
  private let device: (any DeviceVideos)?
  private let streams: (any VideoStreams)?
  private let settings: @Sendable () -> ViewerSettings
  private let offered: @Sendable () -> Bool
  private let cost: @Sendable () -> NetworkCost
  private let offline: @Sendable () -> Bool

  /// `offered`: the server makes small copies. `cost`: of the network, now.
  public init(
    device: (any DeviceVideos)?, streams: (any VideoStreams)?, settings: @escaping @Sendable () -> ViewerSettings,
    offered: @escaping @Sendable () -> Bool, cost: @escaping @Sendable () -> NetworkCost, offline: @escaping @Sendable () -> Bool
  ) {
    self.device = device
    self.streams = streams
    self.settings = settings
    self.offered = offered
    self.cost = cost
    self.offline = offline
  }

  public func video(_ row: ViewerRow) async -> PlayableVideo? {
    for place in VideoPlan.places(row, offline: offline()) {
      switch place {
      case .device(let network):
        if let device, let asset = try? await device.video(row, network: network) { return PlayableVideo(asset) }
      case .server(let id):
        guard let streams else { continue }
        let s = settings()
        let route = VideoRoute.choose(original: s.originalVideo, dataSaver: s.dataSaver, offered: offered(), cost: cost)
        return StreamedVideo.make(streams, route.path(id))
      }
      if Task.isCancelled { return nil }
    }
    return nil
  }
}

/// A part of a video's file, as it comes.
public struct VideoPart: Sendable {
  public var total: Int64?
  public var start: Int64
  public var isRanged: Bool
  public var type: String?
  public var next: @Sendable () async throws -> Data?
  public var cancel: @Sendable () -> Void

  public init(
    total: Int64?, start: Int64, isRanged: Bool, type: String?, next: @escaping @Sendable () async throws -> Data?,
    cancel: @escaping @Sendable () -> Void
  ) {
    self.total = total
    self.start = start
    self.isRanged = isRanged
    self.type = type
    self.next = next
    self.cancel = cancel
  }
}

public protocol VideoStreams: Sendable {
  func part(_ path: [String], from: Int64, count: Int64?) async throws -> VideoPart
}

/// The session's server, by the rules of every request.
public struct ServerVideos: VideoStreams {
  private let connection: ServerConnection
  private let session: Session

  public init(_ connection: ServerConnection, _ session: Session) {
    self.connection = connection
    self.session = session
  }

  public func part(_ path: [String], from: Int64, count: Int64?) async throws -> VideoPart {
    let part = try await connection.video(session, path, from: from, count: count)
    return VideoPart(
      total: part.total, start: part.start, isRanged: part.isRanged, type: part.type, next: { try await part.body.next() },
      cancel: { part.body.cancel() })
  }
}

/// Feeds a player with what our own requests bring: the player itself does no client certificates, no passwords of proxies, and
/// would show its headers to whoever a redirect names. It is given an address nothing can be fetched from.
public final class StreamedVideo: NSObject, AVAssetResourceLoaderDelegate, Sendable {
  static let scheme = "gallery-video"
  /// What is handed over in one go; then the player has to ask again. It would take a whole file as fast as it comes.
  static let slice: Int64 = 4 << 20

  private let streams: any VideoStreams
  private let path: [String]
  private let slice: Int64
  private let running = Mutex<[ObjectIdentifier: Task<Void, Never>]>([:])
  private let queue = DispatchQueue(label: "de.opennoodle.gallery.video")

  private init(_ streams: any VideoStreams, _ path: [String], _ slice: Int64) {
    self.streams = streams
    self.path = path
    self.slice = slice
  }

  deinit { running.withLock { $0.values.forEach { $0.cancel() } } }

  static func make(_ streams: any VideoStreams, _ path: [String], slice: Int64 = StreamedVideo.slice) -> PlayableVideo? {
    guard let url = URL(string: "\(scheme)://video/\(UUID().uuidString)") else { return nil }
    let loader = StreamedVideo(streams, path, slice)
    let asset = StreamedAsset(url, loader)
    asset.resourceLoader.setDelegate(loader, queue: loader.queue)
    return PlayableVideo(asset, keeping: loader)
  }

  // A request belongs to the player, which uses it on our queue.
  private struct Asked: @unchecked Sendable { let request: AVAssetResourceLoadingRequest }

  public func resourceLoader(
    _: AVAssetResourceLoader, shouldWaitForLoadingOfRequestedResource request: AVAssetResourceLoadingRequest
  ) -> Bool {
    guard request.request.url?.scheme == Self.scheme else { return false }
    let asked = Asked(request: request), id = ObjectIdentifier(request)
    let task = Task { [weak self, streams, path, slice, queue] in
      let error = await Self.serve(asked, streams, path, slice, queue)
      queue.async {
        if !asked.request.isCancelled && !asked.request.isFinished {
          if let error { asked.request.finishLoading(with: error) } else { asked.request.finishLoading() }
        }
      }
      _ = self?.running.withLock { $0.removeValue(forKey: id) }
    }
    running.withLock { $0[id] = task }
    return true
  }

  public func resourceLoader(_: AVAssetResourceLoader, didCancel request: AVAssetResourceLoadingRequest) {
    running.withLock { $0.removeValue(forKey: ObjectIdentifier(request)) }?.cancel()
  }

  private static func serve(
    _ asked: Asked, _ streams: any VideoStreams, _ path: [String], _ slice: Int64, _ queue: DispatchQueue
  ) async -> (any Error)? {
    func onQueue<T: Sendable>(_ work: @escaping @Sendable () -> T) async -> T {
      await withCheckedContinuation { done in queue.async { done.resume(returning: work()) } }
    }
    do {
      if asked.request.contentInformationRequest != nil {
        let part = try await streams.part(path, from: 0, count: 2)
        part.cancel()
        await onQueue {
          guard let info = asked.request.contentInformationRequest else { return }
          info.contentType = Self.type(part.type)
          info.contentLength = part.total ?? 0
          info.isByteRangeAccessSupported = part.isRanged
        }
      }
      guard asked.request.dataRequest != nil else { return nil }
      var at = await onQueue { asked.request.dataRequest?.currentOffset ?? 0 }
      let end = await onQueue { () -> Int64? in
        guard let data = asked.request.dataRequest, !data.requestsAllDataToEndOfResource else { return nil }
        return data.requestedOffset + Int64(data.requestedLength)
      }
      let stop = min(end ?? .max, at + slice)
      var empty = 0
      while at < stop {
        try Task.checkCancellation()
        let before = at
        do {
          at = try await feed(asked, streams, path, from: at, to: stop, onQueue)
        } catch AppError.gone where at > 0 {
          return nil  // past the end of a file whose size nobody knew
        }
        // A connection that broke off after some bytes goes on from there; one that gives nothing twice does not.
        empty = at == before ? empty + 1 : 0
        if empty > 1 { throw AppError.unreachable }
        if empty == 1, end == nil { return nil }
      }
      return nil
    } catch {
      return error
    }
  }

  /// Hands over what comes, and returns how far that went.
  private static func feed(
    _ asked: Asked, _ streams: any VideoStreams, _ path: [String], from: Int64, to stop: Int64,
    _ onQueue: (@escaping @Sendable () -> Void) async -> Void
  ) async throws -> Int64 {
    let part = try await streams.part(path, from: from, count: stop - from)
    defer { part.cancel() }
    var place = part.start, at = from
    // A server without parts sends everything; what is before the place is dropped.
    while at < stop {
      let piece: Data?
      do { piece = try await part.next() } catch {
        if at > from, !Task.isCancelled { return at }
        throw error
      }
      guard let piece else { return at }
      let skip = max(0, min(Int64(piece.count), at - place))
      let take = min(Int64(piece.count) - skip, stop - at)
      place += Int64(piece.count)
      if take > 0 {
        let bytes = Data(piece.dropFirst(Int(skip)).prefix(Int(take)))
        await onQueue { if !asked.request.isCancelled { asked.request.dataRequest?.respond(with: bytes) } }
        at += take
      }
    }
    return at
  }

  /// What the player knows it by. What the server calls a video and is nothing else is taken for the usual one.
  static func type(_ mime: String?) -> String {
    let plain = mime.map { String($0.prefix { $0 != ";" }).trimmingCharacters(in: .whitespaces) }
    let type = plain.flatMap { UTType(mimeType: $0) }
    return (type?.conforms(to: .audiovisualContent) == true ? type : nil)?.identifier ?? UTType.mpeg4Movie.identifier
  }
}

/// The player holds its loader only weakly, so the asset holds it: whoever keeps just the asset, as the editor's trim strip
/// does, can still read it.
final class StreamedAsset: AVURLAsset, @unchecked Sendable {
  let loader: StreamedVideo

  init(_ url: URL, _ loader: StreamedVideo) {
    self.loader = loader
    super.init(url: url, options: nil)
  }
}
