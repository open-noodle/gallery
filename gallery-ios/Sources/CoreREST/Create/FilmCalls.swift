import CoreAPI
import CoreHTTP
import CoreModel
import Foundation

/// `GET` and `POST /films`, read by hand: one film this version cannot read does not take the others with it.
public struct FilmCalls: FilmServer {
  private let caller: ApiCaller

  public init(_ caller: ApiCaller) { self.caller = caller }

  public func films() async throws -> [MadeFilm] {
    guard let list = parsedJSON(try await send(ApiRequest(method: "GET", path: ["films"]))) as? [Any] else { throw AppError.bug(NoAnswer()) }
    return list.compactMap(Self.film)
  }

  public func make(_ order: FilmOrder) async throws -> MadeFilm {
    let boundary = "gallery-\(UUID().uuidString)"
    let request = ApiRequest(
      method: "POST", path: ["films"], body: Self.form(order, boundary), contentType: "multipart/form-data; boundary=\(boundary)")
    guard let film = Self.film(parsedJSON(try await send(request))) else { throw AppError.bug(NoAnswer()) }
    return film
  }

  private func send(_ request: ApiRequest) async throws -> Data {
    do {
      return try await caller.transport.execute(request)
    } catch AppError.gone {
      // Stock Immich, and a Gallery from before films.
      throw AppError.unsupported
    }
  }

  static func form(_ order: FilmOrder, _ boundary: String) -> Data {
    var form = Data()
    func part(_ name: String, _ more: String, _ value: Data) {
      form += Data("--\(boundary)\r\nContent-Disposition: form-data; name=\"\(name)\"\(more)\r\n\r\n".utf8)
      form += value
      form += Data("\r\n".utf8)
    }
    func text(_ name: String, _ value: String) { part(name, "", Data(value.utf8)) }
    // A form has no arrays, so the photos are the text of one.
    text("assetIds", "[\(order.photos.map { "\"\($0)\"" }.joined(separator: ","))]")
    text("shape", order.shape.rawValue)
    text("hold", "\(order.hold)")
    if !order.clips.isEmpty {
      let clips = order.clips.map { "{\"assetId\":\"\($0.video)\",\"start\":\($0.start),\"holds\":\($0.holds)}" }
      text("clips", "[\(clips.joined(separator: ","))]")
      text("clipSound", "\(order.clipSound)")
    }
    if !order.title.isEmpty { text("title", order.title) }
    if let music = order.music {
      if let samples = order.loopSamples { text("loopSamples", "\(samples)") }
      part("music", "; filename=\"music\"\r\nContent-Type: application/octet-stream", music)
    }
    if let picture = order.titlePicture { part("titlePicture", "; filename=\"title.png\"\r\nContent-Type: image/png", picture) }
    return form + Data("--\(boundary)--\r\n".utf8)
  }

  struct NoAnswer: Error {}

  /// Nil for one whose video was deleted since.
  private static func film(_ value: Any?) -> MadeFilm? {
    guard let json = value as? [String: Any], let id = MemoryCalls.id(json["id"]) else { return nil }
    let stage: MadeFilm.Stage
    switch json["status"] as? String {
    case "making": stage = .making
    case "failed": stage = .failed
    case "ready":
      guard let video = MemoryCalls.id(json["assetId"]) else { return nil }
      stage = .ready(video)
    default: return nil
    }
    return MadeFilm(id: id, title: ServerText.line(json["title"] as? String), stage: stage)
  }
}
