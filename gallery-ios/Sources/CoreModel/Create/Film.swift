import Foundation

/// A film of photos, as its preview shows it: the same as the web's (`web/src/lib/gallery/create/film.ts`) and the Android
/// app's, which all replay `gallery-android/fixtures/film`. The server makes the video itself
/// (`server/src/gallery/utils/film.ts`). Design: `specs/2026-12-25-films-design.md`.
public struct Film: Hashable, Sendable {
  public static let minPhotos = 3
  public static let maxPhotos = 30
  static let fade = 0.4
  static let zoom = 0.08
  private static let mostHidden = 1.0 / 3
  private static let titleStart = 0.2, titleFade = 0.5, shortestTitle = 2.5
  private static let end = 0.8

  public enum Shape: String, CaseIterable, Sendable {
    case landscape, square, portrait

    public var size: Collage.Size {
      switch self {
      case .landscape: .init(1920, 1080)
      case .square: .init(1080, 1080)
      case .portrait: .init(1080, 1920)
      }
    }

    /// The shape most of the photos have.
    public static func suggested(for photos: [Collage.Size]) -> Shape {
      Double(photos.filter { $0.height > $0.width }.count) > Double(photos.count) / 2 ? .portrait : .landscape
    }
  }

  /// How long a photo stays, about: with music it is made to end on the beat.
  public enum Pace: String, CaseIterable, Sendable {
    case quick, easy, slow

    var seconds: Double {
      switch self {
      case .quick: 2
      case .easy: 3
      case .slow: 5
      }
    }

    /// Nobody knows the beat of an own song, so there the pace is used as it is.
    public func hold(to beat: Beat?) -> Double {
      ((beat?.fitting(0, seconds) ?? seconds) * 10_000).rounded() / 10_000
    }
  }

  /// The beat of a loop. Photos change after `beats` of them.
  public struct Beat: Hashable, Sendable {
    static let rate = 44_100.0
    let bpm: Double
    let beats, samples: Int

    public init(bpm: Double, beats: Int, samples: Int) { (self.bpm, self.beats, self.samples) = (bpm, beats, samples) }

    /// How long something stays that begins `position` seconds into the loop, so that it ends on a beat and near `wanted`.
    public func fitting(_ position: Double, _ wanted: Double) -> Double {
      // Not 60 / bpm: a loop is a whole number of samples, so its beats are a hair off.
      let seconds = Double(samples) / Self.rate, step = seconds / (seconds * bpm / 60).rounded() * Double(beats)
      return ((position + wanted) / step).rounded() * step - position
    }
  }

  /// Photos in it, and the seconds each stays.
  public let count: Int
  public let hold: Double

  public init(count: Int, hold: Double) { (self.count, self.hold) = (count, hold) }

  public var length: Double { Double(count) * hold }

  /// Whether a photo fills the frame, or is shown whole over a blurred copy of itself.
  public static func fills(_ frame: Collage.Size, with photo: Collage.Size) -> Bool {
    let a = photo.width / photo.height, b = frame.width / frame.height
    return 1 - min(a, b) / max(a, b) <= mostHidden
  }

  public struct Shot: Hashable, Sendable {
    public let index: Int
    public let zoom, opacity: Double
  }

  /// The photos to see at `time`, the lower one first: two in a cross-fade, otherwise one.
  public func shots(at time: Double) -> [Shot] {
    let last = min(count - 1, Int(((time + Self.fade / 2) / hold).rounded(.down))), top = shot(last, time)
    return last > 0 && top.opacity < 1 ? [shot(last - 1, time), top] : [top]
  }

  private func shot(_ index: Int, _ time: Double) -> Shot {
    let start = index == 0 ? 0 : Double(index) * hold - Self.fade / 2
    let end = min(Double(index + 1) * hold + Self.fade / 2, length), part = Self.share((time - start) / (end - start))
    // In and out by turns, so two photos in a row do not move the same way.
    return Shot(
      index: index, zoom: 1 + Self.zoom * (index.isMultiple(of: 2) ? part : 1 - part),
      opacity: index == 0 ? 1 : Self.share((time - start) / Self.fade)
    )
  }

  /// How much of the title there is at `time`.
  public func title(at time: Double) -> Double {
    let end = min(max(hold, Self.shortestTitle), length)
    return min(Self.share((time - Self.titleStart) / Self.titleFade), Self.share((end - time) / Self.titleFade))
  }

  /// The film ends in black.
  public func light(at time: Double) -> Double { Self.share((length - time) / Self.end) }

  private static func share(_ value: Double) -> Double { min(1, max(0, value)) }

  /// Breaks a title into lines. Text without spaces, like Chinese, breaks between any two signs.
  public static func lines(of text: String, width: Double, measure: (String) -> Double) -> [String] {
    var lines: [String] = [], line = ""
    func trimmed(_ text: String) -> String { text.trimmingCharacters(in: .whitespacesAndNewlines) }
    let text = trimmed(text), signs = "\\p{Script=Han}\\p{Script=Hiragana}\\p{Script=Katakana}"
    guard let parts = try? NSRegularExpression(pattern: "[\(signs)]|[^\\s\(signs)]+|\\s+") else { return [text] }
    for match in parts.matches(in: text, range: NSRange(text.startIndex..., in: text)) {
      guard let range = Range(match.range, in: text) else { continue }
      if !line.isEmpty, measure(trimmed(line + text[range])) > width {
        lines.append(trimmed(line))
        line = ""
      }
      line += text[range]
    }
    return trimmed(line).isEmpty ? lines : lines + [trimmed(line)]
  }
}
