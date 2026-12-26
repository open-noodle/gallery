@preconcurrency import AVFoundation
import CoreAPI
import CoreGraphics
import CoreModel
import Foundation
import GalleryStrings
import Observation

/// Where the cards stand that memories open from, now and when they go back.
@MainActor
public protocol MemoryPlaces: AnyObject {
  /// In the window. Nil when it is out of sight. It may scroll to show it.
  func rect(_ memory: RemoteId) -> CGRect?
  /// The card whose memory is open: its place stays empty.
  func hide(_ memory: RemoteId?)
}

/// A video to play, and what it needs while it plays. The slice of the viewer makes it: the device's, or the server's through our
/// own requests.
public struct MemoryVideo: Sendable {
  public let asset: AVAsset
  let keep: (any Sendable)?

  public init(_ asset: AVAsset, keeping keep: (any Sendable)? = nil) {
    self.asset = asset
    self.keep = keep
  }
}

/// What memories need of the app.
@MainActor
public struct MemoryPorts {
  public let memories: any Memories
  public let pictures: MemoryPictures
  public let strings: Strings
  /// Nil when there is nothing to play now.
  public var video: @Sendable (MemoryPhoto) async -> MemoryVideo? = { _ in nil }
  /// The memory has closed: the photo's place in the Photos tab, or the space that has it. Nil for one that stands in no timeline.
  public var showInTimeline: ((MemoryDestination) -> Void)?
  /// A word above the bar.
  public var say: (String) -> Void = { _ in }
  /// Shares the photo on screen, as the viewer's button does. Nil: no button.
  public var share: ((MemoryPhoto) -> Void)?
  /// Whether the photo is a favourite; nil for one that cannot be made one here (none of the viewer's own). Nil: no button.
  public var isFavorite: (@MainActor (MemoryPhoto) async -> Bool?)?
  /// Makes it a favourite or not, as the viewer's heart does; false when that did not happen.
  public var setFavorite: (@MainActor (MemoryPhoto, Bool) async -> Bool)?
  /// Whether photos may share a slide in a memory that opens now.
  public var isCollage: @MainActor () -> Bool = { true }
  /// Nil: a year recap plays its photos, like any other memory.
  public var recaps: RecapPorts?

  public init(_ memories: any Memories, _ pictures: MemoryPictures, strings: Strings) {
    self.memories = memories
    self.pictures = pictures
    self.strings = strings
  }
}

/// Where a photo stands.
public enum MemoryDestination: Equatable, Sendable {
  case photos(RowKey)
  /// The space has it and the viewer has it only through that: their own timeline would show the day without it (#1047).
  case space(RemoteId, RowKey)
}

/// Memories on screen: the lane, and what is open over everything.
@MainActor @Observable
public final class MemoriesModel {
  /// Empty until something is known.
  public private(set) var lane: [Memory] = []
  public private(set) var open: OpenMemories?
  /// The year recap whose pages are open.
  public private(set) var recap: Memory?
  /// There is none, or there is one again: the lane takes no place when it is empty.
  @ObservationIgnored public var onLane: (_ isEmpty: Bool) -> Void = { _ in }
  @ObservationIgnored public let ports: MemoryPorts
  @ObservationIgnored public let words: MemoryWords
  @ObservationIgnored private var restoring: Saved?

  public init(_ ports: MemoryPorts) {
    self.ports = ports
    words = MemoryWords(ports.strings)
  }

  /// Until it is cancelled.
  public func run() async {
    for await now in ports.memories.lane.values() { show(now) }
  }

  /// The app came to the front, or the Photos tab was tapped (`app_life_cycle.provider.dart`, `gallery_bottom_nav.widget.dart`).
  public func refresh() { ports.memories.refresh() }

  private func show(_ now: [Memory]?) {
    // Another account's, or none's, is not shown a moment longer.
    let next = now ?? []
    if next != lane {
      let was = lane.isEmpty
      lane = next
      if was != next.isEmpty { onLane(next.isEmpty) }
    }
    if let restoring, now != nil {
      self.restoring = nil
      restore(restoring)
    }
  }

  // MARK: Opening

  public func open(_ memories: [Memory], at index: Int, photo: Int = 0, from places: (any MemoryPlaces)? = nil) {
    guard open == nil, recap == nil, memories.indices.contains(index) else { return }
    let chosen = memories[index]
    guard ports.recaps != nil else {
      open = OpenMemories(MemoryPlay(memories, at: index, photo: photo, isCollage: ports.isCollage()), from: places)
      return
    }
    // A year recap has pages of its own, which open from its card alone: whoever plays the memories passes over it.
    if chosen.recapYear != nil {
      recap = chosen
      return
    }
    let played = memories.filter { $0.recapYear == nil }
    open = OpenMemories(MemoryPlay(played, at: played.firstIndex { $0.id == chosen.id } ?? 0, photo: photo, isCollage: ports.isCollage()), from: places)
  }

  /// A link: one memory by its id, which is always the viewer's own and here, or today's lane.
  public func follow(_ id: RemoteId?) async {
    if let id {
      if let memory = await ports.memories.one(id) { open([memory], at: 0) } else { ports.say(ports.strings(S.memories_not_found)) }
    } else if lane.isEmpty {
      ports.say(ports.strings(S.memories_empty))
    } else {
      open(lane, at: lane.firstIndex { $0.recapYear == nil } ?? 0)
    }
  }

  /// Called when it has gone back into its card.
  func closed() { open = nil }

  // MARK: A year recap

  func closeRecap() { recap = nil }

  /// Its pages are on screen. Once is enough.
  func sawRecap() async {
    if let recap, !recap.isSeen { await ports.memories.markSeen(recap.id) }
  }

  /// False when that did not happen, which is said.
  func saveRecap(_ on: Bool) async -> Bool {
    guard let recap, await ports.memories.setSaved(recap.id, on) else {
      ports.say(ports.strings(S.errors_something_went_wrong))
      return false
    }
    return true
  }

  /// Where `photo` stands. What is not here stands nowhere. Asked before anything closes.
  func destination(of photo: MemoryPhoto) async -> MemoryDestination? {
    guard photo.isHere else { return nil }
    if let space = await ports.memories.space(of: photo) { return .space(space, photo.facts.ref.row) }
    return .photos(photo.facts.ref.row)
  }

  // MARK: Restoring

  public struct Saved: Codable, Equatable, Sendable {
    public var memories: [RemoteId]
    public var memory: Int
    public var photo: Int
  }

  public var saved: Saved? {
    guard let play = open?.play, !play.hasEnded else { return nil }
    return Saved(memories: play.memories.map(\.id), memory: play.memory, photo: play.photo)
  }

  /// Opens it again once the lane is known, if it is still there.
  public func restore(_ saved: Saved) {
    guard saved.memories.indices.contains(saved.memory) else { return }
    let id = saved.memories[saved.memory]
    if lane.isEmpty {
      restoring = saved
    } else if let index = lane.firstIndex(where: { $0.id == id }) {
      open(lane, at: index, photo: saved.photo)
    } else {
      Task { if let memory = await ports.memories.one(id) { open([memory], at: 0, photo: saved.photo) } }
    }
  }
}

/// What is open, and where it came from.
@MainActor
public final class OpenMemories: Identifiable {
  public let play: MemoryPlay
  weak var places: (any MemoryPlaces)?

  init(_ play: MemoryPlay, from places: (any MemoryPlaces)?) {
    self.play = play
    self.places = places
  }
}
