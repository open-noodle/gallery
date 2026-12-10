import CoreAPI
import CoreGraphics
import CoreModel
import Foundation
@_spi(Bench) import GalleryImages
import UITimeline

/// One bundled photo. The library repeats these. They are the prototype's: what they are is in git (prototypes/native-ios/fx/fixtures.json), the pictures are fetched (tools/fetch-fixtures.mjs).
struct Fx {
  let k: Int, hash: [UInt8]?, minute: Int, city: String?, people: [Int], video: Bool, motion: Bool, ms: Int, burst: [Int]
  let extra: Bool, cluster: Int, ratio: Double
  let width: Int, height: Int, file: String, desc: String, country: String?, make: String?, model: String?, lens: String?
  let f: Double?, mm: Double?, exp: String?, iso: Int?, bytes: Int, lat: Double?, lon: Double?

  init?(_ o: [String: Any]) {
    guard let k = o["k"] as? Int, let w = o["w"] as? Int, let h = o["h"] as? Int else { return nil }
    func text(_ k: String) -> String? { (o[k] as? String).flatMap { $0.trimmingCharacters(in: .whitespaces).isEmpty ? nil : $0 } }
    self.k = k
    hash = text("hash").flatMap { Data(base64Encoded: $0) }.map { [UInt8]($0) }
    minute = o["minute"] as? Int ?? 0
    city = text("city")
    people = o["people"] as? [Int] ?? []
    video = o["video"] as? Bool ?? false
    motion = o["motion"] as? Bool ?? false
    ms = o["ms"] as? Int ?? 0
    burst = o["burst"] as? [Int] ?? []
    extra = o["extra"] as? Bool ?? false
    cluster = o["cluster"] as? Int ?? 12
    ratio = Double(w) / Double(max(1, h))
    width = w
    height = h
    file = text("file") ?? ""
    desc = text("desc") ?? ""
    country = text("country")
    make = text("make")
    model = text("model")
    lens = text("lens")
    f = o["f"] as? Double
    mm = o["mm"] as? Double
    exp = text("exp")
    iso = o["iso"] as? Int
    bytes = o["bytes"] as? Int ?? 0
    lat = o["lat"] as? Double
    lon = o["lon"] as? Double
  }

  /// Without the bundled photos: plain colored squares, enough to see that things work.
  init(stand k: Int) {
    self.k = k
    hash = nil
    minute = k * 7 % 1440
    city = nil
    people = []
    video = k % 19 == 0
    motion = k % 23 == 0
    ms = 12000
    burst = []
    extra = false
    cluster = k % 13
    ratio = k % 3 == 0 ? 0.75 : 1.33
    width = k % 3 == 0 ? 3000 : 4000
    height = k % 3 == 0 ? 4000 : 3000
    (file, desc, country, make, model, lens) = ("IMG_\(k).jpg", "", nil, nil, nil, nil)
    (f, mm, exp, iso, bytes, lat, lon) = (nil, nil, nil, nil, 0, nil, nil)
  }
}

struct FxSpace {
  let k: Int, color: SpaceColor, clusters: Set<Int>
}

enum Fixtures {
  static let root = Bundle.main.resourceURL?.appendingPathComponent("fx")
  private static let json: [String: Any]? = root.flatMap { try? Data(contentsOf: $0.appendingPathComponent("fixtures.json")) }
    .flatMap { try? JSONSerialization.jsonObject(with: $0) as? [String: Any] }
  static let real = json != nil
  static let photos: [Fx] = (json?["photos"] as? [[String: Any]])?.compactMap(Fx.init) ?? (0..<200).map { Fx(stand: $0) }
  static let colors: [UInt32] = photos.map { p in
    p.hash.map(ThumbHash.average) ?? (real ? 0x777777 : UInt32(truncatingIfNeeded: p.k &* 2_654_435_761) & 0xFFFFFF)
  }
  static let spaces: [FxSpace] = ((json?["spaces"] as? [[String: Any]]) ?? []).enumerated().map { n, o in
    FxSpace(k: n, color: [.blue, .orange, .green, .purple][n % 4], clusters: Set(o["clusters"] as? [Int] ?? []))
  }
  static let clusters: Int = (json?["clusters"] as? [String])?.count ?? 13

  static func url(_ k: Int, big: Bool) -> URL? { root?.appendingPathComponent("\(big ? "p" : "t")/\(k).webp") }
}

/// The prototype's random numbers, so both apps show the same library.
struct Rng: RandomNumberGenerator {
  var s: UInt64
  mutating func next() -> UInt64 {
    s &+= 0x9E3779B97F4A7C15
    var z = s
    z = (z ^ (z >> 30)) &* 0xBF58476D1CE4E5B9
    z = (z ^ (z >> 27)) &* 0x94D049BB133111EB
    return z ^ (z >> 31)
  }

  mutating func int(_ n: Int) -> Int { Int(next() % UInt64(n)) }
}

/// Rows the prototype keeps free at the front; its row numbers are our keys.
private let HEAD = 64

