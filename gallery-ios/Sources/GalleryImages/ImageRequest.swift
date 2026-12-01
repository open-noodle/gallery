import CoreAPI
import CoreModel
import Foundation

/// A photo, or the poster of a video. `version` is its content's: with the row it names one picture, wherever its bytes come from.
public struct PhotoPicture: Hashable, Sendable {
  public let ref: AssetRef
  public let version: Int64
  public var thumbHash: [UInt8]?
  public var isVideo = false
  public var isEdited = false
  /// Kept nowhere: not on the disk, and not in memory past the screen that shows it.
  public var isLocked = false
  public var deviceVersion: Int64?
  /// The device file's bytes are only in iCloud, as last seen.
  public var inCloud = false

  public init(_ facts: PhotoFacts) {
    ref = facts.ref
    version = facts.contentVersion
    thumbHash = facts.thumbHash
    isVideo = facts.kind == .video
    isEdited = facts.isEdited
    isLocked = facts.isLocked
    deviceVersion = facts.deviceVersion
    inCloud = facts.inCloud
  }

  // The ref alone is equal across an upload; the picture is the same then, but comes from elsewhere.
  public static func == (a: PhotoPicture, b: PhotoPicture) -> Bool {
    a.ref == b.ref && a.version == b.version && a.ref.remote == b.ref.remote && a.ref.device == b.ref.device
      && a.isEdited == b.isEdited && a.isLocked == b.isLocked && a.inCloud == b.inCloud
  }

  public func hash(into hasher: inout Hasher) {
    hasher.combine(ref)
    hasher.combine(version)
  }
}

/// What a picture is of. Screens name it and never an address.
public enum ImageSubject: Hashable, Sendable {
  case photo(PhotoPicture)
  /// The face of a person. Those of a space have an endpoint of their own, which asks for membership; on the owner's they do not
  /// exist. `updatedAt` changes with the picture.
  case face(RemoteId, space: RemoteId? = nil, updatedAt: Int64? = nil)
}

public enum ImagePurpose: Hashable, Sendable {
  /// A cell among many: the middle of it, square.
  case cell
  /// Among others, uncropped: a card.
  case card
  /// As large as the screen.
  case preview
  /// Every pixel.
  case original
}

/// `side` is the shorter side in pixels of what is drawn, and what a decoded picture has at least, if it has that many. `space` is
/// where the photo is seen, for an endpoint that will want to know.
public struct ImageRequest: Hashable, Sendable {
  public let subject: ImageSubject
  public let purpose: ImagePurpose
  public let side: Int
  public let space: RemoteId?

  public init(_ subject: ImageSubject, _ purpose: ImagePurpose, side: Int, space: RemoteId? = nil) {
    self.subject = subject
    self.purpose = purpose
    self.side = side
    self.space = space
  }

  public init(_ facts: PhotoFacts, _ purpose: ImagePurpose, side: Int, space: RemoteId? = nil) {
    self.init(.photo(PhotoPicture(facts)), purpose, side: side, space: space)
  }

  var isSquare: Bool { purpose == .cell }
  /// Photos that are only in iCloud are fetched from there for what the user opened, never for a grid.
  var mayUseCloud: Bool { purpose == .preview || purpose == .original }
}

public struct DevicePicture: Hashable, Sendable {
  public let key: DeviceKey
  public let isVideo: Bool
  public let version: Int64?
}

/// `cacheKey` is nil for what is kept nowhere.
public struct ServerPicture: Hashable, Sendable {
  public enum Size: String, Hashable, Sendable { case thumbnail, preview, original }

  public let path: [String]
  public let query: [String: String]
  public let size: Size
  public let cacheKey: String?
}

/// Where the bytes of a picture may be.
public enum ImageLocation: Hashable, Sendable {
  case device(DevicePicture)
  case server(ServerPicture)

  var server: ServerPicture? { if case let .server(picture) = self { picture } else { nil } }
}

/// Where to look, in order.
///
/// The device's copy comes first, unless the server's version is an edited one (the copy is not), the user prefers remote pictures,
/// or its bytes are in iCloud and more than a small picture is wanted. Then it is still better than nothing, except for an edited
/// photo, where it would be another picture.
public func locations(_ request: ImageRequest, preferRemote: Bool) -> [ImageLocation] {
  switch request.subject {
  case let .face(person, space, updatedAt): return [.server(facePicture(person, space, updatedAt))]
  case let .photo(photo):
    let device = photo.ref.device.map {
      ImageLocation.device(DevicePicture(key: $0, isVideo: photo.isVideo, version: photo.deviceVersion))
    }
    let server = photo.ref.remote.map { ImageLocation.server(serverPicture($0, photo, serverSize(request, photo))) }
    guard let server else { return [device].compactMap { $0 } }
    guard let device, !photo.isEdited else { return [server] }
    let isFar = photo.inCloud && (request.mayUseCloud || request.side > thumbnailReaches)
    return preferRemote || isFar ? [server, device] : [device, server]
  }
}

/// What else of the photo may lie in the cache when the server cannot be asked.
func otherSizes(_ photo: PhotoPicture, _ size: ServerPicture.Size) -> [ServerPicture] {
  guard let remote = photo.ref.remote else { return [] }
  let order: [ServerPicture.Size] = size == .thumbnail ? [.preview] : [.preview, .thumbnail]
  return order.filter { $0 != size }.map { serverPicture(remote, photo, $0) }
}

/// The server's thumbnail has 250 pixels on its shorter side; drawn larger than this it is visibly soft.
let thumbnailReaches = 375

private func serverSize(_ request: ImageRequest, _ photo: PhotoPicture) -> ServerPicture.Size {
  switch request.purpose {
  case .cell, .card: request.side <= thumbnailReaches ? .thumbnail : .preview
  case .preview: .preview
  // The original of a video is no picture.
  case .original: photo.isVideo ? .preview : .original
  }
}

private func serverPicture(_ id: RemoteId, _ photo: PhotoPicture, _ size: ServerPicture.Size) -> ServerPicture {
  var query = ["edited": "true"]
  let hash = photo.thumbHash.map { Data($0).base64EncodedString() }
  let isKept = !photo.isLocked && size != .original
  let key = isKept ? "\(id) \(size.rawValue) \(hash ?? "") \(photo.isEdited)" : nil
  guard size != .original else { return ServerPicture(path: ["assets", "\(id)", "original"], query: query, size: size, cacheKey: key) }
  query["size"] = size.rawValue
  // The hash is the version, for whatever caches on the way.
  query["c"] = hash
  return ServerPicture(path: ["assets", "\(id)", "thumbnail"], query: query, size: size, cacheKey: key)
}

private func facePicture(_ person: RemoteId, _ space: RemoteId?, _ updatedAt: Int64?) -> ServerPicture {
  let path = space.map { ["shared-spaces", "\($0)", "people", "\(person)", "thumbnail"] } ?? ["people", "\(person)", "thumbnail"]
  let key = "face \(space.map { "\($0)" } ?? "mine") \(person) \(updatedAt.map { "\($0)" } ?? "")"
  return ServerPicture(path: path, query: updatedAt.map { ["c": "\($0)"] } ?? [:], size: .thumbnail, cacheKey: key)
}
