import CoreModel
import Foundation

/// Where photos were taken, as far as it was synced (24). All of it is on the device: nothing about places is asked of the
/// server to show them, as in Flutter, so the places and the map's photos are there offline (4.12).
public protocol PlacesLibrary: Sendable {
  /// The viewer's own cities by name, each with its newest photo (`remote_asset.repository.dart` `getPlaces`).
  func places(of viewer: RemoteId) -> AsyncThrowingStream<[Place], any Error>
  /// Every photo the map shows that knows where it was taken, the newest first, and again after every change. `now` decides
  /// what "within days" means; it is read when the markers are.
  func markers(of viewer: RemoteId, _ options: MapOptions, now: @escaping @Sendable () -> Int64)
    -> AsyncThrowingStream<[MapMarker], any Error>
  /// Where one photo was taken; nil where nobody knows.
  func location(of asset: RemoteId) async throws -> Coordinate?
}

/// Moves photos to a place (24.4). Nothing is kept to send later (4.12).
public protocol LocationServer: Sendable {
  func setLocation(_ assets: [RemoteId], _ at: Coordinate) async throws
}

/// The server's two map styles (`/server/config`). Its map may be turned off (`/server/features`).
public struct MapStyles: Hashable, Sendable {
  public var light: URL?
  public var dark: URL?
  public var isOff: Bool

  public init(light: URL? = nil, dark: URL? = nil, isOff: Bool = false) {
    self.light = light
    self.dark = dark
    self.isOff = isOff
  }

  /// From what the server wrote. Only web addresses are taken: a style is fetched by the map, outside the session, and a file
  /// or another scheme is nothing a server should make the phone open.
  public init(light: String?, dark: String?, isOff: Bool) {
    self.init(light: Self.web(light), dark: Self.web(dark), isOff: isOff)
  }

  public func style(dark isDark: Bool) -> URL? { isDark ? dark : light }

  static func web(_ text: String?) -> URL? {
    guard let text, let url = URL(string: text.trimmingCharacters(in: .whitespaces)),
      let scheme = url.scheme?.lowercased(), scheme == "https" || scheme == "http", url.host?.isEmpty == false
    else { return nil }
    return url
  }
}
