import CoreModel
import Foundation

// Spatial Scene and video moments (38), Gallery's own: specs/2026-10-29-spatial-scene-design.md and
// specs/2026-10-31-video-face-frames-design.md, "Phase 3". Nothing of either is synced; both are asked when a photo is shown.

/// What `GET /assets/{id}` says of a photo's Spatial Scene.
public struct SpatialSceneFacts: Hashable, Sendable {
  /// The server offers it on this photo: it has a depth map, and the admin's offer mode or a choice made for the photo allows it.
  public var offered: Bool
  /// When its depth map was made, as the server wrote it. A map made again (on the web, another model) has another one, and with
  /// it another address, so no cache on the way serves the old map.
  public var depthMapMadeAt: String?

  public init(offered: Bool, depthMapMadeAt: String? = nil) {
    self.offered = offered
    self.depthMapMadeAt = depthMapMadeAt
  }

  public static let none = SpatialSceneFacts(offered: false)
}

/// The server's side of Spatial Scene (38.1). Only ids and versions go out: nothing the device measures.
public protocol SpatialSceneServer: Sendable {
  func facts(of photo: RemoteId) async throws -> SpatialSceneFacts
  /// The depth map's PNG, keyed by the photo's thumbhash and the map's version; nil where there is none.
  func depthMap(of photo: RemoteId, thumbHash: Data?, version: String?) async -> Data?
}

/// One face the server found in a video, and whose it is.
public struct VideoFace: Hashable, Sendable {
  public let id: RemoteId
  /// Nil for a face nobody was named on.
  public let person: RemoteId?
  public let personName: String

  public init(id: RemoteId, person: RemoteId?, personName: String = "") {
    self.id = id
    self.person = person
    self.personName = personName
  }
}

/// Where a face was at one moment, as fractions of the frame (0 to 1).
public struct MomentBox: Hashable, Sendable {
  public let x1: Double, y1: Double, x2: Double, y2: Double

  public init(x1: Double, y1: Double, x2: Double, y2: Double) {
    self.x1 = x1
    self.y1 = y1
    self.x2 = x2
    self.y2 = y2
  }
}

/// One moment a face was seen: `time` in seconds of the player's timeline, as the server lists it (a trim already applied).
public struct VideoMoment: Hashable, Sendable, Identifiable {
  public let face: RemoteId
  public let time: Double
  public let score: Double
  public let isBest: Bool
  public let box: MomentBox

  public init(face: RemoteId, time: Double, score: Double, isBest: Bool, box: MomentBox) {
    self.face = face
    self.time = time
    self.score = score
    self.isBest = isBest
    self.box = box
  }

  /// Two faces of one person can be seen at the same time.
  public var id: String { "\(face):\(time)" }
}

/// The server's side of video moments (38.2).
public protocol VideoMomentsServer: Sendable {
  func faces(in video: RemoteId) async throws -> [VideoFace]
  /// Nil from a server without the route (an older Gallery, stock Immich): no moment is offered there.
  func moments(of face: RemoteId) async throws -> [VideoMoment]?
  /// The crop of one moment; the server finds it by the time it listed it at.
  func crop(of face: RemoteId, at time: Double) async -> Data?
}
