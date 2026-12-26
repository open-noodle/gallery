import CoreGraphics
import CoreModel
import Foundation
import GalleryImages
import IOSurface
import QuartzCore
import UIMotion

/// A block of rows drawn into one surface. Dense levels show a handful of these instead of thousands of textures. It holds
/// the keys it shows, so it stays right when the list around it changes.
final class Page {
  let keys: [RowKey]
  let colors: [UInt32]
  /// Empty cells before the first photo.
  let skip: Int
  let cols: Int, pitch: Double, cell: Double, rtl: Bool, scale: Double
  let rows: Int, width: Int, height: Int // pixels
  private let stride: Int

  // Guarded by Pages.lock.
  fileprivate var soft: CGContext?
  fileprivate var based = false
  fileprivate var next = 0
  fileprivate var left: Int
  /// Cells whose picture is still being fetched, to be drawn when it is there.
  fileprivate var waiting = Set<Int>()
  fileprivate var retry: [Int] = []
  /// Cells there was no picture for.
  fileprivate var failed = Set<Int>()
  /// Everything may work again, said while it was being published.
  fileprivate var isDue = false
  fileprivate var dirty = false
  fileprivate var publishing = false
  fileprivate var published = 0.0
  fileprivate var dead = false
  fileprivate(set) var complete = false

  init(_ g: GridLayout, _ span: GridLayout.PageSpan, _ scale: Double) {
    keys = (span.first..<span.until).map { g.index.key($0) }
    colors = (span.first..<span.until).map { g.index.color($0) }
    skip = span.skip
    cols = g.cols
    pitch = g.pitch
    cell = g.cell
    rtl = g.rtl
    self.scale = scale
    let n = keys.count
    left = n
    rows = (n + skip + g.cols - 1) / g.cols
    width = Int((Double(g.cols) * g.pitch * scale).rounded(.up))
    height = Int((Double(rows) * g.pitch * scale).rounded(.up))
    // Photos arrive scattered over the page, so a screen dissolves in rather than filling block by block.
    var s = max(1, Int(Double(n) * 0.618))
    func gcd(_ a: Int, _ b: Int) -> Int { b == 0 ? a : gcd(b, a % b) }
    while gcd(s, max(1, n)) != 1 { s += 1 }
    stride = s
  }

  fileprivate func item(_ k: Int) -> Int { (k * stride) % keys.count }

  /// Of the square a cell asks for, in pixels.
  var side: Int { Int((cell * scale).rounded(.up)) }

  /// One pixel per photo, ready at once, drawn scaled up until the page itself arrives.
  lazy var tiny: CGImage? = {
    var px = [UInt32](repeating: 0, count: cols * rows)
    for v in 0..<px.count {
      let k = (rtl ? v - v % cols + cols - 1 - v % cols : v) - skip
      px[v] = k >= 0 && k < colors.count ? 0xFF00_0000 | colors[k] : 0
    }
    return Bitmap.image(&px, cols, rows, alpha: true)
  }()

  /// In pixels, from the page's top left. Cells by their place in the page.
  func rect(_ n: Int) -> CGRect {
    let k = n + skip, c = k % cols
    return CGRect(
      x: Double(rtl ? cols - 1 - c : c) * pitch * scale, y: Double(k / cols) * pitch * scale, width: cell * scale,
      height: cell * scale)
  }

  /// The whole pixels of a cell. Where photos touch, one ends where the next one starts, and the last row goes on to the
  /// page's own end, which is less than a pixel further: what is behind would show there as a line.
  func pixels(_ n: Int) -> (x: Int, y: Int, width: Int, height: Int) {
    let r = rect(n), isLast = pitch == cell && (n + skip) / cols == rows - 1
    let x = Int(r.minX.rounded()), y = Int(r.minY.rounded())
    return (x, y, min(Int(r.maxX.rounded()), width) - x, (isLast ? height : min(Int(r.maxY.rounded()), height)) - y)
  }

  /// The very same pictures in the same cells.
  func shows(_ index: TimelineIndex, _ span: GridLayout.PageSpan) -> Bool {
    guard span.until - span.first == keys.count, span.skip == skip else { return false }
    for n in keys.indices where index.key(span.first + n) != keys[n] { return false }
    return true
  }
}

