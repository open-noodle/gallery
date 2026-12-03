import Foundation

/// The slideshow's times and sizes (37.1): the Flutter app's, which has no prototype of its own.
public enum SlideshowMotion {
  /// The outgoing photo fades over the next one (`Durations.extralong2`).
  public static let crossfade = 0.8
  /// Under reduced motion: a short fade, nothing that moves (spec 5, Android D12).
  public static let reducedCrossfade = Motion.quick
  /// The slow zoom of a whole slide, as a share of the photo (`_kenBurnsZoomMultiplier`).
  public static let zoom = 0.1
  /// The bar comes and goes (`Durations.short2`, a little longer to be seen on a television's mirror).
  public static let controls = Motion.quick

  /// How large a photo is drawn `progress` (0 to 1) through its time. Every other slide zooms out instead, so two never
  /// jump between sizes. None under reduced motion.
  public static func scale(progress: Double, zoomsOut: Bool, reduced: Bool) -> Double {
    guard !reduced else { return 1 }
    let p = min(max(progress, 0), 1)
    return 1 + zoom * (zoomsOut ? 1 - p : p)
  }

  /// How long the outgoing photo takes to leave.
  public static func fade(reduced: Bool) -> Double { reduced ? reducedCrossfade : crossfade }
}
