import CoreAPI
import CoreGraphics
import CoreHTTP
import CoreModel
import Foundation
import Synchronization

/// Where the whole picture of a photo can come from.
public enum PicturePlace: Hashable, Sendable {
  /// `network`: from iCloud, if it is only there.
  case device(network: Bool)
  /// The server's own of about a screen, from wherever it is.
  case preview
  /// The same, if it is on this device.
  case keptPreview
  case original
}

/// Why no more than a thumbnail is shown.
public enum PictureMissing: Hashable, Sendable {
  /// No server, and nothing kept.
  case notHere
  case inICloud
  /// Nothing the system can decode, and no preview.
  case unreadable
}

/// Which places are asked, in which order (spec 4.7, 4.12). `first` one after the other, each better than the last; if none of
/// them gave anything, `otherwise`.
public struct PicturePlan: Hashable, Sendable {
  public let first: [PicturePlace]
  public let otherwise: [PicturePlace]
  public let missing: PictureMissing

  public init(_ row: ViewerRow, _ settings: ViewerSettings, offline: Bool) {
    let remote = row.ref.remote != nil
    // An edit exists on the server only.
    let device = row.ref.device != nil && !(remote && (row.isEdited || settings.preferRemote))
    let wantsOriginal = !row.isVideo && (settings.loadOriginal || row.isAnimated)
    let server: [PicturePlace] = !remote ? [] : offline ? [.keptPreview] : wantsOriginal ? [.preview, .original] : [.preview]
    let copy: [PicturePlace] = row.ref.device == nil || (row.isInCloud && offline) ? [] : [.device(network: row.isInCloud)]
    missing =
      row.isInCloud && !remote ? .inICloud : row.isInCloud && row.ref.device != nil ? .inICloud : offline ? .notHere : .unreadable
    if device && !row.isInCloud {
      first = copy
      otherwise = server
    } else if remote {
      first = server
      // The wrong version is better than none, the server's edit excepted.
      otherwise = row.isEdited ? [] : copy
    } else {
      first = copy
      otherwise = []
    }
  }
}

/// What a place gives.
public enum PictureBytes: @unchecked Sendable {
  case file(PictureFile)
  /// The first frame of a video.
  case image(CGImage)
}

/// The places. The server's are `ViewerServerPictures`; a device's photos are PhotoKit's, which this module does not see.
public protocol PicturePlaces: Sendable {
  func device(_ row: ViewerRow, network: Bool, progress: @escaping @Sendable (Double) -> Void) async throws -> PictureBytes
  func preview(_ row: ViewerRow) async throws -> PictureFile
  /// Nil when it is not on this device.
  func keptPreview(_ row: ViewerRow) async -> PictureFile?
  func original(_ row: ViewerRow) async throws -> PictureFile
}

public enum PictureStep: @unchecked Sendable {
  /// Better than the one before. `file` is what it was decoded from, to be decoded sharper.
  case picture(CGImage, file: PictureFile?, place: PicturePlace)
  case animation(PictureAnimation)
  /// From iCloud, 0 to 1.
  case progress(Double)
  /// Nothing better than a thumbnail.
  case missing(PictureMissing)
}

/// The whole picture of a photo, better and better until there is no better one. Ends by itself; whoever stops listening ends it.
public protocol ViewerPictures: Sendable {
  /// `box`, in pixels, is what it has to fill.
  func pictures(_ row: ViewerRow, box: CGSize) -> AsyncStream<PictureStep>
}

public struct PictureLoader: ViewerPictures {
  private let places: any PicturePlaces
  private let settings: @Sendable () -> ViewerSettings
  private let offline: @Sendable () -> Bool

  public init(
    _ places: any PicturePlaces, settings: @escaping @Sendable () -> ViewerSettings, offline: @escaping @Sendable () -> Bool
  ) {
    self.places = places
    self.settings = settings
    self.offline = offline
  }

  public func pictures(_ row: ViewerRow, box: CGSize) -> AsyncStream<PictureStep> {
    let (stream, out) = AsyncStream.makeStream(of: PictureStep.self)
    let settings = settings()
    let plan = PicturePlan(row, settings, offline: offline())
    let task = Task.detached(priority: .userInitiated) { [self] in
      var got = false
      for list in [plan.first, plan.otherwise] where !got {
        for place in list {
          if Task.isCancelled { break }
          if await take(place, row, box, hdr: settings.hdr, out) { got = true }
        }
      }
      if !got, !Task.isCancelled { out.yield(.missing(plan.missing)) }
      out.finish()
    }
    out.onTermination = { _ in task.cancel() }
    return stream
  }

