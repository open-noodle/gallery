import CoreGraphics
import Foundation

/// Port of the MIT thumbhash decoder (Evan Wallace).
enum ThumbHash {
  @inline(__always) private static func rgb(_ l: Float, _ p: Float, _ q: Float) -> RGB {
    let b = l - 2 / 3 * p
    let r = (3 * l - b + q) / 2
    let g = r - q
    func c(_ v: Float) -> UInt32 { UInt32((255 * min(max(v, 0), 1)).rounded()) }
    return (c(r) << 16) | (c(g) << 8) | c(b)
  }

  /// Average colour straight from the DC terms.
  static func average(_ h: [UInt8]) -> RGB {
    if h.count < 5 { return 0x777777 }
    let x = Int(h[0]) | Int(h[1]) << 8 | Int(h[2]) << 16
    return rgb(Float(x & 63) / 63, Float((x >> 6) & 63) / 31.5 - 1, Float((x >> 12) & 63) / 31.5 - 1)
  }

  static func decode(_ h: [UInt8], _ n: Int = 24) -> CGImage? {
    if h.count < 5 { return nil }
    let h24 = Int(h[0]) | Int(h[1]) << 8 | Int(h[2]) << 16
    let h16 = Int(h[3]) | Int(h[4]) << 8
    let lDc = Float(h24 & 63) / 63, pDc = Float((h24 >> 6) & 63) / 31.5 - 1, qDc = Float((h24 >> 12) & 63) / 31.5 - 1
    let alpha = (h24 >> 23) != 0, landscape = (h16 >> 15) != 0
    let long = alpha ? 5 : 7, short = h16 & 7
    if short == 0 { return nil }
    let lx = max(3, landscape ? long : short), ly = max(3, landscape ? short : long)
    var ac = 0
    let start = alpha ? 6 : 5
    func channel(_ nx: Int, _ ny: Int, _ scale: Float) -> [Float]? {
      var out: [Float] = []
      for cy in 0..<ny {
        var cx = cy == 0 ? 1 : 0
        while cx * ny < nx * (ny - cy) {
          let at = start + (ac >> 1)
          if at >= h.count { return nil }
          out.append((Float((Int(h[at]) >> ((ac & 1) * 4)) & 15) / 7.5 - 1) * scale)
          ac += 1
          cx += 1
        }
      }
      return out
    }
    guard let lAc = channel(lx, ly, Float((h24 >> 18) & 31) / 31),
          let pAc = channel(3, 3, Float((h16 >> 3) & 63) / 63 * 1.25),
          let qAc = channel(3, 3, Float((h16 >> 9) & 63) / 63 * 1.25) else { return nil }
    let ratio = landscape ? Float(long) / Float(short) : Float(short) / Float(long)
    let w = max(1, Int((ratio > 1 ? Float(n) : Float(n) * ratio).rounded()))
    let hh = max(1, Int((ratio > 1 ? Float(n) / ratio : Float(n)).rounded()))
    let fx = (0..<w).map { x in (0..<7).map { Float(cos(Double.pi / Double(w) * (Double(x) + 0.5) * Double($0))) } }
    let fy = (0..<hh).map { y in (0..<7).map { Float(cos(Double.pi / Double(hh) * (Double(y) + 0.5) * Double($0))) * 2 } }
    func sum(_ a: [Float], _ nx: Int, _ ny: Int, _ x: Int, _ y: Int) -> Float {
      var s: Float = 0
      var j = 0
      for cy in 0..<ny {
        var cx = cy == 0 ? 1 : 0
        while cx * ny < nx * (ny - cy) {
          s += a[j] * fx[x][cx] * fy[y][cy]
          j += 1
          cx += 1
        }
      }
      return s
    }
    var px = [UInt32](repeating: 0, count: w * hh)
    for y in 0..<hh {
      for x in 0..<w {
        px[y * w + x] = 0xFF00_0000 | rgb(lDc + sum(lAc, lx, ly, x, y), pDc + sum(pAc, 3, 3, x, y), qDc + sum(qAc, 3, 3, x, y))
      }
    }
    return pixels(&px, w, hh)
  }

  static func pixels(_ px: inout [UInt32], _ w: Int, _ h: Int) -> CGImage? {
    px.withUnsafeMutableBytes {
      CGContext(
        data: $0.baseAddress, width: w, height: h, bitsPerComponent: 8, bytesPerRow: w * 4, space: CGColorSpaceCreateDeviceRGB(),
        bitmapInfo: CGImageAlphaInfo.noneSkipFirst.rawValue | CGBitmapInfo.byteOrder32Little.rawValue
      )?.makeImage()
    }
  }
}
