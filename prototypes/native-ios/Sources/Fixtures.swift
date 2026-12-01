import ImageIO
import UIKit

/// One bundled photo. The library repeats these.
final class Fx {
  let k: Int, hash: [UInt8]?, w: Int, h: Int, file: String, minute: Int, city: String?, country: String?
  let lat: Double?, lon: Double?, camera: String?, lens: String?, shot: [String], bytes: Int, desc: String
  let people: [Int], tags: [String], video: Bool, motion: Bool, ms: Int, burst: [Int], extra: Bool, cluster: Int
  var ratio: CGFloat { CGFloat(w) / CGFloat(h) }

  init(_ o: [String: Any]) {
    func s(_ k: String) -> String? { (o[k] as? String).flatMap { $0.trimmingCharacters(in: .whitespaces).isEmpty ? nil : $0 } }
    func d(_ k: String) -> Double? { (o[k] as? NSNumber)?.doubleValue }
    func num(_ d: Double) -> String { d == d.rounded() ? "\(Int(d))" : String(format: "%.1f", d) }
    k = o["k"] as! Int
    hash = s("hash").flatMap { Data(base64Encoded: $0) }.map { [UInt8]($0) }
    w = o["w"] as! Int
    h = o["h"] as! Int
    file = o["file"] as! String
    minute = o["minute"] as! Int
    city = s("city")
    country = s("country")
    lat = d("lat")
    lon = d("lon")
    let make = s("make")
    camera = s("model").map { m in make == nil || m.hasPrefix(make!) ? m : "\(make!) \(m)" }
    lens = s("lens")
    shot = [d("f").map { "ƒ/" + num($0) }, s("exp").map { "\($0) s" }, d("mm").map { num($0) + " mm" }, d("iso").map { "ISO \(Int($0))" }].compactMap { $0 }
    bytes = (o["bytes"] as? Int) ?? 0
    desc = (o["desc"] as? String) ?? ""
    people = (o["people"] as? [Int]) ?? []
    tags = (o["tags"] as? [String]) ?? []
    video = o["video"] as! Bool
    motion = o["motion"] as! Bool
    ms = o["ms"] as! Int
    burst = (o["burst"] as? [Int]) ?? []
    extra = (o["extra"] as? Bool) ?? false
    cluster = o["cluster"] as! Int
  }
}

struct Face { let k: Int, name: String, pet: Bool }
struct Space { let k: Int, name: String, color: RGB, members: [String], role: Role, clusters: Set<Int> }
struct Album { let k: Int, name: String, cluster: Int, shared: Bool, desc: String }

enum Fixtures {
  static let root = Bundle.main.resourceURL!.appendingPathComponent("fx")
  private static let json = try! JSONSerialization.jsonObject(with: Data(contentsOf: root.appendingPathComponent("fixtures.json"))) as! [String: Any]
  static let photos: [Fx] = (json["photos"] as! [[String: Any]]).map(Fx.init)
  static let colors: [RGB] = photos.map { $0.hash.map(ThumbHash.average) ?? 0x777777 }
  static let clusters = json["clusters"] as! [String]
  static let people: [Face] = (json["people"] as! [[String: Any]]).enumerated().map { Face(k: $0, name: $1["name"] as! String, pet: $1["pet"] as! Bool) }
  static let spaces: [Space] = (json["spaces"] as! [[String: Any]]).enumerated().map { n, o in
    Space(
      k: n, name: o["name"] as! String, color: RGB((o["color"] as! String).dropFirst(), radix: 16)!, members: o["members"] as! [String],
      role: Role(rawValue: o["role"] as! String)!, clusters: Set(o["clusters"] as! [Int])
    )
  }
  static let albums: [Album] = (json["albums"] as! [[String: Any]]).enumerated().map { n, o in
    Album(k: n, name: o["name"] as! String, cluster: (o["clusters"] as! [Int])[0], shared: o["shared"] as! Bool, desc: o["desc"] as! String)
  }

  static func url(_ k: Int, big: Bool) -> URL { root.appendingPathComponent("\(big ? "p" : "t")/\(k).webp") }
  static func clip(_ k: Int) -> URL { root.appendingPathComponent("v/\(k).mp4") }

  /// Decoded at the size it is drawn. Call off the main thread.
  static func image(_ url: URL, short: CGFloat) -> CGImage? {
    guard let s = CGImageSourceCreateWithURL(url as CFURL, [kCGImageSourceShouldCache: false] as CFDictionary),
          let p = CGImageSourceCopyPropertiesAtIndex(s, 0, nil) as? [CFString: Any],
          let w = p[kCGImagePropertyPixelWidth] as? CGFloat, let h = p[kCGImagePropertyPixelHeight] as? CGFloat else { return nil }
    let long = min(max(w, h), max(w, h) * short / min(w, h))
    return CGImageSourceCreateThumbnailAtIndex(s, 0, [
      kCGImageSourceCreateThumbnailFromImageAlways: true, kCGImageSourceThumbnailMaxPixelSize: Int(long.rounded(.up)),
      kCGImageSourceCreateThumbnailWithTransform: true, kCGImageSourceShouldCacheImmediately: true,
    ] as CFDictionary)
  }

  static func face(_ k: Int) -> CGImage? { image(root.appendingPathComponent("f/\(k).webp"), short: 240) }
}
