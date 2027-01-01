import Foundation

/// The light on the subject of a portrait, with the server's names.
public enum PortraitLight: String, CaseIterable, Hashable, Sendable {
  case natural, studio, contour, stage, stageMono, highKey
}

/// Blur and light by how near things are: the Portrait tab. Part of the adjustment (`ImageAdjust.portrait`).
public struct Portrait: Hashable, Sendable {
  /// How much is blurred by its distance from the focus, 0 to 100.
  public var blur: Double { didSet { blur = ImageAdjust.clamp(blur, 0...100) } }
  /// Darkens (-100) or lightens (100) what is behind the focus.
  public var backdrop: Double { didSet { backdrop = ImageAdjust.clamp(backdrop, -100...100) } }
  /// The depth that stays sharp, 0 (far) to 100 (near).
  public var focus: Double { didSet { focus = ImageAdjust.clamp(focus, 0...100) } }
  public var light: PortraitLight
  public var lightStrength: Double { didSet { lightStrength = ImageAdjust.clamp(lightStrength, 0...100) } }
  /// Where the lit face is on the photo as it was taken, and how tall, in parts of its sides.
  public var lightX: Double { didSet { lightX = ImageAdjust.clamp(lightX, 0...1) } }
  public var lightY: Double { didSet { lightY = ImageAdjust.clamp(lightY, 0...1) } }
  public var lightSize: Double { didSet { lightSize = ImageAdjust.clamp(lightSize, 0...1) } }

  public init(
    blur: Double = 0, backdrop: Double = 0, focus: Double = 0, light: PortraitLight = .natural, lightStrength: Double = 0,
    lightX: Double = 0.5, lightY: Double = 0.5, lightSize: Double = 0.25
  ) {
    self.blur = ImageAdjust.clamp(blur, 0...100)
    self.backdrop = ImageAdjust.clamp(backdrop, -100...100)
    self.focus = ImageAdjust.clamp(focus, 0...100)
    self.light = light
    self.lightStrength = ImageAdjust.clamp(lightStrength, 0...100)
    self.lightX = ImageAdjust.clamp(lightX, 0...1)
    self.lightY = ImageAdjust.clamp(lightY, 0...1)
    self.lightSize = ImageAdjust.clamp(lightSize, 0...1)
  }

  public static let none = Portrait()
  /// A focus or a place without a blur or a light changes nothing.
  public var isActive: Bool { blur != 0 || backdrop != 0 || hasLight }
  public var hasLight: Bool { light != .natural && lightStrength > 0 }

  /// A blur as the opening of a lens, which is how cameras and phones name it.
  public static func aperture(_ blur: Double) -> String {
    let tenths = Int((160 * pow(1.4 / 16, blur / 100)).rounded())
    return "ƒ/\(tenths / 10).\(tenths % 10)"
  }

  /// This portrait of that subject.
  public func aimed(_ aim: PortraitAim) -> Portrait {
    var out = self
    (out.focus, out.lightX, out.lightY, out.lightSize) = (aim.focus, aim.lightX, aim.lightY, aim.lightSize)
    return out
  }
}

/// A grey picture of the photo as it was taken, whatever its edits; 255 is nearest.
public struct DepthMap: Hashable, Sendable {
  public let values: [UInt8]
  public let width: Int
  public let height: Int

  public init?(values: [UInt8], width: Int, height: Int) {
    guard width > 0, height > 0, values.count == width * height else { return nil }
    self.values = values
    self.width = width
    self.height = height
  }

  func sample(_ x: Double, _ y: Double) -> Double {
    let left = min(max(x, 0), Double(width - 1)), top = min(max(y, 0), Double(height - 1))
    let x0 = Int(left), y0 = Int(top), x1 = min(x0 + 1, width - 1), y1 = min(y0 + 1, height - 1)
    func at(_ x: Int, _ y: Int) -> Double { Double(values[y * width + x]) }
    let dx = left - Double(x0), dy = top - Double(y0)
    return mix(mix(at(x0, y0), at(x1, y0), dx), mix(at(x0, y1), at(x1, y1), dx), dy)
  }

  /// How near a place in the photo is, 0 to 100, in the middle of a few values so that one odd pixel does not decide.
  public func near(_ x: Double, _ y: Double) -> Double {
    var around: [Double] = []
    for dy in -1...1 {
      for dx in -1...1 {
        around.append(sample((x + Double(dx) * 0.008) * Double(width) - 0.5, (y + Double(dy) * 0.008) * Double(height) - 0.5))
      }
    }
    return webRound(around.sorted()[4] / 255 * 100)
  }
}

