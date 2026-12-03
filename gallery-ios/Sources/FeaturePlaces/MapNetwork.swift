#if canImport(MapLibre)
import Foundation
import MapLibre

/// How MapLibre fetches the style, its tiles, fonts and sprites: from whatever hosts the server's style names, so with nothing
/// of the session's (4.6). No cookies kept or sent, no stored credentials, and only web addresses: the account's token, headers
/// and certificate are none of the tile host's business, and no host learns more than which tiles were asked for.
/// MapLibre makes its own session from this; the app makes none here.
enum MapNetwork {
  @MainActor private static var isPrepared = false

  @MainActor static func prepare() {
    guard !isPrepared else { return }
    isPrepared = true
    let config = URLSessionConfiguration.ephemeral
    config.httpCookieStorage = nil
    config.httpShouldSetCookies = false
    config.httpCookieAcceptPolicy = .never
    config.urlCredentialStorage = nil
    config.timeoutIntervalForRequest = 20
    MLNNetworkConfiguration.sharedManager.sessionConfiguration = config
    MLNNetworkConfiguration.sharedManager.delegate = Gate.shared
  }

  /// Every request MapLibre sends, before it goes.
  final class Gate: NSObject, MLNNetworkConfigurationDelegate, @unchecked Sendable {
    static let shared = Gate()

    func willSend(_ request: NSMutableURLRequest) -> NSMutableURLRequest {
      Self.clean(request)
      return request
    }

    /// Plain web requests only, without anything that could say who asks.
    static func clean(_ request: NSMutableURLRequest) {
      let scheme = request.url?.scheme?.lowercased()
      if scheme != "https" && scheme != "http" { request.url = URL(string: "about:blank") }
      for field in ["Authorization", "Cookie", "x-immich-user-token", "x-immich-session-token", "x-gallery-app"] {
        request.setValue(nil, forHTTPHeaderField: field)
      }
      request.httpShouldHandleCookies = false
    }
  }
}
#endif
