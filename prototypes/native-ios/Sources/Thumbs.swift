import ImageIO
import UIKit

/// Square thumbnails for the large levels, loaded off the main thread. Newest request first; what scrolled away is dropped.
final class Thumbs {
  static let sides: [CGFloat] = [120, 320, 720] // pixels

  private let store: Store
  private let lock = NSCondition()
  private var queue: [Int] = [] // uid * 4 + tier
  private var ahead: [Int] = []
  private var idle: [Int] = [] // uids, small pictures for the next density
  private var wanted = Set<Int>()
  private var open = true
  /// While a page flies in, nothing is decoded.
  var hold = false {
    didSet {
      lock.lock()
      held = hold
      lock.broadcast()
      lock.unlock()
    }
  }
  private var held = false

  // Main thread.
  private var cache: [Int: CGImage] = [:]
  private var order: [Int] = []
  private var used = 0
  private let budget = 192 << 20
  private var listeners: [ObjectIdentifier: (Int) -> Void] = [:]
  private var done: [(Int, CGImage?)] = []
  private var scheduled = false
  private var pending: [(Int, CGImage)] = []
  private(set) var live = Set<Int>()

  init(_ store: Store) {
    self.store = store
    for _ in 0..<4 {
      let t = Thread { [weak self] in
        while self?.work() == true {}
      }
      t.qualityOfService = .userInitiated
      t.start()
    }
  }

  func close() {
    lock.lock()
    open = false
    lock.broadcast()
    lock.unlock()
  }

  func listen(_ o: AnyObject, _ f: ((Int) -> Void)?) { listeners[ObjectIdentifier(o)] = f }

  func get(_ uid: Int, _ tier: Int) -> CGImage? { cache[uid * 4 + tier] }

  /// Sharpest image already in memory.
  func best(_ uid: Int) -> CGImage? { cache[uid * 4 + 2] ?? cache[uid * 4 + 1] ?? cache[uid * 4] }

  private func allowed(_ uid: Int, _ tier: Int) -> Bool {
    switch Proto.shared.mode {
    case .loading: false
    case .offline: store.held(uid) >= (tier == 2 ? 2 : 1)
    default: true
    }
  }

  func request(_ uid: Int, _ tier: Int) {
    let key = uid * 4 + tier
    if live.contains(key) || cache[key] != nil || !allowed(uid, tier) { return }
    live.insert(key)
    lock.lock()
    wanted.insert(key)
    queue.append(key)
    lock.signal()
    lock.unlock()
  }

  func cancel(_ uid: Int, _ tier: Int) {
    let key = uid * 4 + tier
    guard live.remove(key) != nil else { return }
    lock.lock()
    wanted.remove(key)
    lock.unlock()
  }

  /// Replaces what is loaded ahead of the scroll.
  func prefetch(_ uids: [Int], _ tier: Int) {
    let keys = uids.map { $0 * 4 + tier }.filter { cache[$0] == nil && !live.contains($0) }.filter { allowed($0 / 4, tier) }
    lock.lock()
    ahead = keys
    if !keys.isEmpty { lock.broadcast() }
    lock.unlock()
  }

  /// Small pictures of photos the next density would show. Only when there is nothing else to do.
  func prepare(_ uids: [Int]) {
    let list = uids.filter { Smalls.get($0) == nil && allowed($0, 0) }
    lock.lock()
    idle = list.reversed()
    if !list.isEmpty { lock.broadcast() }
    lock.unlock()
  }

  private func work() -> Bool {
    lock.lock()
    var key = -1, small = -1
    while open {
      if !held {
        while let k = queue.popLast() {
          if wanted.remove(k) != nil {
            key = k
            break
          }
        }
        if key < 0, !ahead.isEmpty { key = ahead.removeFirst() }
        if key >= 0 { break }
        if let u = idle.popLast() {
          small = u
          break
        }
      }
      lock.wait()
    }
    let go = open
    lock.unlock()
    if !go { return false }
    if small >= 0 {
      autoreleasepool { if let i = Thumbs.square(Int(store.src[small]), 64) { Smalls.keep(small, i) } }
      return true
    }
    let img = autoreleasepool { Thumbs.square(Int(store.src[key / 4]), Thumbs.sides[key % 4]) }
    if let img { Smalls.keep(key / 4, img) }
    lock.lock()
    done.append((key, img))
    let post = !scheduled
    scheduled = true
    lock.unlock()
    if post { DispatchQueue.main.async { [weak self] in self?.drain() } }
    return true
  }