/// What a portrait is of: what stays sharp and is lit.
public struct PortraitAim: Hashable, Sendable {
  public var focus: Double
  public var lightX: Double
  public var lightY: Double
  public var lightSize: Double

  /// Until someone taps: the largest face, or else what stands out around the middle, with the light on its upper part. The
  /// lower part of a photo does not count for that: the ground in front is always nearest.
  public init(_ depth: DepthMap, faces: [UnitRect] = []) {
    var largest: UnitRect?
    for face in faces where face.height > (largest?.height ?? 0) { largest = face }
    if let largest {
      lightX = min(max(largest.midX, 0), 1)
      lightY = min(max(largest.midY, 0), 1)
      lightSize = min(max(largest.height, 0), 1)
      focus = depth.near(lightX, lightY)
      return
    }
    let width = Double(depth.width), height = Double(depth.height)
    var middle: [(x: Int, y: Int, near: Int)] = []
    var y = Int(height * 0.15)
    while Double(y) < height * 0.65 {
      var x = Int(width * 0.25)
      while Double(x) < width * 0.75 {
        middle.append((x, y, Int(depth.values[y * depth.width + x])))
        x += 1
      }
      y += 1
    }
    let nearest = middle.map(\.near).sorted()[Int(Double(middle.count) * 0.75)]
    let subject = middle.filter { abs($0.near - nearest) < 30 }
    let rows = subject.map(\.y).sorted()
    func row(_ share: Double) -> Double { Double(rows[Int(Double(rows.count - 1) * share)]) }
    focus = webRound(Double(nearest) / 255 * 100)
    lightX = min(max((Double(subject.reduce(0) { $0 + $1.x }) / Double(subject.count) + 0.5) / width, 0), 1)
    lightY = min(max((row(0.2) + 0.5) / height, 0), 1)
    lightSize = min(max((row(0.95) - row(0.05)) / height * 0.5, 0.18), 0.4)
  }
}

@inline(__always) private func mix(_ from: Double, _ to: Double, _ amount: Double) -> Double { from + (to - from) * amount }
@inline(__always) private func mix(_ from: Float, _ to: Float, _ amount: Float) -> Float { from + (to - from) * amount }
@inline(__always) private func clamp(_ v: Float) -> Float { min(max(v, 0), 1) }
@inline(__always) private func luma(_ r: Float, _ g: Float, _ b: Float) -> Float { 0.213 * r + 0.715 * g + 0.072 * b }
@inline(__always) private func smoothstep(_ from: Float, _ to: Float, _ value: Float) -> Float {
  let t = clamp((value - from) / (to - from))
  return t * t * (3 - 2 * t)
}

/// Finds a place of a straightened photo in the one before (`place_of` in `native/crates/native_core/src/gallery.rs`).
struct StraightenPlace: Hashable, Sendable {
  let a, b, c, d, e, f: Double

  init(width: Double, height: Double, degrees: Double) {
    let angle = degrees * .pi / 180, zoom = Straighten.zoom(width: width, height: height, degrees: degrees)
    let cosine = cos(angle) / zoom, sine = sin(angle) / zoom
    let across = sine * height / width, down = -sine * width / height
    (a, b, c) = (cosine, across, 0.5 - (cosine + across) / 2)
    (d, e, f) = (down, cosine, 0.5 - (down + cosine) / 2)
  }

  func undo(_ x: Double, _ y: Double) -> (x: Double, y: Double) { (a * x + b * y + c, d * x + e * y + f) }
}

extension Straighten {
  /// The place in the photo as it was taken of a place in the straightened one, both in parts of its size.
  public static func undo(x: Double, y: Double, width: Double, height: Double, degrees: Double) -> (x: Double, y: Double) {
    StraightenPlace(width: width, height: height, degrees: degrees).undo(x, y)
  }
}

/// Draws a portrait into RGBA pixels, before the colours: `drawPortrait` of `web/src/lib/gallery/edit/portrait.ts`, which is
/// the arithmetic the server renders the saved photo with (`native/crates/native_core/src/portrait.rs`). The shared fixture
/// `portrait/portrait.json` holds all of them to the same pictures. The blur follows the lens blur of RapidRAW
/// (https://github.com/CyberTimon/RapidRAW, AGPL-3.0).
///
/// This part stays the same while the sliders move: a straightened photo at the size depth is worked out at, and its
/// refined depth.
public struct PortraitWork: Sendable {
  typealias Planes = [[Float]]
  private static let edge = 640.0
  private static let reach = 0.026
  fileprivate static let levels: [Float] = [0.25, 0.5, 1]

