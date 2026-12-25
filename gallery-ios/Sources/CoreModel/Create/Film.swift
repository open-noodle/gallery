import Foundation

/// A film of photos and videos, as its preview shows it: the same as the web's (`web/src/lib/gallery/create/film.ts`) and the Android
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
  /// The most turns a video is shown for.
  static let mostClipHolds = 8
  /// Seconds. Photos alone never get there.
  public static let longest = 240.0
  /// About how long a video is shown, unless someone chooses.
  private static let clipSeconds = 6.0
  private static let musicUnderClip = 0.3, duck = 0.5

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

  /// For how many times `hold` seconds each photo stays: one, and a video for several.
  public let holds: [Int]
  public let hold: Double
  /// The middle of the cross-fade to each photo.
  let starts: [Double]
  public let length: Double

  public init(holds: [Int], hold: Double) {
    (self.holds, self.hold) = (holds, hold)
    var starts: [Double] = [], end = 0.0
    for count in holds {
      starts.append(end)
      end += Double(count) * hold
    }
    (self.starts, length) = (starts, end)
  }

  /// Of photos alone.
  public init(count: Int, hold: Double) { self.init(holds: Array(repeating: 1, count: count), hold: hold) }

  /// Whether a photo fills the frame, or is shown whole over a blurred copy of itself.
  public static func fills(_ frame: Collage.Size, with photo: Collage.Size) -> Bool {
    let a = photo.width / photo.height, b = frame.width / frame.height
    return 1 - min(a, b) / max(a, b) <= mostHidden
  }

  public struct Shot: Hashable, Sendable {
    public let index: Int
    public let zoom, opacity: Double
    /// Seconds since it could first be seen.
    public let at: Double
  }

  /// The photos to see at `time`, the lower one first: two in a cross-fade, otherwise one.
  public func shots(at time: Double) -> [Shot] {
    let last = starts.lastIndex { time >= $0 - Self.fade / 2 } ?? 0, top = shot(last, time)
    return last > 0 && top.opacity < 1 ? [shot(last - 1, time), top] : [top]
  }

  /// When a photo is seen, with its cross-fades.
  private func seen(_ index: Int) -> (start: Double, end: Double) {
    let middle = starts[index]
    return (index == 0 ? 0 : middle - Self.fade / 2, min(middle + Double(holds[index]) * hold + Self.fade / 2, length))
  }

  private func shot(_ index: Int, _ time: Double) -> Shot {
    let (start, end) = seen(index), part = Self.share((time - start) / (end - start))
    // In and out by turns, so two photos in a row do not move the same way.
    return Shot(
      index: index, zoom: 1 + Self.zoom * (index.isMultiple(of: 2) ? part : 1 - part),
      opacity: index == 0 ? 1 : Self.share((time - start) / Self.fade), at: max(0, time - start)
    )
  }

  /// When a photo is first seen.
  public func start(of index: Int) -> Double { seen(index).start }

  /// When only this photo is seen: after its cross-fade.
  public func clear(_ index: Int) -> Double { index == 0 ? 0 : starts[index] + Self.fade / 2 }

  /// How loud the music is at `time`: quieter while one of the `heard` videos plays.
  public func music(at time: Double, heard: [Int]) -> Double {
    let most = heard.reduce(0.0) { most, index in
      let (start, end) = seen(index)
      return max(most, min((time - start + Self.duck) / Self.duck, (end + Self.duck - time) / Self.duck))
    }
    return 1 - (1 - Self.musicUnderClip) * min(1, most)
  }

  /// What was chosen for a video.
  public struct ClipChoice: Hashable, Sendable {
    public var start: Double?
    public var holds: Int?

    public init(start: Double? = nil, holds: Int? = nil) { (self.start, self.holds) = (start, holds) }
  }

  /// The part of a video that is shown: where it begins, for how many turns, and how much later it could begin.
  public struct Clip: Hashable, Sendable {
    public let start: Double
    public let holds: Int
    public let room: Double

    /// A slower or a quicker film changes what fits, not what was chosen.
    public init(_ choice: ClipChoice = .init(), seconds: Double, hold: Double) {
      holds = min(Self.most(seconds, hold), choice.holds ?? max(1, Int((clipSeconds / hold).rounded())))
      room = max(0, seconds - Double(holds) * hold)
      start = min(choice.start ?? 0, room)
    }

    /// The most turns a video of so many seconds can fill. One that is too short stands still at its end.
    public static func most(_ seconds: Double, _ hold: Double) -> Int {
      min(mostClipHolds, max(1, Int((seconds / hold + 0.05).rounded(.down))))
    }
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