  /// A bounded batch per frame, so a burst never lands in a single one.
  private func drain() {
    lock.lock()
    let n = min(done.count, 16)
    let batch = Array(done.prefix(n))
    done.removeFirst(n)
    scheduled = !done.isEmpty
    let more = scheduled
    lock.unlock()
    for (key, img) in batch {
      live.remove(key)
      guard let img else { continue }
      if cache[key] == nil {
        cache[key] = img
        order.append(key)
        used += img.bytesPerRow * img.height
      }
      for l in listeners.values { l(key / 4) }
    }
    if used > budget { trim() }
    if more { DispatchQueue.main.asyncAfter(deadline: .now() + 0.006) { [weak self] in self?.drain() } }
  }

  private func trim() {
    var k = 0
    while used > budget * 3 / 4, k < order.count {
      let key = order[k]
      k += 1
      if let i = cache.removeValue(forKey: key) { used -= i.bytesPerRow * i.height }
    }
    order.removeFirst(k)
  }

  /// Centre square, decoded straight to the size and pixel format the compositor wants.
  static func square(_ src: Int, _ side: CGFloat) -> CGImage? {
    guard let img = Fixtures.image(Fixtures.url(src, big: side > 400), short: side) else { return nil }
    let s = Int(min(side, CGFloat(min(img.width, img.height))))
    guard let c = context(s, s) else { return nil }
    c.interpolationQuality = .medium
    let k = CGFloat(s) / CGFloat(min(img.width, img.height))
    let w = CGFloat(img.width) * k, h = CGFloat(img.height) * k
    c.draw(img, in: CGRect(x: (CGFloat(s) - w) / 2, y: (CGFloat(s) - h) / 2, width: w, height: h))
    return c.makeImage()
  }

  static let space = CGColorSpace(name: CGColorSpace.sRGB)!

  static func context(_ w: Int, _ h: Int) -> CGContext? {
    CGContext(
      data: nil, width: w, height: h, bitsPerComponent: 8, bytesPerRow: (w * 4 + 63) / 64 * 64, space: space,
      bitmapInfo: CGImageAlphaInfo.noneSkipFirst.rawValue | CGBitmapInfo.byteOrder32Little.rawValue
    )
  }
}

/// Small blurred placeholders, one per fixture.
enum Hashes {
  private static var cache: [Int: CGImage] = [:]
  static func get(_ src: Int) -> CGImage? {
    if let i = cache[src] { return i }
    guard let h = Fixtures.photos[src].hash, let full = ThumbHash.decode(h, 16) else { return nil }
    let s = min(full.width, full.height)
    let sq = full.cropping(to: CGRect(x: (full.width - s) / 2, y: (full.height - s) / 2, width: s, height: s)) ?? full
    cache[src] = sq
    return sq
  }
}

/// 64 px squares of photos seen lately, so another density starts from pictures and not from colours. Any thread.
enum Smalls {
  private static let cache: NSCache<NSNumber, CGImage> = {
    let c = NSCache<NSNumber, CGImage>()
    c.totalCostLimit = 64 << 20
    return c
  }()

  static func get(_ uid: Int) -> CGImage? { cache.object(forKey: NSNumber(value: uid)) }
  static func clear() { cache.removeAllObjects() }

  static func keep(_ uid: Int, _ img: CGImage) {
    if get(uid) != nil { return }
    var i = img
    if img.width > 70, let c = Thumbs.context(64, 64) {
      c.interpolationQuality = .low
      c.draw(img, in: CGRect(x: 0, y: 0, width: 64, height: 64))
      i = c.makeImage() ?? img
    }
    cache.setObject(i, forKey: NSNumber(value: uid), cost: i.bytesPerRow * i.height)
  }
}
