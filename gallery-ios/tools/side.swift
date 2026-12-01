// Lays out/proto/*.png and out/bench/*.png side by side with what differs in red, and prints how much of each frame does.
import CoreGraphics
import Foundation
import ImageIO
import UniformTypeIdentifiers

let out = URL(fileURLWithPath: CommandLine.arguments[1])
func load(_ u: URL) -> CGImage? {
  CGImageSourceCreateWithURL(u as CFURL, nil).flatMap { CGImageSourceCreateImageAtIndex($0, 0, nil) }
}

func pixels(_ i: CGImage, _ w: Int, _ h: Int) -> [UInt8] {
  var p = [UInt8](repeating: 0, count: w * h * 4)
  p.withUnsafeMutableBytes {
    let c = CGContext(
      data: $0.baseAddress, width: w, height: h, bitsPerComponent: 8, bytesPerRow: w * 4, space: CGColorSpace(name: CGColorSpace.sRGB)!,
      bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue
    )!
    c.draw(i, in: CGRect(x: 0, y: 0, width: w, height: h))
  }
  return p
}

let names = try FileManager.default.contentsOfDirectory(atPath: out.appendingPathComponent("proto").path).filter { $0.hasSuffix(".png") }.sorted()
for n in names {
  guard let a = load(out.appendingPathComponent("proto/\(n)")), let b = load(out.appendingPathComponent("bench/\(n)")) else {
    print("\(n): missing in the bench app")
    continue
  }
  let w = 600, h = a.height * 600 / a.width
  let pa = pixels(a, w, h), pb = pixels(b, w, h)
  var diff = pa, off = 0
  for k in 0..<w * h {
    let d = (0..<3).map { abs(Int(pa[k * 4 + $0]) - Int(pb[k * 4 + $0])) }.max()!
    let gray = UInt8(min(255, (Int(pa[k * 4]) + Int(pa[k * 4 + 1]) + Int(pa[k * 4 + 2])) / 6 + 120))
    let on = d > 24
    if on { off += 1 }
    diff[k * 4] = on ? 230 : gray
    diff[k * 4 + 1] = on ? 20 : gray
    diff[k * 4 + 2] = on ? 20 : gray
  }
  let c = CGContext(
    data: nil, width: w * 3 + 40, height: h, bitsPerComponent: 8, bytesPerRow: 0, space: CGColorSpace(name: CGColorSpace.sRGB)!,
    bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue
  )!
  c.interpolationQuality = .high
  c.draw(a, in: CGRect(x: 0, y: 0, width: w, height: h))
  c.draw(b, in: CGRect(x: w + 20, y: 0, width: w, height: h))
  diff.withUnsafeMutableBytes {
    let x = CGContext(
      data: $0.baseAddress, width: w, height: h, bitsPerComponent: 8, bytesPerRow: w * 4, space: CGColorSpace(name: CGColorSpace.sRGB)!,
      bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue
    )!
    c.draw(x.makeImage()!, in: CGRect(x: w * 2 + 40, y: 0, width: w, height: h))
  }
  if let d = CGImageDestinationCreateWithURL(out.appendingPathComponent(n) as CFURL, UTType.png.identifier as CFString, 1, nil) {
    CGImageDestinationAddImage(d, c.makeImage()!, nil)
    CGImageDestinationFinalize(d)
  }
  print(String(format: "%@  %.1f%% differs", n, 100 * Double(off) / Double(w * h)))
}
