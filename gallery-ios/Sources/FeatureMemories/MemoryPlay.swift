import CoreAPI
import CoreModel
import UIMotion

/// Runs the clock: which memory is open and which of its photos is seen, how far along it is, and what holds it. One past the last
/// memory is the closing page.
@MainActor
public final class MemoryPlay {
  public enum Step: Equatable, Sendable {
    case photo(Int)
    /// This memory is through.
    case done
    /// There is nothing before the first photo: it starts again.
    case again
  }

  public let memories: [Memory]
  public private(set) var memory: Int
  public private(set) var photo = 0
  public private(set) var progress = 0.0
  private var left = (memory: -1, photo: 0)

  /// A finger is down.
  public var isHeld = false
  /// It has grown out of its card, and is not on its way back.
  public var isReady = false
  /// Whoever hears the photos goes on by themselves.
  public var isHeard = false
  /// Not in front: another app is, or a page of this one.
  public var isCovered = false
  /// Its picture, or the first of its video, is not here yet.
  public private(set) var isWaiting = false
  private var waited = 0.0
  private let isCollage: Bool
  private var pages: [Int: [CollagePage]] = [:]
  /// How long what is seen stays, once it has begun.
  private var length: Double?
  /// How long a photo that begins now stays when it should stay so long, in seconds. Music makes it end on a beat.
  public var stay: (Double) -> Double = { $0 }

  public init(_ memories: [Memory], at memory: Int, photo: Int = 0, isCollage: Bool = true) {
    self.isCollage = isCollage
    self.memories = memories
    self.memory = min(max(memory, 0), memories.count)
    self.photo = min(max(photo, 0), max(0, (memories.indices.contains(memory) ? memories[memory].photos.count : 1) - 1))
  }

  public var hasEnded: Bool { memory >= memories.count }
  public var current: Memory? { memories.indices.contains(memory) ? memories[memory] : nil }
  public var shown: MemoryPhoto? { current?.photos[photo] }
  public func photos(_ memory: Int) -> [MemoryPhoto] { memories.indices.contains(memory) ? memories[memory].photos : [] }

  /// The photo a memory shows, also while it is on its way out.
  public func photo(of memory: Int) -> Int { memory == self.memory ? photo : memory == left.memory ? left.photo : 0 }

  /// The memory whose card everything goes back to.
  public var card: Int { min(memory, max(0, memories.count - 1)) }

  /// How the photos of a memory share pages.
  func pages(_ memory: Int) -> [CollagePage] {
    if let known = pages[memory] { return known }
    let photos = photos(memory)
    let new = isCollage ? CollagePage.pages(photos.map(CollagePhoto.init)) : photos.indices.map { CollagePage(kind: .single, start: $0, count: 1) }
    pages[memory] = new
    return new
  }

  /// Which page of its memory a photo is on.
  func page(of photo: Int, in memory: Int) -> Int { pages(memory).firstIndex { $0.photos.contains(photo) } ?? 0 }

  /// The page that is seen fills; the next photo, or the one before, is on it.
  var isJoined: (next: Bool, previous: Bool) {
    let pages = pages(memory), page = page(of: photo, in: memory)
    guard pages.indices.contains(page) else { return (false, false) }
    return (pages[page].photos.contains(photo + 1), pages[page].photos.contains(photo - 1))
  }

  public var seconds: Double {
    guard let facts = shown?.facts, facts.kind == .video else {
      let pages = pages(memory), page = page(of: photo, in: memory)
      return Approved.Memory.photo * (pages.indices.contains(page) ? pages[page].stay(photo) : 1)
    }
    return min(max(Double(facts.milliseconds ?? 0) / 1000, Approved.Memory.videoShortest), Approved.Memory.videoLongest)
  }

  public var isRunning: Bool { isReady && !isHeld && !isHeard && !isCovered && !hasEnded }

  /// The next frame. Not nil when what is seen has had its time.
  public func tick(_ seconds: Double) -> Step? {
    guard isRunning else { return nil }
    // A stall does not take a photo with it.
    let passed = min(max(seconds, 0), 0.1)
    if isWaiting {
      waited += passed
      if waited < MemoryTimes.patience { return nil }
      isWaiting = false
    }
    let length = length ?? max(1, stay(self.seconds))
    self.length = length
    progress += passed / length
    return progress >= 1 ? next() : nil
  }

  public func wait(_ isWaiting: Bool) {
    if isWaiting, !self.isWaiting { waited = 0 }
    self.isWaiting = isWaiting
  }

  public func next() -> Step {
    guard let current, photo + 1 < current.photos.count else {
      progress = 1
      return .done
    }
    return go(photo + 1)
  }

  public func previous() -> Step {
    if photo > 0 { return go(photo - 1) }
    progress = 0
    length = nil
    return .again
  }

  private func go(_ to: Int) -> Step {
    progress = 0
    length = nil
    photo = to
    wait(false)
    return .photo(to)
  }

  /// Another memory, or the closing page, from its first photo.
  public func turn(to memory: Int) {
    guard (0...memories.count).contains(memory), memory != self.memory else { return }
    left = (self.memory, photo)
    self.memory = memory
    photo = 0
    progress = 0
    length = nil
    wait(false)
  }

  /// What comes after what is seen, wherever it is.
  public func ahead(_ count: Int) -> [MemoryPhoto] {
    var found: [MemoryPhoto] = [], memory = memory, photo = photo + 1
    while found.count < count, memories.indices.contains(memory) {
      if memories[memory].photos.indices.contains(photo) {
        found.append(memories[memory].photos[photo])
        photo += 1
      } else {
        memory += 1
        photo = 0
      }
    }
    return found
  }
}
