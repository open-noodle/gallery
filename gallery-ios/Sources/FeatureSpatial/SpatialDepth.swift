import Foundation
import UIMotion

/// The depth map's maths, as the web's `depth.ts` and Flutter's `depth.dart` do it, so all three draw the same scene.
/// A depth value is a byte of the server's greyscale PNG: 255 is nearest.
public enum SpatialDepth {
  /// The still plane: the mean depth of the foreground, split from the background with Otsu's threshold, as the server computes
  /// it. Keeping the subject still and moving the background behind it is the Apple look, and it puts the stretching at the
  /// subject's edges into the background, where it is least visible. 0 to 1.
  public static func subject(_ depth: [UInt8]) -> Double {
    guard !depth.isEmpty else { return 0.5 }
    var histogram = [Double](repeating: 0, count: 256)
    for v in depth { histogram[Int(v)] += 1 }
    let total = Double(depth.count)
    var sum = 0.0
    for i in 0..<256 { sum += Double(i) * histogram[i] }
    var best = 0.0, threshold = 127
    var backCount = 0.0, backSum = 0.0
    for i in 0..<256 {
      backCount += histogram[i]
      backSum += Double(i) * histogram[i]
      let foreCount = total - backCount
      if backCount == 0 || foreCount == 0 { continue }
      let gap = backSum / backCount - (sum - backSum) / foreCount
      let between = backCount * foreCount * gap * gap
      if between <= best { continue }
      best = between
      threshold = i
    }
    var count = 0.0, fore = 0.0
    for i in (threshold + 1)..<256 {
      count += histogram[i]
      fore += Double(i) * histogram[i]
    }
    return count > 0 ? fore / count / 255 : sum / total / 255
  }

  /// A separable max filter: near (bright) edges grow outwards by `radius` pixels, so the shader never takes a sliver of the
  /// subject at a background depth and smears it across the background.
  public static func dilate(_ depth: [UInt8], width: Int, height: Int, radius: Int) -> [UInt8] {
    guard radius > 0, width > 0, height > 0, depth.count == width * height else { return depth }
    var rows = [UInt8](repeating: 0, count: depth.count)
    var out = [UInt8](repeating: 0, count: depth.count)
    for y in 0..<height {
      let row = y * width
      for x in 0..<width {
        var m: UInt8 = 0
        for k in max(0, x - radius)...min(width - 1, x + radius) { m = max(m, depth[row + k]) }
        rows[row + x] = m
      }
    }
    for y in 0..<height {
      for x in 0..<width {
        var m: UInt8 = 0
        for k in max(0, y - radius)...min(height - 1, y + radius) { m = max(m, rows[k * width + x]) }
        out[y * width + x] = m
      }
    }
    return out
  }

  /// Pixels the near edges grow by before the map is drawn with.
  public static let dilation = 3
}

/// How the device is held, from the direction gravity pulls in its own axes. Relative to how it was held when the scene opened,
/// smoothed, with the web's range: -1 to 1 on each axis. Gravity gives the tilt without the drift of integrating rotation, and
/// it needs no permission.
public struct SpatialTilt: Sendable {
  /// Which way up the screen's content is, for which axes of the device are across and along the picture.
  public enum Holding: Sendable { case portrait, upsideDown, landscapeLeft, landscapeRight }

  private var base: (roll: Double, pitch: Double)?
  private var roll = 0.0, pitch = 0.0

  public init() {}

  /// Gravity as Core Motion gives it (in g, -1 on z lying face up); `holding` turns it to the picture's axes. Positive x when
  /// the picture's right edge dips, positive y when its top tips away.
  public mutating func update(gravity g: (x: Double, y: Double, z: Double), holding: Holding) -> (x: Double, y: Double) {
    // The other apps read an accelerometer, which reports the opposite of gravity.
    let (ax, ay): (Double, Double) =
      switch holding {
      case .portrait: (-g.x, -g.y)
      case .upsideDown: (g.x, g.y)
      // As `UIInterfaceOrientation` names them: in landscapeRight the device's top points left.
      case .landscapeRight: (g.y, -g.x)
      case .landscapeLeft: (-g.y, g.x)
      }
    let az = -g.z
    let r = atan2(ax, (ay * ay + az * az).squareRoot()) * 180 / .pi
    let p = atan2(az, ay) * 180 / .pi
    if base == nil {
      base = (r, p)
      roll = r
      pitch = p
    }
    roll += (r - roll) * SpatialMotion.smoothing
    pitch += (p - pitch) * SpatialMotion.smoothing
    let b = base ?? (r, p)
    func clamp(_ v: Double) -> Double { min(max(v, -1), 1) }
    return (clamp((roll - b.roll) / SpatialMotion.tiltRange), clamp((pitch - b.pitch) / SpatialMotion.tiltRange))
  }

  /// The next reading is the rest position again.
  public mutating func reset() { base = nil }
}

/// Where the scene looks from, frame by frame: after the tilt while the device moves, swaying by itself once it has been still a
/// while, on springs so it never jumps. Under reduced motion nothing of it moves (spec 5).
public struct SpatialPose: Sendable {
  private var x = SpringMotion(SpatialMotion.follow)
  private var y = SpringMotion(SpatialMotion.follow)
  private var lastTilt = (x: 0.0, y: 0.0)
  private var lastInput = 0.0
  private var now = 0.0

  public init() {}

  public var position: (x: Double, y: Double) { (x.value, y.value) }

  /// A tilt that differs from the last noticed one by more than a hand's tremor counts as input.
  public mutating func tilted(_ t: (x: Double, y: Double)) {
    if abs(t.x - lastTilt.x) > SpatialMotion.stillness || abs(t.y - lastTilt.y) > SpatialMotion.stillness {
      lastTilt = t
      lastInput = now
    }
    if now - lastInput <= SpatialMotion.idleAfter {
      x.target = t.x
      y.target = t.y
    }
  }

  /// One frame, `seconds` after the scene opened. True while something moves.
  public mutating func step(to seconds: Double, reduced: Bool) -> Bool {
    let dt = min(max(seconds - now, 0), 0.05)
    now = seconds
    if reduced {
      x.snap(to: 0)
      y.snap(to: 0)
      return false
    }
    if now - lastInput > SpatialMotion.idleAfter {
      let s = SpatialMotion.sway(now, reduced: false)
      x.target = s.x
      y.target = s.y
    }
    let a = x.step(dt), b = y.step(dt)
    return a || b
  }
}