/// Fills pages on worker threads and publishes them as IOSurfaces, which the compositor shows without copying. The workers
/// keep it until it is closed.
final class Pages: @unchecked Sendable {
  private let thumbs: Thumbs
  private let source: any ThumbnailSource
  private let smalls: SmallSquares
  private let lock = NSCondition()
  private var wanted: [Page] = []
  private var onScreen = 0
  private var paused = false
  private var open = true
  private var held = false
  /// How often something was said to be ready.
  private var signals = 0
  private var paper: UInt32 = 0xFFFFFF
  /// Main thread. Set before anything is wanted.
  var publish: (Page, IOSurface) -> Void = { _, _ in }

  @MainActor init(_ thumbs: Thumbs) {
    self.thumbs = thumbs
    source = thumbs.source
    smalls = thumbs.smalls
    for _ in 0..<max(3, ProcessInfo.processInfo.activeProcessorCount - 2) {
      let t = Thread { while self.work() {} }
      t.qualityOfService = .userInitiated
      t.start()
    }
    thumbs.onReady(self) { [weak self] in self?.again($0) }
  }

  private func locked(_ f: () -> Void) {
    lock.lock()
    f()
    lock.broadcast()
    lock.unlock()
  }

  func close() { locked { open = false } }
  func hold(_ on: Bool) { locked { held = on } }
  func background(_ rgb: UInt32) { locked { paper = rgb } }

  /// Main thread, with every frame: what is on screen first, then the margin. `fast` means nobody can read it yet.
  func want(_ list: [Page], _ visible: Int, _ fast: Bool) {
    lock.lock()
    // Called every frame: only a change wakes the workers.
    let same = visible == onScreen && list.count == wanted.count && zip(list, wanted).allSatisfy { $0 === $1 }
    if !same || fast != paused {
      wanted = list
      onScreen = visible
      paused = fast
      lock.broadcast()
    }
    lock.unlock()
    if !same {
      let pages = list.enumerated().map { ThumbPage(keys: $1.keys, side: $1.side, isOnScreen: $0 < visible) }
      MainActor.assumeIsolated { thumbs.look(at: pages) }
    }
  }

  func drop(_ p: Page) {
    var waited: [RowKey] = []
    locked {
      p.dead = true
      p.soft = nil
      waited = p.waiting.map { p.keys[$0] }
      p.waiting = []
      wanted.removeAll { $0 === p }
    }
    for key in waited { source.cancel(key, side: p.side) }
  }

  func done(_ p: Page) -> Bool {
    lock.lock()
    defer { lock.unlock() }
    return p.complete
  }

  private func again(_ keys: Set<RowKey>?) {
    locked {
      signals += 1
      for p in wanted {
        let now = p.waiting.filter { keys?.contains(p.keys[$0]) ?? true }
        p.waiting.subtract(now)
        // The first of the page is taken from the end.
        p.retry = (p.retry + now).sorted(by: >)
        guard keys == nil else { continue }
        if p.publishing { p.isDue = true } else { restart(p) }
      }
    }
  }

  /// In the lock. Cells that failed are drawn again. What a page was drawn in is gone when it was finished, so it starts again,
  /// from the pictures it has.
  private func restart(_ p: Page) {
    guard !p.failed.isEmpty, !p.dead else { return }
    if p.complete {
      p.complete = false
      p.based = false
      p.next = 0
      p.left = p.keys.count
    } else {
      p.left += p.failed.count
      p.retry += p.failed
    }
    p.failed = []
  }

  private enum Job { case base(Page), cell(Page, Int), publish(Page) }

  private func pick() -> Job? {
    let now = CACurrentMediaTime()
    for p in wanted where !p.publishing && p.dirty && (p.left == 0 || now - p.published > Motion.pageFade) {
      p.publishing = true
      p.dirty = false
      return .publish(p)
    }
    if paused || held { return nil }
    for p in wanted where !p.based && p.soft == nil && !p.complete && !p.dead {
      p.soft = Bitmap.context(p.width, p.height)
      return .base(p)
    }
    return cell(of: wanted.prefix(onScreen)) ?? cell(of: wanted.dropFirst(onScreen))
  }

