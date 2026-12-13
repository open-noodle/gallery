/// How far the network may be used without asking what it costs.
public enum NetworkCost: CaseIterable, Sendable {
  case unmetered
  /// Mobile data, or a hotspot of it.
  case metered
  /// Could not be read.
  case unknown
}

/// Where a video of the server's is streamed from (specs/2026-11-01-data-saver-video-design.md). Read once, as it opens: another
/// network in mid-video does not swap the stream.
public enum VideoRoute: CaseIterable, Sendable {
  case original, playback, dataSaver

  /// `offered` is the server's `dataSaverVideo`; false until the features are known, so no server is asked for a route it lacks.
  /// `cost` is only read where it matters.
  public static func choose(original: Bool, dataSaver: Bool, offered: Bool, cost: () -> NetworkCost) -> VideoRoute {
    if original { return .original }
    guard dataSaver, offered else { return .playback }
    // The normal one always exists, so a network that cannot be read costs data, never playback.
    return cost() == .metered ? .dataSaver : .playback
  }

  /// Below `/api`.
  public func path(_ asset: RemoteId) -> [String] {
    let tail = switch self {
    case .original: ["original"]
    case .playback: ["video", "playback"]
    case .dataSaver: ["video", "data-saver"]
    }
    return ["assets", asset.description] + tail
  }
}
