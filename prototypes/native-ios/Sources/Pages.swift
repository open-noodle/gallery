import IOSurface
import UIKit

/// A block of rows drawn into one surface. Dense levels show a handful of these instead of thousands of textures.
final class Page {
  let g: GridLayout, first: Int, until: Int, scale: Double
  /// Empty cells before the first photo.
  let skip: Int
  let rows: Int, width: Int, height: Int // pixels
  private let stride: Int

  // Guarded by Pages.lock.
  var soft: CGContext?
  var based = false
  var next = 0
  var left: Int
  var dirty = false
  var publishing = false
  var published = 0.0
  var dead = false
  var complete = false

  init(_ g: GridLayout, _ first: Int, _ until: Int, _ scale: Double, skip: Int) {
    self.skip = skip
    self.g = g
    self.first = first
    self.until = until
    self.scale = scale
    let n = until - first
    left = n
    rows = (n + skip + g.cols - 1) / g.cols
    width = Int((Double(g.cols) * g.pitch * scale).rounded(.up))
    height = Int((Double(rows) * g.pitch * scale).rounded(.up))
    // Photos arrive scattered over the page, so a screen dissolves in rather than filling block by block.
    var s = max(1, Int(Double(n) * 0.618))
    func gcd(_ a: Int, _ b: Int) -> Int { b == 0 ? a : gcd(b, a % b) }
    while gcd(s, n) != 1 { s += 1 }
    stride = s
  }

  func item(_ k: Int) -> Int { first + (k * stride) % (until - first) }

  /// One pixel per photo, ready at once, drawn scaled up until the page itself arrives.
  lazy var tiny: CGImage? = {
    var px = [UInt32](repeating: 0, count: g.cols * rows)
    let empty = UInt32(0)
    for v in 0..<px.count {
      let k = (g.rtl ? v - v % g.cols + g.cols - 1 - v % g.cols : v) - skip
      px[v] = k >= 0 && first + k < until ? 0xFF00_0000 | g.lib.color[first + k] : empty
    }
    let w = g.cols, h = rows
    return px.withUnsafeMutableBytes {
      CGContext(
        data: $0.baseAddress, width: w, height: h, bitsPerComponent: 8, bytesPerRow: w * 4, space: Thumbs.space,
        bitmapInfo: CGImageAlphaInfo.premultipliedFirst.rawValue | CGBitmapInfo.byteOrder32Little.rawValue
      )?.makeImage()
    }
  }()

  func rect(_ i: Int) -> CGRect {
    let k = i - first + skip
    return CGRect(x: g.x(k % g.cols) * scale, y: Double(k / g.cols) * g.pitch * scale, width: g.cell * scale, height: g.cell * scale)
  }
}

/// Fills pages on worker threads and publishes them as IOSurfaces, which the compositor shows without copying.
final class Pages {
  static let fade = Motion.pageFade
  private let lock = NSCondition()
  private var wanted: [Page] = []
  private var onScreen = 0
  private var paused = false
  private var open = true
  private var holdFlag = false
  var background: RGB = 0xFFFFFF
  var publish: (Page, IOSurface) -> Void = { _, _ in }

  init() {
    for _ in 0..<max(3, ProcessInfo.processInfo.activeProcessorCount - 2) {
      let t = Thread { [weak self] in
        while self?.work() == true {}
      }
      t.qualityOfService = .userInitiated
      t.start()
    }
  }

  deinit { close() }

  func close() {
    lock.lock()
    open = false
    lock.broadcast()
    lock.unlock()
  }

  var hold = false {
    didSet {
      lock.lock()
      holdFlag = hold
      lock.broadcast()
      lock.unlock()
    }
  }

  static func rowsPerPage(_ g: GridLayout) -> Int { max(2, Int(170 / g.pitch)) }

  /// Main thread: what is on screen first, then the margin. `fast` means nobody can read it yet.
  func want(_ list: [Page], _ visible: Int, _ fast: Bool) {
    lock.lock()
    wanted = list
    onScreen = visible
    paused = fast
    lock.broadcast()
    lock.unlock()
  }

  func drop(_ p: Page) {
    lock.lock()
    p.dead = true
    p.soft = nil
    lock.unlock()
  }

  private enum Job { case base(Page), item(Page, Int), publish(Page) }

