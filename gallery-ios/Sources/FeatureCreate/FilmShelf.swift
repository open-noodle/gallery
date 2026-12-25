import CoreModel
import Foundation
import Observation

/// The films the server was asked for in the last days, and how far they are.
@MainActor @Observable
public final class FilmShelf {
  /// The newest first.
  public private(set) var films: [MadeFilm] = []
  /// Films are offered only once a server has answered for them.
  public private(set) var isSupported = false
  @ObservationIgnored private let server: any FilmServer
  @ObservationIgnored private let videos: @MainActor () -> Bool
  /// A film is ready: a video of the library that this device does not have yet.
  @ObservationIgnored private let arrived: @MainActor () -> Void
  /// Films made here so far. An answer from before the last of them does not have it.
  @ObservationIgnored private var orders = 0

  /// `videos`: whether the server takes them as well.
  public init(_ server: any FilmServer, arrived: @escaping @MainActor () -> Void = {}, videos: @escaping @MainActor () -> Bool = { false }) {
    self.server = server
    self.videos = videos
    self.arrived = arrived
  }

  public var takesVideos: Bool { videos() }
  public var isMaking: Bool { films.contains { $0.stage == .making } }

  /// What is known stays when there is no answer.
  public func load() async {
    let before = orders
    do {
      let now = try await server.films()
      isSupported = true
      guard before == orders else { return }
      let waited = Set(films.filter { $0.stage == .making }.map(\.id))
      if now != films { films = now }
      if now.contains(where: { waited.contains($0.id) && $0.stage != .making && $0.stage != .failed }) { arrived() }
    } catch AppError.unsupported {
      (isSupported, films) = (false, [])
    } catch {}
  }

  /// Until none is being made, or it is cancelled.
  public func follow(every pause: Duration = .seconds(3)) async {
    await load()
    while isMaking {
      do { try await Task.sleep(for: pause) } catch { return }
      await load()
    }
  }

  func make(_ order: FilmOrder) async throws -> MadeFilm {
    let film = try await server.make(order)
    orders += 1
    films.insert(film, at: 0)
    return film
  }
}