  public let width: Int, height: Int
  let planes: Planes
  /// 0 far to 1 near.
  public let near: [Float]
  let place: StraightenPlace
  let photo: (width: Double, height: Double)
  private let longEdge: Double

  /// `degrees` is how far the pixels were already straightened.
  public init(_ pixels: UnsafePointer<UInt8>, bytesPerRow: Int, width w: Int, height h: Int, depth: DepthMap, degrees: Double) {
    let scale = min(Self.edge / Double(max(w, h)), 1)
    let width = max(Int((Double(w) * scale + 0.5).rounded(.down)), 1), height = max(Int((Double(h) * scale + 0.5).rounded(.down)), 1)
    let size = width * height
    var planes = Planes(repeating: [Float](repeating: 0, count: size), count: 3)
    func span(_ i: Int, _ from: Int, _ to: Int) -> Range<Int> {
      let start = i * from / to
      return start..<max((i + 1) * from / to, start + 1)
    }
    let columns = (0..<width).map { span($0, w, width) }
    for y in 0..<height {
      let rows = span(y, h, height)
      for x in 0..<width {
        var r = 0, g = 0, b = 0
        for row in rows {
          let line = pixels + row * bytesPerRow
          for column in columns[x] {
            r += Int(line[column * 4])
            g += Int(line[column * 4 + 1])
            b += Int(line[column * 4 + 2])
          }
        }
        let count = Float(rows.count * columns[x].count * 255), i = y * width + x
        planes[0][i] = Float(r) / count
        planes[1][i] = Float(g) / count
        planes[2][i] = Float(b) / count
      }
    }
    let place = StraightenPlace(width: Double(w), height: Double(h), degrees: degrees)
    longEdge = Double(max(w, h)) / (hypot(place.a * Double(w), place.d * Double(h)) / Double(width))
    var guide = [Float](repeating: 0, count: size), far = guide
    for i in 0..<size {
      let at = place.undo((Double(i % width) + 0.5) / Double(width), (Double(i / width) + 0.5) / Double(height))
      guide[i] = luma(planes[0][i], planes[1][i], planes[2][i])
      far[i] = Float(depth.sample(at.x * Double(depth.width) - 0.5, at.y * Double(depth.height) - 0.5) / 255)
    }
    self.width = width
    self.height = height
    self.planes = planes
    self.place = place
    photo = (Double(w), Double(h))
    near = Self.refine(far, guide, width, height, max(Int((longEdge / 60 + 0.5).rounded(.down)), 2))
  }

  /// The means of a square around each value.
  private static func means(_ plane: [Float], _ width: Int, _ height: Int, _ radius: Int) -> [Float] {
    func pass(_ from: [Float], _ to: inout [Float], _ start: Int, _ step: Int, _ length: Int) {
      var sum = 0.0, count = min(radius, length)
      for i in 0..<count { sum += Double(from[start + i * step]) }
      for i in 0..<length {
        if i + radius < length {
          sum += Double(from[start + (i + radius) * step])
          count += 1
        }
        if i > radius {
          sum -= Double(from[start + (i - radius - 1) * step])
          count -= 1
        }
        to[start + i * step] = Float(sum / Double(count))
      }
    }
    var across = plane, both = plane
    for y in 0..<height { pass(plane, &across, y * width, 1, width) }
    for x in 0..<width { pass(across, &both, x, width, height) }
    return both
  }

  /// A guided filter: the depth map's edges move to the photo's.
  private static func refine(_ depth: [Float], _ guide: [Float], _ width: Int, _ height: Int, _ radius: Int) -> [Float] {
    let all = depth.indices
    func mean(_ plane: [Float]) -> [Float] { means(plane, width, height, radius) }
    let guides = mean(guide), depths = mean(depth)
    let squares = mean(all.map { guide[$0] * guide[$0] }), both = mean(all.map { depth[$0] * guide[$0] })
    let slope = all.map { (both[$0] - guides[$0] * depths[$0]) / (squares[$0] - guides[$0] * guides[$0] + 0.0012) }
    let offset = all.map { depths[$0] - slope[$0] * guides[$0] }
    let slopes = mean(slope), offsets = mean(offset)
    return all.map { clamp(slopes[$0] * guide[$0] + offsets[$0]) }
  }