/// The whole fake account, newest first, as the prototype makes it. Never changes: what happens to the list happens to
/// snapshots (`Timeline`).
final class Account: Sendable {
  struct Bits {
    static let favorite = 1, archived = 2, trashed = 4, locked = 8, local = 16, remote = 32, others = 64, gone = 128
  }

  let src: [Int32], day: [Int32], flags: [Int32], space: [Int8]

  private init(src: [Int32], day: [Int32], flags: [Int32], space: [Int8]) {
    self.src = src
    self.day = day
    self.flags = flags
    self.space = space
  }

  private static let extra = 1_000_000_000

  /// Which bundled photo a key shows, whatever snapshot it is in.
  func source(_ key: RowKey) -> Int {
    // A photo of a stack.
    if key.high == 1 { return Int(key.low) % Fixtures.photos.count }
    let n = Int(key.low)
    if n < src.count { return Int(src[n]) }
    return (n - Account.extra) * 37 % Fixtures.photos.count
  }

  /// A key no row has.
  static func fresh(_ n: Int) -> RowKey { RowKey(low: Int64(extra + n)) }

  /// The main timeline of the prototype with its display menu at "everything" or "only my photos".
  func snapshot(personal: Bool) -> IndexSnapshot {
    var keys: [Int64] = [], days: [Int32] = [], colors: [UInt32] = [], out: [UInt32] = [], shapes: [UInt16] = []
    let hidden = Bits.trashed | Bits.locked | Bits.archived | Bits.gone | (personal ? Bits.others : 0)
    for r in src.indices where Int(flags[r]) & hidden == 0 {
      keys.append(Int64(r))
      days.append(day[r])
      colors.append(0xFF00_0000 | Fixtures.colors[Int(src[r])])
      out.append(tile(Int(src[r]), Int(flags[r]), Int(space[r])).rawValue)
      let fx = Fixtures.photos[Int(src[r])]
      shapes.append(IndexSnapshot.Shape.encode(width: Int64(fx.width), height: Int64(fx.height)))
    }
    return IndexSnapshot(version: 1, keysLow: keys, days: days, colors: colors, flags: out, shapes: shapes)
  }

  private func tile(_ s: Int, _ f: Int, _ space: Int) -> TileFlags {
    let fx = Fixtures.photos[s]
    var t: TileFlags = []
    if fx.video { t.insert(.video) }
    if fx.motion { t.insert(.motion) }
    if !fx.burst.isEmpty { t.insert(.stack) }
    if f & Bits.favorite != 0 { t.insert(.favorite) }
    if f & Bits.local != 0 { t.insert(.onDevice) }
    if f & Bits.remote != 0 { t.insert(.onServer) }
    if space >= 0 { t.formUnion(TileFlags(spaces: 1, color: Fixtures.spaces[space].color)) }
    return t
  }

  /// About eight years: five trips a year, each one cluster, and everyday photos between them.
  static func normal(_ photos: Int) -> Account {
    let n = photos + HEAD
    var rnd = Rng(s: 20_261_201)
    let decks = (0..<Fixtures.clusters).map { c in Fixtures.photos.filter { $0.cluster == c && !$0.extra }.map(\.k) }
    var piles = decks.map { _ in [Int]() }
    func deal(_ c: Int) -> Int {
      if piles[c].isEmpty { piles[c] = decks[c].shuffled(using: &rnd) }
      return piles[c].popLast() ?? 0
    }
    var src = [Int32](repeating: 0, count: n), day = src, flags = src
    var space = [Int8](repeating: -1, count: n)
    let today = Account.today
    var d = today, i = HEAD, trip = 0, untilTrip = 9, tripDays = 0, tripCluster = 0
    for k in 0..<HEAD {
      day[k] = Int32(today)
      flags[k] = Int32(Bits.gone)
    }
    while i < n {
      let onTrip = tripDays > 0
      let k = onTrip ? 9 + rnd.int(12) : [1, 2, 2, 3, 4, 6, 9][rnd.int(7)]
      let home = rnd.int(3) == 0 ? 11 : 12
      let c0 = onTrip ? tripCluster : (rnd.int(5) == 0 ? 10 : home)
      var picks: [Int] = []
      for _ in 0..<k {
        let stray = onTrip && rnd.int(11) == 0
        let mate = c0 == 12 && rnd.int(6) == 0
        picks.append(deal(stray ? 12 : mate ? 11 : c0))
      }
      for p in picks {
        let m = Fixtures.photos[p].minute
        if !(390...1380).contains(m) { _ = rnd.int(600) }
        _ = rnd.int(40)
      }
      for p in picks where i < n {
        src[i] = Int32(p)
        day[i] = Int32(d)
        let c = Fixtures.photos[p].cluster, age = today - d, h = rnd.int(100)
        let both = Bits.local | Bits.remote
        var f = age < 4 && h < 45 ? Bits.local : (age < 400 && h < 78) || h < 14 ? both : Bits.remote
        if rnd.int(17) == 0 { f |= Bits.favorite }
        if let s = Fixtures.spaces.first(where: { $0.clusters.contains(c) }), f & Bits.remote != 0, rnd.int(100) < 38 {
          space[i] = Int8(s.k)
          if rnd.int(3) == 0 { f = (f & ~Bits.local) | Bits.remote | Bits.others }
        }
        if f & Bits.others == 0 && f & Bits.remote != 0 {
          switch rnd.int(260) {
          case 0...3: f |= Bits.archived
          case 4...5: f = (f | Bits.trashed) & ~Bits.favorite
          case 6: f |= Bits.locked
          default: break
          }
        }
        flags[i] = Int32(f)
        i += 1
      }
      if onTrip {
        tripDays -= 1
        d -= 1
        if tripDays == 0 { untilTrip = 35 + rnd.int(55) }
      } else {
        let gap = 1 + rnd.int(4)
        d -= gap
        untilTrip -= gap
        if untilTrip <= 0 {
          tripCluster = trip % 11
          trip += 1
          tripDays = 4 + rnd.int(4)
        }
      }
    }
    return Account(src: src, day: day, flags: flags, space: space)
  }

