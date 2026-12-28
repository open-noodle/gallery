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
  private let isCollage: Bool
  private var slides: [Int: [CollagePage]] = [:]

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

  /// Of what a collage has of the screen, width by height: it decides which photos share a slide. 0 until it is known, and then none do.
  public var shape = 0.0 {
    didSet {
      guard shape != oldValue else { return }
      slides = [:]
      // What is seen stays, with those that now share its slide.
      if !hasEnded { photo = slide.start }
    }
  }

  public init(_ memories: [Memory], at memory: Int, photo: Int = 0, isCollage: Bool = false) {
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

  /// How the photos of a memory are shared out among its slides.
  func slides(of memory: Int) -> [CollagePage] {
    if let known = slides[memory] { return known }
    let new = CollagePage.pages(photos(memory).map(CollagePhoto.init), shape: isCollage ? shape : 0)
    slides[memory] = new
    return new
  }

  /// The number of the slide a photo is on.
  func index(of photo: Int, in memory: Int) -> Int { slides(of: memory).firstIndex { $0.photos.contains(photo) } ?? 0 }
  var index: Int { index(of: photo, in: memory) }
  /// The slide that is seen. `photo` is the first on it.
  var slide: CollagePage { hasEnded ? CollagePage(start: 0, count: 0) : slides(of: memory)[index] }
  public var seen: [MemoryPhoto] { current.map { Array($0.photos[slide.photos]) } ?? [] }

  /// The memory whose card everything goes back to.
  public var card: Int { min(memory, max(0, memories.count - 1)) }

  public var seconds: Double {
    guard let facts = shown?.facts, facts.kind == .video else { return Approved.Memory.photo }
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
    progress += passed / self.seconds
    return progress >= 1 ? next() : nil
  }

  public func wait(_ isWaiting: Bool) {
    if isWaiting, !self.isWaiting { waited = 0 }
    self.isWaiting = isWaiting
  }

  public func next() -> Step {
    guard let current, slide.photos.upperBound < current.photos.count else {
      progress = 1
      return .done
    }
    return go(slide.photos.upperBound)
  }

  public func previous() -> Step {
    if photo > 0 { return go(slides(of: memory)[index - 1].start) }
    progress = 0
    return .again
  }

  private func go(_ to: Int) -> Step {
    progress = 0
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
    wait(false)
  }

  /// What comes after what is seen, wherever it is.
  public func ahead(_ count: Int) -> [MemoryPhoto] {
    var found: [MemoryPhoto] = [], memory = memory, photo = slide.photos.upperBound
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
