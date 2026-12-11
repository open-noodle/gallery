import Foundation

/// How a photo fills the slideshow (`SlideshowLook` of the Flutter app).
public enum SlideshowLook: String, CaseIterable, Codable, Sendable { case contain, cover, blurred }

/// Which photo comes next (`SlideshowDirection`).
public enum SlideshowDirection: String, CaseIterable, Codable, Sendable { case forward, backward, shuffle }

/// What the slideshow reads of the settings (37.1), with the Flutter app's defaults (`slideshow_config.dart`).
public struct SlideshowSettings: Hashable, Sendable {
  /// Seconds a photo stays: 5 to 30 in steps of 5, as Flutter's slider offers.
  public static let steps: [Int] = [5, 10, 15, 20, 25, 30]

  public var repeats = true
  public var seconds = 5
  public var look = SlideshowLook.blurred
  public var direction = SlideshowDirection.forward

  public init() {}

  /// A number the slider never offers, from an older or damaged file, is the nearest one it does.
  public static func offered(_ seconds: Int) -> Int {
    steps.min { abs($0 - seconds) < abs($1 - seconds) } ?? 5
  }
}