  private func pick() -> Job? {
    let now = CACurrentMediaTime()
    for p in wanted where !p.publishing && p.dirty && (p.left == 0 || now - p.published > Pages.fade) {
      p.publishing = true
      p.dirty = false
      return .publish(p)
    }
    if paused || holdFlag { return nil }
    for p in wanted where !p.based && p.soft == nil && !p.complete && !p.dead {
      p.soft = Thumbs.context(p.width, p.height)
      return .base(p)
    }
    // The page furthest behind goes first, so the whole screen advances together; the margin waits for it.
    var best: Page?
    var least = 2.0
    for (k, p) in wanted.enumerated() {
      let n = p.until - p.first
      let done = Double(p.next) / Double(n) + (k < onScreen ? 0 : 1)
      if p.based && p.next < n && done < least && !p.dead {
        least = done
        best = p
      }
    }
    guard let b = best else { return nil }
    let i = b.item(b.next)
    b.next += 1
    return .item(b, i)
  }

  private func work() -> Bool {
    lock.lock()
    var job: Job?
    while open {
      job = pick()
      if job != nil { break }
      if wanted.contains(where: { $0.dirty }) { lock.wait(until: Date(timeIntervalSinceNow: 0.04)) } else { lock.wait() }
    }
    let go = open
    lock.unlock()
    guard go, let job else { return false }
    autoreleasepool { run(job) }
    return true
  }

  private func run(_ job: Job) {
    switch job {
    case .base(let p):
      var known = 0
      lock.lock()
      let c = p.soft
      lock.unlock()
      if let c {
        c.setFillColor(UIColor(rgb: background).cgColor)
        c.fill(CGRect(x: 0, y: 0, width: p.width, height: p.height))
        for i in p.first..<p.until {
          if let s = Smalls.get(p.g.lib.uid(i)) {
            blit(s, c, p.rect(i), p)
            known += 1
            continue
          }
          c.setFillColor(UIColor(rgb: p.g.lib.color[i]).cgColor)
          c.fill(flip(p, p.rect(i)))
        }
      }
      lock.lock()
      p.based = true
      // Worth showing at once when any of it is already pictures.
      p.published = CACurrentMediaTime() - (known > 0 ? Pages.fade * 2 : Pages.fade / 2)
      if known > 0 { p.dirty = true }
      lock.broadcast()
      lock.unlock()
    case .item(let p, let i):
      let l = p.g.lib
      let mode = Proto.shared.mode
      var img: CGImage?
      if mode != .loading && !(mode == .offline && l.store.held(l.uid(i)) == 0) {
        img = Thumbs.square(l.src(i), CGFloat((p.g.cell * p.scale).rounded(.up)))
      }
      lock.lock()
      let c = p.dead ? nil : p.soft
      lock.unlock()
      // Cells never overlap, so different cells of one page need no lock.
      if let img { Smalls.keep(l.uid(i), img) }
      if let c, let img { blit(img, c, p.rect(i), p) }
      lock.lock()
      p.left -= 1
      p.dirty = true
      if p.left == 0 { lock.broadcast() }
      lock.unlock()
    case .publish(let p):
      lock.lock()
      let c = p.soft
      let last = p.left == 0
      lock.unlock()
      let s = c.flatMap { surface($0) }
      lock.lock()
      p.publishing = false
      p.published = CACurrentMediaTime()
      if last {
        p.complete = true
        p.soft = nil
      }
      let dead = p.dead
      lock.unlock()
      if let s, !dead { DispatchQueue.main.async { self.publish(p, s) } }
    }
  }

  private func flip(_ p: Page, _ r: CGRect) -> CGRect { CGRect(x: r.minX, y: CGFloat(p.height) - r.maxY, width: r.width, height: r.height) }

  /// Copies pixels straight into the page: CGContext state is shared, its memory is not.
  private func blit(_ img: CGImage, _ c: CGContext, _ r: CGRect, _ p: Page) {
    let x0 = Int(r.minX.rounded()), y0 = Int(r.minY.rounded())
    let w = min(Int(r.maxX.rounded()), p.width) - x0, h = min(Int(r.maxY.rounded()), p.height) - y0
    guard w > 0, h > 0, let tmp = Thumbs.context(w, h), let dst = c.data else { return }
    tmp.interpolationQuality = .medium
    tmp.draw(img, in: CGRect(x: 0, y: 0, width: w, height: h))
    guard let src = tmp.data else { return }
    for y in 0..<h { memcpy(dst + (y0 + y) * c.bytesPerRow + x0 * 4, src + y * tmp.bytesPerRow, w * 4) }
  }

  private func surface(_ c: CGContext) -> IOSurface? {
    guard let s = IOSurface(properties: [
      .width: c.width, .height: c.height, .bytesPerElement: 4, .pixelFormat: 0x4247_5241, // BGRA
    ]), let src = c.data else { return nil }
    s.lock(options: [], seed: nil)
    for y in 0..<c.height { memcpy(s.baseAddress + y * s.bytesPerRow, src + y * c.bytesPerRow, c.width * 4) }
    s.unlock(options: [], seed: nil)
    return s
  }
}
