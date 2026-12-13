/// The part of a video that is kept (Gallery's `asset_video_trim`, `PUT/DELETE /assets/{id}/trim`), in seconds of the
/// original. Not one of Immich's edits; the original file is never changed.
public struct TrimRange: Hashable, Sendable {
  /// Of the untrimmed video.
  public let duration: Double
  public private(set) var start: Double
  public private(set) var end: Double

  /// The server refuses shorter videos (`GalleryAssetService.setTrim`).
  public static let shortestVideo = 2.0
  /// The web editor keeps at least a second between the handles (`trim-manager.svelte.ts`).
  public static let shortestKept = 1.0

  public init(duration: Double, start: Double = 0, end: Double? = nil) {
    self.duration = max(duration, 0)
    self.start = 0
    self.end = self.duration
    setEnd(end ?? self.duration)
    setStart(start)
  }

  public static func canTrim(durationSeconds: Double) -> Bool { durationSeconds >= shortestVideo }

  /// The whole video is kept, which is no trim at all.
  public var isWhole: Bool { start <= 0.0005 && end >= duration - 0.0005 }
  public var kept: Double { end - start }

  public mutating func setStart(_ t: Double) {
    guard t.isFinite else { return }
    start = min(max(t, 0), max(end - Self.shortestKept, 0))
  }

  public mutating func setEnd(_ t: Double) {
    guard t.isFinite else { return }
    end = max(min(t, duration), min(start + Self.shortestKept, duration))
  }

  public mutating func reset() {
    start = 0
    end = duration
  }

  /// `m:ss.s`, as the web shows it; digits as the locale writes them are the screen's business.
  public static func clock(_ seconds: Double) -> (minutes: Int, seconds: Double) {
    let s = max(seconds, 0)
    let tenths = (s * 10).rounded()
    return (Int(tenths / 600), tenths.truncatingRemainder(dividingBy: 600) / 10)
  }
}
