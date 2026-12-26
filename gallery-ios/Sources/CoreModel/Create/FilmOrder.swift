import Foundation

/// What the server is to make a film of.
public struct FilmOrder: Sendable {
  /// The largest music or title a server takes.
  public static let largestFile = 40 * 1024 * 1024

  /// In the order they are shown.
  public var photos: [RemoteId]
  public var shape: Film.Shape
  public var hold: Double
  /// Names the file. What the film shows is `titlePicture`: a PNG in its shape, with nothing behind the letters.
  public var title = ""
  public var titlePicture: Data?
  public var music: Data?
  /// Of music that is a loop. An own song plays once.
  public var loopSamples: Int?

  public init(photos: [RemoteId], shape: Film.Shape, hold: Double) { (self.photos, self.shape, self.hold) = (photos, shape, hold) }
}

/// A film the server was asked for in the last days.
public struct MadeFilm: Hashable, Sendable, Identifiable {
  public enum Stage: Hashable, Sendable {
    case making, failed
    /// It is this video of the library.
    case ready(RemoteId)
  }

  public let id: RemoteId
  public let title: String
  public let stage: Stage

  public init(id: RemoteId, title: String, stage: Stage) { (self.id, self.title, self.stage) = (id, title, stage) }
}

/// Both fail with `AppError.unsupported` on a server that makes no films.
public protocol FilmServer: Sendable {
  /// The newest first.
  func films() async throws -> [MadeFilm]
  /// Returns once the server has all it needs; the film takes minutes more.
  func make(_ order: FilmOrder) async throws -> MadeFilm
}