  /// The sums of a disc around each value, a row of the disc at a time.
  private static func discs(_ plane: [Float], _ width: Int, _ height: Int, _ radius: Int) -> [Float] {
    let step = width + 1
    var running = [Double](repeating: 0, count: step * height)
    for y in 0..<height {
      var sum = 0.0
      for x in 0..<width {
        sum += Double(plane[y * width + x])
        running[y * step + x + 1] = sum
      }
    }
    var sums = [Double](repeating: 0, count: plane.count)
    running.withUnsafeBufferPointer { running in
      sums.withUnsafeMutableBufferPointer { sums in
        for y in 0..<height {
          for row in max(y - radius, 0)..<min(y + radius + 1, height) {
            let tall = Double(radius) + 0.5, off = Double(row - y)
            let wide = Int((tall * tall - off * off).squareRoot())
            for x in 0..<width {
              sums[y * width + x] += running[row * step + min(x + wide + 1, width)] - running[row * step + max(x - wide, 0)]
            }
          }
        }
      }
    }
    return sums.map { Float($0) }
  }

  /// The blurs of one focus and strength: moving the light does not draw them again.
  public struct Blurs: Sendable {
    let away: [Float]
    let levels: [Planes]
  }

  public func blurs(blur: Double, focus: Double) -> Blurs {
    let focus = Float(focus / 100), blur = blur / 100
    let away = near.map { smoothstep(0.08, 0.4, abs($0 - focus)) }
    let glow = planes[0].indices.map { i in
      let bright = luma(planes[0][i], planes[1][i], planes[2][i])
      return 1 + 3 * bright * bright * bright * bright * bright
    }
    let made = Mutexed([Planes](repeating: [], count: Self.levels.count))
    DispatchQueue.concurrentPerform(iterations: Self.levels.count) { index in
      let level = Self.levels[index]
      let radius = max(Int((Self.reach * longEdge * blur * Double(level) + 0.5).rounded(.down)), 1)
      let weights = away.indices.map { (smoothstep(0, level, away[$0]) + 0.001) * glow[$0] }
      let total = Self.discs(weights, width, height, radius)
      let blurred = planes.map { plane in
        let light = Self.discs(plane.indices.map { plane[$0] * plane[$0] * weights[$0] }, width, height, radius)
        return light.indices.map { (light[$0] / total[$0]).squareRoot() }
      }
      made.change { $0[index] = blurred }
    }
    return Blurs(away: away, levels: made.value)
  }
}

/// A value several threads write parts of.
private final class Mutexed<Value>: @unchecked Sendable {
  private let lock = NSLock()
  private var held: Value
  init(_ value: Value) { held = value }
  var value: Value { lock.withLock { held } }
  func change(_ body: (inout Value) -> Void) { lock.withLock { body(&held) } }
}

public struct PortraitPainter: Sendable {
  private let work: PortraitWork
  private let blurs: PortraitWork.Blurs?
  private let portrait: Portrait
  private let width: Int, height: Int
  /// Where a pixel lies among the work's columns: the left one, the right one and how far between.
  private let columns: [(left: Int, right: Int, part: Float)]

  /// `width` and `height` are those of the pixels to paint, which the work was made from. `blurs` are those of the
  /// portrait's blur and focus, and only needed when it has a blur.
  public init(_ portrait: Portrait, _ work: PortraitWork, blurs: PortraitWork.Blurs?, width: Int, height: Int) {
    self.portrait = portrait
    self.work = work
    self.blurs = portrait.blur > 0 ? blurs : nil
    self.width = width
    self.height = height
    columns = (0..<width).map { Self.between($0, width, work.width) }
  }

  private static func between(_ i: Int, _ count: Int, _ size: Int) -> (left: Int, right: Int, part: Float) {
    let at = min(max((Double(i) + 0.5) * Double(size) / Double(count) - 0.5, 0), Double(size - 1)), first = Int(at)
    return (first, min(first + 1, size - 1), Float(at - Double(first)))
  }

