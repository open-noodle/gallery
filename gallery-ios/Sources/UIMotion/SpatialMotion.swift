import Foundation

/// Spatial Scene's motion (38.1): Flutter's `spatial_scene_overlay.widget.dart` and `tilt.dart`, which are the web viewer's. No
/// prototype has it, so these are those apps' numbers.
public enum SpatialMotion {
  /// The scene eases after the tilt instead of jumping to it: slightly underdamped, which reads as a physical object.
  public static let follow = SpringToken(damping: 0.9, stiffness: 60)
  /// Largest shift, as a share of the image: small enough that the stretched background stays hard to notice.
  public static let amplitude = 0.03
  /// Degrees of tilt that reach the edge of the movement.
  public static let tiltRange = 20.0
  /// How much of each new reading the filter takes: the sensor jitters while the phone is held.
  public static let smoothing = 0.2
  /// Tilt smaller than this share of the movement counts as holding still: a hand never is.
  public static let stillness = 0.03
  /// Seconds without tilt before the scene sways on its own.
  public static let idleAfter = 2.5
  /// Frames a second while it moves; nothing of it needs more.
  public static let frames = 60

  /// Where the scene sways to, `seconds` into it, on each axis (-1 to 1). Never under reduced motion: it then rests.
  public static func sway(_ seconds: Double, reduced: Bool) -> (x: Double, y: Double) {
    guard !reduced else { return (0, 0) }
    return (sin(seconds * 0.55) * 0.75, sin(seconds * 0.8 + 1.2) * 0.35)
  }

  /// How far the picture is zoomed so that shifted edges never show past the frame; `focus` is the still plane, 0 to 1.
  public static func zoom(focus: Double) -> Double { 1 + 2.2 * amplitude * max(focus, 1 - focus) }
}
