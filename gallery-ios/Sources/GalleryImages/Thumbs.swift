import CoreGraphics
import CoreModel
import Foundation

/// The three sizes of square a tile asks for, in pixels.
public enum ThumbTier: Int, CaseIterable, Hashable, Sendable {
  case low, middle, high
  public var side: Int { [120, 320, 720][rawValue] }
  static func of(_ side: Int) -> ThumbTier? { allCases.first { $0.side == side } }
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
  /// What is on screen, in the order it is read, and what may be next. Only says what comes first: what is wanted is asked for.
  func order(_ screen: [ThumbJob], then: [ThumbJob])
  /// Its thumbhash, at once or not at all. Main thread.
  func hash(_ key: RowKey) -> [UInt8]?
  /// The whole picture, its shorter side `short` pixels or what it has.
  func picture(_ key: RowKey, short: Int) async -> CGImage?
}

extension ThumbnailSource {
  public func cancel(_ key: RowKey, side: Int) {}
  public func order(_ screen: [ThumbJob], then: [ThumbJob]) {}
}

/// Square thumbnails for the large levels, loaded off the main thread and kept by the photo's key, never by its position. What is
/// on screen first, as it is read, then what was asked for last; what scrolled away is dropped.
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
  private var waiting: [ObjectIdentifier: (Set<RowKey>?) -> Void] = [:]
  private var live = Set<ThumbJob>()
  private var screen: [ThumbJob] = []
  private var ahead: [ThumbJob] = []
  private var isAhead = Set<ThumbJob>()
  private var pages: [ThumbPage] = []
  private nonisolated let ordering = DispatchQueue(label: "thumbs.order", qos: .userInteractive)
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
  public func onReady(_ o: AnyObject, _ f: ((Set<RowKey>?) -> Void)?) { waiting[ObjectIdentifier(o)] = f }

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

  public func request(_ key: RowKey, _ tier: ThumbTier) { request(CollectionOfOne(ThumbJob(key: key, side: tier.side))) }

  /// All at once, or the first of them would be taken before the others are known.
  public func request(_ jobs: some Sequence<ThumbJob>) {
    var new: [ThumbJob] = []
    for job in jobs where !live.contains(job) && !failed.contains(job) && !has(job) {
      live.insert(job)
      new.append(job)
    }
    queue.add(new)
  }

  public func cancel(_ key: RowKey, _ tier: ThumbTier) {
    let job = ThumbJob(key: key, side: tier.side)
    guard live.remove(job) != nil else { return }
    queue.cancel(job)
    source.cancel(key, side: job.side)
  }

  /// What is on screen now, in the order it is read. Whenever that is something else, not with every frame.
  public func look(at list: [ThumbJob]) {
    screen = list
    queue.order(list)
    tellOrder()
  }

  /// The same for pages, which ask for their cells themselves.
  public func look(at list: [ThumbPage]) {
    pages = list
    tellOrder()
  }

  /// A dense screen is thousands of cells, which are not put in order on the main thread.
  private func tellOrder() {
    let source = source, screen = screen, ahead = ahead, pages = pages
    if pages.isEmpty { return ordering.sync { source.order(screen, then: ahead) } }
    ordering.async {
      let cells = pages.filter(\.isOnScreen).flatMap(\.jobs), next = pages.filter { !$0.isOnScreen }.flatMap(\.jobs)
      source.order(screen + cells, then: ahead + next)
    }
  }

  /// Replaces what is loaded ahead of the scroll.
  public func prefetch(_ keys: [RowKey], _ tier: ThumbTier) {
    let before = isAhead
    ahead = keys.map { ThumbJob(key: $0, side: tier.side) }.filter { !live.contains($0) && !failed.contains($0) && !has($0) }
    isAhead = Set(ahead)
    // Told first: a worker takes what the queue was given at once, and on a busy Mac asked for one before the source knew it.
    tellOrder()
    queue.ahead(ahead)
    // What was ahead and no longer is holds no place.
    for job in before where !isAhead.contains(job) && !live.contains(job) && !has(job) { source.cancel(job.key, side: job.side) }
  }

  private func has(_ job: ThumbJob) -> Bool { ThumbTier.of(job.side).map { get(job.key, $0) != nil } ?? false }

  /// Small squares of photos the next density would show, the first of them first. Only when there is nothing else to do.
  public func prepare(_ keys: [RowKey]) { queue.idle(keys) }

  /// Pending squares can be asked for again.
  public nonisolated func ready(_ keys: Set<RowKey>) {
    DispatchQueue.main.async { MainActor.assumeIsolated { self.again(keys) } }
  }

  /// How many are asked for and not there yet.
  var waits: Int { live.count }

  /// What was unavailable may not be any more.
  public func retry() {
    failed.removeAll()
    again(nil)
  }

  // All at once, or the first of them told would be the first fetched, wherever it is.
  private func again(_ keys: Set<RowKey>?) {
    if let keys { failed = failed.filter { !keys.contains($0.key) } }
    queue.add(Array(live.filter { keys?.contains($0.key) ?? true }))
    queue.ahead(again: ahead.filter { keys?.contains($0.key) ?? true })
    for w in waiting.values { w(keys) }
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
        guard let tier = ThumbTier.of(done.job.side) else { continue }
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

/// One photo in one size.
public struct ThumbJob: Hashable, Sendable {
  public let key: RowKey
  public let side: Int
  public init(key: RowKey, side: Int) {
    self.key = key
    self.side = side
  }
}

/// Cells of one size that are drawn as one, in the order they are read.
public struct ThumbPage: Sendable {
  public let keys: [RowKey]
  public let side: Int
  public let isOnScreen: Bool
  public init(keys: [RowKey], side: Int, isOnScreen: Bool) {
    self.keys = keys
    self.side = side
    self.isOnScreen = isOnScreen
  }

  var jobs: [ThumbJob] { keys.map { ThumbJob(key: $0, side: side) } }
}

/// What waits, best first: what has a place in the order by its place, the rest newest first. Adding and taking cost next to nothing,
/// a new order as much as it is long.
struct Line<Item: Hashable> {
  private(set) var isWaiting = Set<Item>()
  /// Newest last, also what has a place, and what no longer waits.
  private var newest: [Item] = []
  private var list: [Item] = []
  private var rank: [Item: Int] = [:]
  /// Nothing before it waits.
  private var from = 0

  func rank(_ item: Item) -> Int? { rank[item] }
  var count: Int { isWaiting.count }

  mutating func order(_ list: [Item]) {
    self.list = list
    rank = Dictionary(zip(list, 0...), uniquingKeysWith: min)
    from = 0
  }

  mutating func add(_ item: Item) {
    if isWaiting.insert(item).inserted || rank[item] == nil { newest.append(item) }
    if let rank = rank[item] { from = min(from, rank) }
    if newest.count > isWaiting.count * 2 + 64 { tidy() }
  }

  mutating func remove(_ item: Item) { isWaiting.remove(item) }

  /// The best of them.
  var best: Item? {
    mutating get {
      while from < list.count {
        if isWaiting.contains(list[from]) { return list[from] }
        from += 1
      }
      while let last = newest.last {
        if isWaiting.contains(last) { return last }
        newest.removeLast()
      }
      return nil
    }
  }

  mutating func take() -> Item? {
    guard let best else { return nil }
    isWaiting.remove(best)
    return best
  }

  /// Leaves at most `most` that have no place, the newest, and returns the others.
  mutating func drop(beyond most: Int) -> [Item] {
    var left = most, dropped: [Item] = []
    tidy()
    for item in newest.reversed() where rank[item] == nil {
      if left > 0 {
        left -= 1
      } else {
        isWaiting.remove(item)
        dropped.append(item)
      }
    }
    if !dropped.isEmpty { tidy() }
    return dropped
  }

  // Each once, where it was added last.
  private mutating func tidy() {
    var seen = Set<Item>()
    newest = newest.reversed().filter { isWaiting.contains($0) && seen.insert($0).inserted }.reversed()
  }
}

/// The workers and what waits for them. Everything is behind the one lock.
private final class ThumbQueue: @unchecked Sendable {
  private let source: any ThumbnailSource
  private let smalls: SmallSquares
  private let lock = NSCondition()
  private var jobs = Line<ThumbJob>()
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
  func add(_ list: [ThumbJob]) { if !list.isEmpty { locked { for j in list { jobs.add(j) } } } }
  func order(_ list: [ThumbJob]) { locked { jobs.order(list) } }
  func cancel(_ j: ThumbJob) { locked { jobs.remove(j) } }
  func ahead(_ list: [ThumbJob]) { locked { ahead = list } }
  func ahead(again list: [ThumbJob]) {
    if list.isEmpty { return }
    locked {
      let more = Set(list).subtracting(ahead)
      ahead += list.filter(more.contains)
    }
  }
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
        job = jobs.take()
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