  /// True when it gave a picture.
  private func take(
    _ place: PicturePlace, _ row: ViewerRow, _ box: CGSize, hdr: Bool, _ out: AsyncStream<PictureStep>.Continuation
  ) async
    -> Bool
  {
    let bytes: PictureBytes?
    switch place {
    case .device(let network):
      bytes = try? await places.device(row, network: network) { out.yield(.progress($0)) }
    case .preview: bytes = (try? await places.preview(row)).map { .file($0) }
    case .keptPreview: bytes = await places.keptPreview(row).map { .file($0) }
    case .original: bytes = (try? await places.original(row)).map { .file($0) }
    }
    if Task.isCancelled { return false }
    switch bytes {
    case nil: return false
    case .image(let image):
      out.yield(.picture(image, file: nil, place: place))
      return true
    case .file(let file):
      return autoreleasepool {
        // A preview has no frames.
        if row.isAnimated, place == .original || place.isDevice, let moving = file.animation(long: Self.long(file, row, box)) {
          out.yield(.animation(moving))
          return true
        }
        guard let image = file.decode(long: Self.long(file, row, box), hdr: hdr) else { return false }
        out.yield(.picture(image, file: file, place: place))
        return true
      }
    }
  }

  private static func long(_ file: PictureFile, _ row: ViewerRow, _ box: CGSize) -> Int {
    PictureFile.long(file.info?.ratio ?? row.ratio ?? 1, in: box)
  }
}

extension PicturePlace {
  var isDevice: Bool { if case .device = self { true } else { false } }
}

/// Previews kept on this device. Whoever keeps them decides how many.
public protocol PictureStore: Sendable {
  func read(_ name: String) async -> Data?
  func write(_ name: String, _ data: Data) async
}

/// The server's pictures. The address is known to nobody here: the connection has it, and its rules hold.
public struct ViewerServerPictures: Sendable {
  private let connection: ServerConnection
  private let session: Session
  private let store: (any PictureStore)?

  public init(_ connection: ServerConnection, _ session: Session, store: (any PictureStore)? = nil) {
    self.connection = connection
    self.session = session
    self.store = store
  }

  /// An edit, or a rotation, changes the thumbhash, and with it the name.
  static func name(_ id: RemoteId, _ hash: Data?) -> String {
    "preview-\(id)-" + (hash ?? Data()).base64EncodedString().replacing("/", with: "_")
  }

  static func query(_ size: String?, _ hash: Data?) -> [(String, [String])] {
    var all: [(String, [String])] = size.map { [("size", [$0])] } ?? []
    all.append(("edited", ["true"]))
    if let hash { all.append(("c", [hash.base64EncodedString()])) }
    return all
  }

  /// `isLocked`: a photo of the locked folder, which no store sees (30).
  public func preview(_ id: RemoteId, hash: Data?, isLocked: Bool = false) async throws -> PictureFile {
    if let kept = await kept(id, hash: hash, isLocked: isLocked) { return kept }
    let data = try await get(["assets", id.description, "thumbnail"], Self.query("preview", hash))
    let file = PictureFile(data)
    // What cannot be shown is not worth keeping.
    if file.info != nil, let store = Self.store(store, isLocked) { await store.write(Self.name(id, hash), data) }
    return file
  }

  public func kept(_ id: RemoteId, hash: Data?, isLocked: Bool = false) async -> PictureFile? {
    await Self.store(store, isLocked)?.read(Self.name(id, hash)).map { PictureFile($0) }
  }

  static func store(_ store: (any PictureStore)?, _ isLocked: Bool) -> (any PictureStore)? { isLocked ? nil : store }

  /// A photo of the locked folder: what the viewer opens of it is kept nowhere (30).
  public static func isLocked(_ row: ViewerRow) -> Bool { row.visibility == .locked }

  /// The row's preview, kept unless it is locked.
  public func preview(_ row: ViewerRow) async throws -> PictureFile {
    guard let id = row.ref.remote else { throw AppError.gone }
    return try await preview(id, hash: row.thumbHash, isLocked: Self.isLocked(row))
  }

  public func kept(_ row: ViewerRow) async -> PictureFile? {
    guard let id = row.ref.remote else { return nil }
    return await kept(id, hash: row.thumbHash, isLocked: Self.isLocked(row))
  }

  public func original(_ id: RemoteId) async throws -> PictureFile {
    PictureFile(try await get(["assets", id.description, "original"], Self.query(nil, nil)))
  }

  private func get(_ path: [String], _ query: [(String, [String])]) async throws -> Data {
    let answer = try await connection.media(session, path, query: query, headers: [("Accept", "image/*,*/*")])
    guard answer.code == 200 else { throw AppError.unreachable }
    return answer.body
  }
}