  /// Rows do not share anything, so parts of a picture may be painted at the same time. Alpha stays.
  public func paint(_ pixels: UnsafeMutablePointer<UInt8>, bytesPerRow: Int, rows: Range<Int>) {
    guard portrait.isActive else { return }
    let focus = Float(portrait.focus / 100), behind = Float(portrait.backdrop / 100 * 2.4)
    let strength = Float(portrait.lightStrength / 100), hasLight = portrait.hasLight
    let face = work.photo.height * max(portrait.lightSize, 0.02)
    let m = work.place, levels = PortraitWork.levels
    for row in rows {
      let line = pixels + row * bytesPerRow
      let y = Self.between(row, height, work.height)
      let top = y.left * work.width, bottom = y.right * work.width
      for column in 0..<width {
        let x = columns[column]
        let a = (1 - x.part) * (1 - y.part), b = x.part * (1 - y.part), c = (1 - x.part) * y.part, d = x.part * y.part
        func from(_ plane: [Float]) -> Float {
          plane[top + x.left] * a + plane[top + x.right] * b + plane[bottom + x.left] * c + plane[bottom + x.right] * d
        }
        let p = line + column * 4
        var rgb = SIMD3(Float(p[0]), Float(p[1]), Float(p[2])) / 255
        if let blurs {
          let far = from(blurs.away)
          var start: Float = 0, index = 0
          while index < levels.count, far > start {
            let level = blurs.levels[index], amount = min((far - start) / (levels[index] - start), 1)
            rgb += (SIMD3(from(level[0]), from(level[1]), from(level[2])) - rgb) * amount
            start = levels[index]
            index += 1
          }
        }
        if behind != 0 || hasLight {
          let near = from(work.near)
          if behind != 0 { rgb *= exp2(behind * smoothstep(0.04, 0.24, focus - near)) }
          if hasLight {
            let at = m.undo((Double(column) + 0.5) / Double(width), (Double(row) + 0.5) / Double(height))
            Self.light(
              &rgb, portrait.light, strength, smoothstep(0.48, 0.7, near / max(focus, 0.05)),
              Float((at.x - portrait.lightX) * work.photo.width / face), Float((at.y - portrait.lightY) * work.photo.height / face))
          }
        }
        p[0] = UInt8(clamp(rgb.x) * 255 + 0.5)
        p[1] = UInt8(clamp(rgb.y) * 255 + 0.5)
        p[2] = UInt8(clamp(rgb.z) * 255 + 0.5)
      }
    }
  }

  /// `subject` is 1 on the person and 0 behind; `dx`, `dy` lead away from the face, in faces.
  private static func light(
    _ rgb: inout SIMD3<Float>, _ kind: PortraitLight, _ strength: Float, _ subject: Float, _ dx: Float, _ dy: Float
  ) {
    let far = dx * dx + dy * dy
    // What is bright already is lit less: a white shirt keeps its folds.
    let room = 1 - clamp(luma(rgb.x, rgb.y, rgb.z))
    func spare(_ gain: Float) -> Float { gain > 1 ? 1 + (gain - 1) * min(1.5 * room, 1) : gain }
    switch kind {
    case .natural: return
    case .studio:
      let on = exp(-far * 0.16), gain = spare(exp2(0.75 * on))
      for band in 0..<3 {
        let value = rgb[band] * gain
        let bright = mix(value, 1 - pow(1 - clamp(value), 1.35), 0.8 * on)
        rgb[band] = mix(rgb[band], bright, strength * subject) * (1 - 0.14 * strength * (1 - subject))
      }
    case .contour:
      // From one side of the face to the other, and less of it further away.
      let side = (dx - 0.2) * 1.1
      let shade = 0.5 + 0.5 * side / (1 + side * side).squareRoot()
      let gain = spare(mix(0.75, mix(1.4, 0.34, shade), exp(-far * 0.03)))
      for band in 0..<3 {
        let shaped = (rgb[band] * gain - 0.5) * 1.14 + 0.5
        rgb[band] = mix(rgb[band], shaped, strength * subject) * (1 - 0.35 * strength * (1 - subject))
      }
    case .stage, .stageMono, .highKey:
      let isHigh = kind == .highKey
      let gain = isHigh ? exp2(0.5 * exp(-far * 0.16) + 0.12) : spare(mix(0.5, 1.5, exp(-far * 0.05)))
      let grey = luma(clamp(rgb.x * gain), clamp(rgb.y * gain), clamp(rgb.z * gain))
      let mono = isHigh ? 1 - pow(1 - grey, 1.3) : (grey - 0.5) * 1.25 + 0.5
      let backdrop: Float = isHigh ? 0.97 : 0.012
      for band in 0..<3 {
        let person = kind == .stage ? rgb[band] * gain : mono
        rgb[band] = mix(rgb[band], mix(backdrop, person, subject), strength)
      }
    }
  }
}
