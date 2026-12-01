import CoreGraphics
import CoreModel
import Foundation

/// The three sizes of square a tile asks for, in pixels.
public enum ThumbTier: Int, CaseIterable, Hashable, Sendable {
  case low, middle, high
  public var side: Int { [120, 320, 720][rawValue] }
}

public enum ThumbAnswer: @unchecked Sendable {
  case image(CGImage)
  /// Being fetched. `Thumbs.ready` says when to ask again.
  case pending
  /// Not now: no server, no permission, cannot be decoded. Asked again after `Thumbs.retry`.
  case unavailable
}

/// Where squares come from: the fixtures of the benchmark, later PhotoKit and the server.
public protocol ThumbnailSource: AnyObject, Sendable {
  /// The center square of a photo, `side` pixels or what it has. On a worker: may decode, must not wait for a network.
  func square(_ key: RowKey, side: Int) -> ThumbAnswer
  /// Nobody waits for it any more.
  func cancel(_ key: RowKey, side: Int)
  /// Its thumbhash, at once or not at all. Main thread.
  func hash(_ key: RowKey) -> [UInt8]?
  /// The whole picture, its shorter side `short` pixels or what it has.
  func picture(_ key: RowKey, short: Int) async -> CGImage?
}

extension ThumbnailSource {
  public func cancel(_ key: RowKey, side: Int) {}
}

/// Square thumbnails for the large levels, loaded off the main thread and kept by the photo's key, never by its position.
/// Newest request first; what scrolled away is dropped.
@MainActor
public final class Thumbs {
  public nonisolated static let budget = 192 << 20
  public nonisolated let source: any ThumbnailSource
  public nonisolated let smalls: SmallSquares
  public nonisolated let covers: Covers
  private nonisolated let queue: ThumbQueue

  private struct Slot: Hashable {
    let key: RowKey
    let tier: ThumbTier
  }

  private var cache: [Slot: CGImage] = [:]
  private var order: [Slot] = []
  public private(set) var bytes = 0
  private var listeners: [ObjectIdentifier: (RowKey) -> Void] = [:]
  private var waiting: [ObjectIdentifier: (RowKey?) -> Void] = [:]
  private var live = Set<ThumbJob>()
  private var failed = Set<ThumbJob>()
  private var hashes: [RowKey: CGImage] = [:]
  private var hashOrder: [RowKey] = []

  public init(_ source: any ThumbnailSource, smalls: SmallSquares = SmallSquares(), workers: Int = 4) {
    self.source = source
    self.smalls = smalls
    covers = Covers(source)
    queue = ThumbQueue(source, smalls)
    queue.deliver = { [weak self] in
      DispatchQueue.main.async { MainActor.assumeIsolated { self?.drain() } }
    }
    queue.start(workers)
  }

  // The workers keep the queue, not this, so it ends when its owner lets it go.
  deinit { queue.close() }

  public func close() { queue.close() }

  /// While a page flies in, nothing is decoded.
  public var hold = false { didSet { queue.hold(hold) } }

  public func listen(_ o: AnyObject, _ f: ((RowKey) -> Void)?) { listeners[ObjectIdentifier(o)] = f }
  /// Told when something that was pending or unavailable may work now; nil is everything.
  public func onReady(_ o: AnyObject, _ f: ((RowKey?) -> Void)?) { waiting[ObjectIdentifier(o)] = f }

  public func get(_ key: RowKey, _ tier: ThumbTier) -> CGImage? { cache[Slot(key: key, tier: tier)] }

  /// Sharpest picture already in memory.
  public func best(_ key: RowKey) -> CGImage? { get(key, .high) ?? get(key, .middle) ?? get(key, .low) }

  /// Small blurred placeholder.
  public func placeholder(_ key: RowKey) -> CGImage? {
    if let i = hashes[key] { return i }
    guard let h = source.hash(key), let full = ThumbHash.decode(h, 16) else { return nil }
    let s = min(full.width, full.height)
    let square = full.cropping(to: CGRect(x: (full.width - s) / 2, y: (full.height - s) / 2, width: s, height: s)) ?? full
    hashes[key] = square
    hashOrder.append(key)
    // A few screens of the largest cells. The oldest go a screen at a time, not all in one frame.
    if hashOrder.count > 600 {
      for k in hashOrder.prefix(40) { hashes[k] = nil }
      hashOrder.removeFirst(40)
    }
    return square
  }

  public func request(_ key: RowKey, _ tier: ThumbTier) {
    let job = ThumbJob(key: key, side: tier.side)
    if live.contains(job) || failed.contains(job) || get(key, tier) != nil { return }
    live.insert(job)
    queue.add(job)
  }

  public func cancel(_ key: RowKey, _ tier: ThumbTier) {
    let job = ThumbJob(key: key, side: tier.side)
    guard live.remove(job) != nil else { return }
    queue.cancel(job)
    source.cancel(key, side: job.side)
  }

  /// Replaces what is loaded ahead of the scroll.
  public func prefetch(_ keys: [RowKey], _ tier: ThumbTier) {
    queue.ahead(
      keys.lazy.filter { self.get($0, tier) == nil }.map { ThumbJob(key: $0, side: tier.side) }.filter {
        !self.live.contains($0) && !self.failed.contains($0)
      })
  }

  /// Small squares of photos the next density would show, the first of them first. Only when there is nothing else to do.
  public func prepare(_ keys: [RowKey]) { queue.idle(keys) }

