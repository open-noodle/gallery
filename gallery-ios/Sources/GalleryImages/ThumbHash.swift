import CoreGraphics
import Foundation

/// Port of the MIT thumbhash decoder (Evan Wallace).
public enum ThumbHash {
  @inline(__always) private static func rgb(_ l: Float, _ p: Float, _ q: Float) -> UInt32 {
    let b = l - 2 / 3 * p
    let r = (3 * l - b + q) / 2
    let g = r - q
    func c(_ v: Float) -> UInt32 { UInt32((255 * min(max(v, 0), 1)).rounded()) }
    return (c(r) << 16) | (c(g) << 8) | c(b)
  }

  /// Average color, 0xRRGGBB, straight from the DC terms.
  public static func average(_ h: [UInt8]) -> UInt32 {
    if h.count < 5 { return 0x777777 }
    let x = Int(h[0]) | Int(h[1]) << 8 | Int(h[2]) << 16
    return rgb(Float(x & 63) / 63, Float((x >> 6) & 63) / 31.5 - 1, Float((x >> 12) & 63) / 31.5 - 1)
  }

  /// At most n pixels on the longer side. Nil for what is not a hash.
  public static func decode(_ h: [UInt8], _ n: Int = 24) -> CGImage? {
    if h.count < 5 { return nil }
    let h24 = Int(h[0]) | Int(h[1]) << 8 | Int(h[2]) << 16
    let h16 = Int(h[3]) | Int(h[4]) << 8
    let lDc = Float(h24 & 63) / 63, pDc = Float((h24 >> 6) & 63) / 31.5 - 1, qDc = Float((h24 >> 12) & 63) / 31.5 - 1
    let alpha = (h24 >> 23) != 0, landscape = (h16 >> 15) != 0
    let long = alpha ? 5 : 7, short = h16 & 7
    if short == 0 { return nil }
    let lx = max(3, landscape ? long : short), ly = max(3, landscape ? short : long)
    let ratio = landscape ? Float(long) / Float(short) : Float(short) / Float(long)
    let w = max(1, Int((ratio > 1 ? Float(n) : Float(n) * ratio).rounded()))
    let hh = max(1, Int((ratio > 1 ? Float(n) / ratio : Float(n)).rounded()))
    // A scrub decodes dozens of these in a frame, so there is one scratch buffer and no other allocation.
    let scales = [Float((h24 >> 18) & 31) / 31, Float((h16 >> 3) & 63) / 63 * 1.25, Float((h16 >> 9) & 63) / 63 * 1.25]
    let sizes = [(lx, ly), (3, 3), (3, 3)]
    var px = [UInt32](repeating: 0, count: w * hh)
    let whole = withUnsafeTemporaryAllocation(of: Float.self, capacity: 3 * 49 + (w + hh) * 7 + 21) { scratch -> Bool in
      // Coefficients, a row of seven per vertical frequency; then the cosines; then what one line needs.
      let ac = UnsafeMutableBufferPointer(rebasing: scratch[0..<147])
      let fx = UnsafeMutableBufferPointer(rebasing: scratch[147..<147 + w * 7])
      let fy = UnsafeMutableBufferPointer(rebasing: scratch[147 + w * 7..<147 + (w + hh) * 7])
      let line = UnsafeMutableBufferPointer(rebasing: scratch[(147 + (w + hh) * 7)...])
      ac.update(repeating: 0)
      var at = 0
      let start = alpha ? 6 : 5
      for c in 0..<3 {
        let (nx, ny) = sizes[c]
        for cy in 0..<ny {
          var cx = cy == 0 ? 1 : 0
          while cx * ny < nx * (ny - cy) {
            let byte = start + (at >> 1)
            if byte >= h.count { return false }
            ac[c * 49 + cy * 7 + cx] = (Float((Int(h[byte]) >> ((at & 1) * 4)) & 15) / 7.5 - 1) * scales[c]
            at += 1
            cx += 1
          }
        }
      }
      for x in 0..<w { for k in 0..<7 { fx[x * 7 + k] = Float(cos(Double.pi / Double(w) * (Double(x) + 0.5) * Double(k))) } }
      for y in 0..<hh { for k in 0..<7 { fy[y * 7 + k] = Float(cos(Double.pi / Double(hh) * (Double(y) + 0.5) * Double(k))) * 2 } }
      for y in 0..<hh {
        for c in 0..<3 {
          for k in 0..<7 {
            var s: Float = 0
            for cy in 0..<7 { s += ac[c * 49 + cy * 7 + k] * fy[y * 7 + cy] }
            line[c * 7 + k] = s
          }
        }
        for x in 0..<w {
          var l = lDc, p = pDc, q = qDc
          for k in 0..<7 {
            let f = fx[x * 7 + k]
            l += line[k] * f
            p += line[7 + k] * f
            q += line[14 + k] * f
          }
          px[y * w + x] = 0xFF00_0000 | rgb(l, p, q)
        }
      }
      return true
    }
    guard whole else { return nil }
    return Bitmap.image(&px, w, hh, alpha: false)
  }
}
