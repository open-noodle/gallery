import CoreAPI
import CoreHTTP
import CoreModel
import Foundation

/// A picture or file of the server, by path and query; nil where there is none or it cannot be had.
public typealias MediaGet = @Sendable (_ path: [String], _ query: [(String, [String])]) async -> Data?

/// The calls of Spatial Scene and video moments (38), as Flutter's `spatial_scene.providers.dart` and
/// `video_moments.repository.dart` make them. Answers are decoded by hand: every field is Gallery's own and absent elsewhere.
public struct SceneCalls: SpatialSceneServer, VideoMomentsServer {
  private let caller: ApiCaller
  private let media: MediaGet

  public init(_ caller: ApiCaller, media: @escaping MediaGet) {
    self.caller = caller
    self.media = media
  }

  // MARK: Spatial Scene (38.1)

  /// The same single-photo read the web viewer and the people strip make; the timeline's bulk answers never carry the flag.
  public func facts(of photo: RemoteId) async throws -> SpatialSceneFacts {
    let a: WireSceneAsset = try await caller.fetch(ApiRequest(method: "GET", path: ["assets", photo.description]))
    return SpatialSceneFacts(offered: a.spatialScene == true, depthMapMadeAt: a.spatialSceneDepthMapCreatedAt)
  }

  /// `c` is the photo's thumbhash and `v` the map's time, as the web and Flutter key it: the server lets caches keep it a day.
  public func depthMap(of photo: RemoteId, thumbHash: Data?, version: String?) async -> Data? {
    var query: [(String, [String])] = []
    if let thumbHash { query.append(("c", [thumbHash.base64EncodedString()])) }
    if let version { query.append(("v", [version])) }
    return await media(["assets", photo.description, "depth"], query)
  }

  // MARK: video moments (38.2)

  public func faces(in video: RemoteId) async throws -> [VideoFace] {
    let all: [Tolerant<WireFace>] = try await caller.fetch(ApiRequest(method: "GET", path: ["faces"], query: [("id", [video.description])]))
    return all.compactMap { $0.value?.face }
  }

  public func moments(of face: RemoteId) async throws -> [VideoMoment]? {
    do {
      let answer: WireSightings = try await caller.fetch(ApiRequest(method: "GET", path: ["faces", face.description, "sightings"]))
      return answer.sightings.compactMap { $0.value?.moment(of: face) }
    } catch AppError.unsupported {
      // "Cannot GET": a server from before the route.
      return nil
    }
  }

  public func crop(of face: RemoteId, at time: Double) async -> Data? {
    await media(["faces", face.description, "sightings", "thumbnail"], [("time", [Self.time(time)])])
  }

  /// As the server listed it, so that its lookup within a millisecond finds it.
  static func time(_ seconds: Double) -> String {
    let text = String(seconds)
    return text.hasSuffix(".0") ? String(text.dropLast(2)) : text
  }
}

/// Pictures and files of the server, through the connection's media path (redirects to S3 for GET only, 4.6).
public struct ServerSceneMedia: Sendable {
  private let connection: ServerConnection
  private let session: Session

  public init(_ connection: ServerConnection, _ session: Session) {
    self.connection = connection
    self.session = session
  }

  public var get: MediaGet {
    let connection = connection, session = session
    return { path, query in
      guard let answer = try? await connection.media(session, path, query: query, headers: [("Accept", "image/*")]), answer.code == 200
      else { return nil }
      return answer.body
    }
  }
}

// MARK: what the server says, as far as it is needed

struct WireSceneAsset: Decodable {
  var spatialScene: Bool?
  var spatialSceneDepthMapCreatedAt: String?

  enum CodingKeys: CodingKey { case spatialScene, spatialSceneDepthMapCreatedAt }

  init(from decoder: any Decoder) throws {
    let c = try decoder.container(keyedBy: CodingKeys.self)
    spatialScene = try? c.decodeIfPresent(Bool.self, forKey: .spatialScene)
    spatialSceneDepthMapCreatedAt = (try? c.decodeIfPresent(String.self, forKey: .spatialSceneDepthMapCreatedAt))
      .flatMap { $0 }.map { String($0.prefix(64)) }
  }
}

struct WireFace: Decodable {
  var id: String
  var person: WireFacePerson?

  enum CodingKeys: CodingKey { case id, person }

  init(from decoder: any Decoder) throws {
    let c = try decoder.container(keyedBy: CodingKeys.self)
    id = try c.decode(String.self, forKey: .id)
    person = try? c.decodeIfPresent(WireFacePerson.self, forKey: .person)
  }

  var face: VideoFace? {
    RemoteId(id).map { VideoFace(id: $0, person: person.flatMap { RemoteId($0.id) }, personName: person?.name ?? "") }
  }
}

struct WireFacePerson: Decodable {
  var id: String
  var name: String?
}

struct WireSightings: Decodable {
  var sightings: [Tolerant<WireSighting>] = []

  enum CodingKeys: CodingKey { case sightings }

  init(from decoder: any Decoder) throws {
    let c = try decoder.container(keyedBy: CodingKeys.self)
    sightings = (try? c.decodeIfPresent([Tolerant<WireSighting>].self, forKey: .sightings)) ?? []
  }
}

struct WireSighting: Decodable {
  var time: Double
  var score: Double?
  var isBest: Bool?
  var box: WireBox

  struct WireBox: Decodable {
    var x1: Double, y1: Double, x2: Double, y2: Double
  }

  func moment(of face: RemoteId) -> VideoMoment? {
    guard time.isFinite, time >= 0 else { return nil }
    func part(_ v: Double) -> Double { v.isFinite ? min(max(v, 0), 1) : 0 }
    let b = MomentBox(x1: part(box.x1), y1: part(box.y1), x2: part(box.x2), y2: part(box.y2))
    guard b.x2 > b.x1, b.y2 > b.y1 else { return nil }
    return VideoMoment(face: face, time: time, score: score.flatMap { $0.isFinite ? $0 : nil } ?? 0, isBest: isBest ?? false, box: b)
  }
}