  /// A pending square can be asked for again.
  public nonisolated func ready(_ key: RowKey) {
    DispatchQueue.main.async { MainActor.assumeIsolated { self.again(key) } }
  }

  /// What was unavailable may not be any more.
  public func retry() {
    failed.removeAll()
    again(nil)
  }

  private func again(_ key: RowKey?) {
    if let key {
      for t in ThumbTier.allCases {
        let job = ThumbJob(key: key, side: t.side)
        failed.remove(job)
        if live.contains(job) { queue.add(job) }
      }
    } else {
      for job in live { queue.add(job) }
    }
    for w in waiting.values { w(key) }
  }

  /// The photo itself changed, for example in the editor.
  public func invalidate(_ key: RowKey) {
    for t in ThumbTier.allCases {
      cancel(key, t)
      let slot = Slot(key: key, tier: t)
      if let i = cache.removeValue(forKey: slot) { bytes -= i.bytesPerRow * i.height }
      failed.remove(ThumbJob(key: key, side: t.side))
    }
    order.removeAll { $0.key == key }
    hashes[key] = nil
    smalls.drop(key)
    for l in listeners.values { l(key) }
  }

  /// A memory warning, or the app went to the background.
  public func release() {
    cache = [:]
    order = []
    bytes = 0
    hashes = [:]
    hashOrder = []
    smalls.clear()
    covers.clear()
  }

  /// A bounded batch per frame, so a burst never lands in a single one.
  private func drain() {
    let (batch, more) = queue.take(16)
    for done in batch {
      switch done.answer {
      case .pending: continue
      case .unavailable:
        live.remove(done.job)
        failed.insert(done.job)
      case .image(let img):
        live.remove(done.job)
        guard let tier = ThumbTier.allCases.first(where: { $0.side == done.job.side }) else { continue }
        let slot = Slot(key: done.job.key, tier: tier)
        if cache[slot] == nil {
          cache[slot] = img
          order.append(slot)
          bytes += img.bytesPerRow * img.height
        }
        for l in listeners.values { l(done.job.key) }
      }
    }
    if bytes > Thumbs.budget { trim() }
    if more {
      DispatchQueue.main.asyncAfter(deadline: .now() + 0.006) { [weak self] in MainActor.assumeIsolated { self?.drain() } }
    }
  }

  private func trim() {
    var k = 0
    while bytes > Thumbs.budget * 3 / 4, k < order.count {
      if let i = cache.removeValue(forKey: order[k]) { bytes -= i.bytesPerRow * i.height }
      k += 1
    }
    order.removeFirst(k)
  }
}

struct ThumbJob: Hashable, Sendable {
  let key: RowKey
  let side: Int
}

/// The workers and what waits for them. Everything is behind the one lock.
private final class ThumbQueue: @unchecked Sendable {
  private let source: any ThumbnailSource
  private let smalls: SmallSquares
  private let lock = NSCondition()
  private var jobs: [ThumbJob] = []
  private var wanted = Set<ThumbJob>()
  private var ahead: [ThumbJob] = []
  private var idle: [RowKey] = []
  private var done: [(job: ThumbJob, answer: ThumbAnswer)] = []
  private var scheduled = false
  private var open = true
  private var held = false
  /// Set once, before the workers start.
  var deliver: @Sendable () -> Void = {}

  init(_ source: any ThumbnailSource, _ smalls: SmallSquares) {
    self.source = source
    self.smalls = smalls
  }

  func start(_ workers: Int) {
    for _ in 0..<workers {
      let t = Thread { while self.work() {} }
      t.qualityOfService = .userInitiated
      t.start()
    }
  }

  private func locked(_ f: () -> Void) {
    lock.lock()
    f()
    lock.broadcast()
    lock.unlock()
  }

  func close() { locked { open = false } }
  func hold(_ on: Bool) { locked { held = on } }
  func add(_ j: ThumbJob) {
    locked {
      wanted.insert(j)
      jobs.append(j)
    }
  }

  func cancel(_ j: ThumbJob) { locked { wanted.remove(j) } }
  func ahead(_ list: [ThumbJob]) { locked { ahead = list } }
  func idle(_ list: [RowKey]) { locked { idle = list.reversed() } }

  func take(_ n: Int) -> ([(job: ThumbJob, answer: ThumbAnswer)], Bool) {
    lock.lock()
    defer { lock.unlock() }
    let batch = Array(done.prefix(n))
    done.removeFirst(batch.count)
    scheduled = !done.isEmpty
    return (batch, scheduled)
  }

  /// One step of a worker. False ends it.
  private func work() -> Bool {
    var job: ThumbJob?, small: RowKey?
    lock.lock()
    while open {
      if !held {
        while let j = jobs.popLast() {
          if wanted.remove(j) != nil {
            job = j
            break
          }
        }
        if job == nil, !ahead.isEmpty { job = ahead.removeFirst() }
        if job != nil { break }
        if let k = idle.popLast() {
          small = k
          break
        }
      }
      lock.wait()
    }
    let go = open
    lock.unlock()
    guard go else { return false }
    if let small {
      autoreleasepool {
        if !smalls.has(small), case .image(let i) = source.square(small, side: SmallSquares.side) { smalls.keep(small, i) }
      }
    }
    guard let job else { return true }
    let answer = autoreleasepool { source.square(job.key, side: job.side) }
    if case .image(let i) = answer { smalls.keep(job.key, i) }
    lock.lock()
    done.append((job, answer))
    let post = !scheduled
    scheduled = true
    lock.unlock()
    if post { deliver() }
    return true
  }
}