  /// Scale test, spread like the Android benchmarks. Every row still loads and decodes on its own.
  static func big(_ photos: Int) -> Account {
    let n = photos + HEAD
    let own = Fixtures.photos.filter { !$0.extra }.map(\.k)
    var days = [Int32](repeating: 0, count: n), src = days, flags = days
    var d = Account.today, left = 0
    var seed: UInt32 = 12345
    for i in 0..<n {
      if i >= HEAD {
        if left == 0 {
          seed = seed &* 1_103_515_245 &+ 12345
          let r = Int((seed >> 16) & 0x7fff)
          left = r % 11 == 0 ? 120 + r % 180 : 2 + r % 22
          d -= 1 + (r % 7 == 0 ? 2 : 0)
        }
        left -= 1
      }
      days[i] = Int32(d)
      src[i] = Int32(own[(abs(i - HEAD) * 7919) % own.count])
      flags[i] = Int32(
        i < HEAD ? Bits.gone : i < HEAD + 40 ? Bits.local : i % 23 == 0 ? Bits.remote | Bits.favorite : Bits.remote | Bits.local)
    }
    return Account(src: src, day: days, flags: flags, space: [Int8](repeating: -1, count: n))
  }

  static let today: Int = {
    let c = Calendar.current.dateComponents([.year, .month, .day], from: Date())
    return Day.from(c.year ?? 2026, c.month ?? 1, c.day ?? 1)
  }()
}

/// What the tiles ask for beyond the snapshot.
@MainActor final class FixtureDetails: TimelineDetails {
  let account: Account
  var uploads: [RowKey: TileDetail.Upload] = [:]
  init(_ a: Account) { account = a }

  func detail(_ key: RowKey) -> TileDetail? {
    let fx = Fixtures.photos[account.source(key)]
    var d = TileDetail()
    if fx.video { d.seconds = fx.ms / 1000 }
    if !fx.burst.isEmpty { d.stack = fx.burst.count + 1 }
    d.place = fx.city
    d.wide = fx.ratio > 1
    d.upload = uploads[key] ?? .none
    return d
  }
}

/// Squares from the bundled photos, read and decoded each time as the prototype does.
final class FixtureSource: ThumbnailSource {
  let account: Account
  init(_ a: Account) { account = a }

  func square(_ key: RowKey, side: Int) -> ThumbAnswer {
    let s = account.source(key)
    guard let url = Fixtures.real ? Fixtures.url(s, big: side > 400) : nil else { return plain(s, side) }
    guard let img = Bitmap.decode(url, short: CGFloat(side)), let out = Bitmap.square(img, side) else { return .unavailable }
    return .image(out)
  }

  private func plain(_ s: Int, _ side: Int) -> ThumbAnswer {
    guard let c = Bitmap.context(side, side) else { return .unavailable }
    let rgb = Fixtures.colors[s]
    func color(_ k: CGFloat) -> CGColor {
      CGColor(
        srgbRed: CGFloat((rgb >> 16) & 255) / 255 * k, green: CGFloat((rgb >> 8) & 255) / 255 * k,
        blue: CGFloat(rgb & 255) / 255 * k, alpha: 1)
    }
    c.setFillColor(color(1))
    c.fill(CGRect(x: 0, y: 0, width: side, height: side))
    c.setFillColor(color(0.6))
    c.fillEllipse(in: CGRect(x: side / 4, y: side / 4, width: side / 2, height: side / 2))
    return c.makeImage().map { .image($0) } ?? .unavailable
  }

  func hash(_ key: RowKey) -> [UInt8]? { Fixtures.photos[account.source(key)].hash }

  /// The app's queue: a few at a time, and none for a card that went before its turn came.
  private let decoding = DecodeQueue()
  private struct Kept: @unchecked Sendable { let image: CGImage? }  // CGImage never changes.

  func picture(_ key: RowKey, short: Int) async -> CGImage? {
    let s = account.source(key)
    guard let url = Fixtures.real ? Fixtures.url(s, big: short > 400) : nil else { return nil }
    return try? await decoding.run { Kept(image: Bitmap.decode(url, short: CGFloat(short))) }.image
  }
}