  /// The page furthest behind goes first, so the whole screen advances together; the margin waits for it.
  private func cell(of pages: ArraySlice<Page>) -> Job? {
    var best: Page?
    var least = 2.0
    for p in pages where p.based && !p.dead {
      if !p.retry.isEmpty { return .cell(p, p.retry.removeLast()) }
      let done = Double(p.next) / Double(p.keys.count)
      if p.next < p.keys.count && done < least {
        least = done
        best = p
      }
    }
    guard let b = best else { return nil }
    let n = b.item(b.next)
    b.next += 1
    return .cell(b, n)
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
      let c = p.soft, paper = paper
      lock.unlock()
      if let c {
        c.setFillColor(Pages.color(paper))
        c.fill(CGRect(x: 0, y: 0, width: p.width, height: p.height))
        for n in p.keys.indices {
          if let s = smalls.get(p.keys[n]) {
            blit(s, c, p.pixels(n))
            known += 1
            continue
          }
          c.setFillColor(Pages.color(p.colors[n]))
          let r = p.pixels(n)
          c.fill(CGRect(x: r.x, y: p.height - r.y - r.height, width: r.width, height: r.height))
        }
      }
      locked {
        p.based = true
        // Worth showing at once when any of it is already pictures.
        p.published = CACurrentMediaTime() - (known > 0 ? Motion.pageFade * 2 : Motion.pageFade / 2)
        if known > 0 { p.dirty = true }
      }
    case .cell(let p, let n):
      let key = p.keys[n], side = p.side
      lock.lock()
      let before = signals
      lock.unlock()
      let answer = source.square(key, side: side)
      lock.lock()
      let c = p.dead ? nil : p.soft
      if case .pending = answer, !p.dead {
        // Its place is kept: the page counts as drawn when every other cell is, and takes this one when it comes.
        // Unless its word came while it was asked for.
        if signals == before { p.waiting.insert(n) } else { p.retry.append(n) }
        lock.unlock()
        return
      }
      lock.unlock()
      // Cells never overlap, so different cells of one page need no lock.
      if case .image(let img) = answer {
        smalls.keep(key, img)
        if let c { blit(img, c, p.pixels(n)) }
      }
      var isMissing = false
      if case .unavailable = answer { isMissing = true }
      locked {
        if isMissing { p.failed.insert(n) }
        p.left -= 1
        p.dirty = true
      }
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
      if p.isDue {
        p.isDue = false
        restart(p)
        lock.broadcast()
      }
      let dead = p.dead
      lock.unlock()
      if let s, !dead {
        nonisolated(unsafe) let page = p
        DispatchQueue.main.async { self.publish(page, s) }
      }
    }
  }

  private static func color(_ rgb: UInt32) -> CGColor {
    CGColor(
      srgbRed: CGFloat((rgb >> 16) & 255) / 255, green: CGFloat((rgb >> 8) & 255) / 255, blue: CGFloat(rgb & 255) / 255, alpha: 1)
  }

  /// Copies pixels straight into the page: CGContext state is shared, its memory is not.
  private func blit(_ img: CGImage, _ c: CGContext, _ r: (x: Int, y: Int, width: Int, height: Int)) {
    let x0 = r.x, y0 = r.y, w = r.width, h = r.height
    guard w > 0, h > 0, let tmp = Bitmap.context(w, h), let dst = c.data else { return }
    tmp.interpolationQuality = .medium
    tmp.draw(img, in: CGRect(x: 0, y: 0, width: w, height: h))
    guard let src = tmp.data else { return }
    for y in 0..<h { memcpy(dst + (y0 + y) * c.bytesPerRow + x0 * 4, src + y * tmp.bytesPerRow, w * 4) }
  }

  private func surface(_ c: CGContext) -> IOSurface? {
    guard
      let s = IOSurface(properties: [
        .width: c.width, .height: c.height, .bytesPerElement: 4, .pixelFormat: 0x4247_5241 // BGRA
      ]), let src = c.data
    else { return nil }
    s.lock(options: [], seed: nil)
    for y in 0..<c.height { memcpy(s.baseAddress + y * s.bytesPerRow, src + y * c.bytesPerRow, c.width * 4) }
    s.unlock(options: [], seed: nil)
    return s
  }
}
