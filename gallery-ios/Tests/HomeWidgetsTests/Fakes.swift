import CoreGraphics
import CoreModel
import Foundation
import Synchronization
@testable import HomeWidgets

func id(_ n: Int) -> RemoteId { RemoteId(high: 0x1000, low: UInt64(n)) }

func makePicture(width: Int, height: Int) -> CGImage {
  let context = CGContext(
    data: nil, width: width, height: height, bitsPerComponent: 8, bytesPerRow: 0, space: CGColorSpace(name: CGColorSpace.sRGB)!,
    bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue
  )!
  // Not one color, so that JPEG has something to keep.
  for x in stride(from: 0, to: width, by: 16) {
    context.setFillColor(CGColor(red: CGFloat(x % 255) / 255, green: 0.4, blue: 0.6, alpha: 1))
    context.fill(CGRect(x: x, y: 0, width: 16, height: height))
  }
  return context.makeImage()!
}

/// A folder of its own, removed afterwards.
func withFolder(_ body: (ShelfFolder) async throws -> Void) async throws {
  let url = FileManager.default.temporaryDirectory.appendingPathComponent("shelf-\(UUID().uuidString)")
  defer { try? FileManager.default.removeItem(at: url) }
  try await body(ShelfFolder(url))
}

/// The database and the pictures, as the app's would answer.
final class FakeLibrary: ShelfLibrary {
  struct State {
    var albums: [ShelfAlbum] = []
    /// Nil: the albums, as an app that lists nothing else.
    var collections: [ShelfCollection]?
    var account: String?
    var facts: [String: ShelfFacts] = [:]
    var pulse: [ShelfPulseSpace] = []
    var sets: [String: [ShelfCandidate]] = [:]
    /// A collection's newest by upload, for a mosaic; nil where no mosaic is placed.
    var newest: [String: [ShelfCandidate]] = [:]
    var memories: [ShelfCandidate]? = []
    /// Somebody for a person widget; nil where none is placed.
    var people: [String: ShelfPerson] = [:]
    /// The faces fetched, by source identity, and those that fail.
    var faces: [String] = []
    var failingFaces: Set<String> = []
    /// Birthdays lists by identity; nil where no Birthdays widget is placed. Those that fail, and those asked for.
    var birthdays: [String: [ShelfBirthdayPerson]] = [:]
    var failingBirthdays: Set<String> = []
    var birthdaysAsked: [String] = []
    /// The Cleanup overview's figures; nil where no Cleanup widget is placed. Whether the fetch fails, and how often it was asked.
    var cleanup: ShelfCleanupFound?
    var cleanupFails = false
    var cleanupAsked = 0
    /// As they are now, for a recheck.
    var now: [RemoteId: ShelfCandidate] = [:]
    /// Of a collection, by its set's name.
    var members: [String: Set<RemoteId>] = [:]
    var failing: Set<RemoteId> = []
    var fetched: [RemoteId] = []
    var size = (width: 3000, height: 2000)
    var holds = false
    var waiting: [CheckedContinuation<Void, Never>] = []
  }

  let state = Mutex(State())

  func set(_ key: ShelfKey, _ photos: [ShelfCandidate]) {
    state.withLock { state in
      if key == .memories { state.memories = photos } else { state.sets[key.name] = photos }
      for photo in photos { state.now[photo.id] = photo }
      if key.source.family != nil { state.members[key.name, default: []].formUnion(photos.map(\.id)) }
    }
  }

  func change(_ photo: ShelfCandidate) { state.withLock { $0.now[photo.id] = photo } }
  var fetched: [RemoteId] { state.withLock { $0.fetched } }

  func albums() async throws -> [ShelfAlbum] { state.withLock { $0.albums } }

  func collections() async throws -> [ShelfCollection] {
    state.withLock { state in state.collections ?? state.albums.map { ShelfCollection(album: $0) } }
  }

  func account() async throws -> String? { state.withLock { $0.account } }

  func facts(_ key: ShelfKey) async throws -> ShelfFacts? { state.withLock { $0.facts[key.name] } }

  func pulse() async throws -> [ShelfPulseSpace] { state.withLock { $0.pulse } }

  func newest(_ key: ShelfKey, count: Int) async throws -> [ShelfCandidate]? {
    state.withLock { $0.newest[key.name].map { Array($0.prefix(count)) } }
  }

  /// A collection's newest, also as they are now and in it.
  func setNewest(_ key: ShelfKey, _ photos: [ShelfCandidate]) {
    state.withLock { state in
      state.newest[key.name] = photos
      for photo in photos { state.now[photo.id] = photo }
      state.members[key.name, default: []].formUnion(photos.map(\.id))
    }
  }

  func person(_ key: ShelfKey) async throws -> ShelfPerson? { state.withLock { $0.people[key.name] } }

  /// Somebody for a person widget, their recent photos also as they are now and theirs.
  func setPerson(_ key: ShelfKey, _ person: ShelfPerson) {
    state.withLock { state in
      state.people[key.name] = person
      for photo in person.recent { state.now[photo.id] = photo }
      state.members[key.name, default: []].formUnion(person.recent.map(\.id))
    }
  }

  func face(_ key: ShelfKey, side: Int) async throws -> CGImage {
    let fails = state.withLock { state in
      state.faces.append(key.name)
      return state.failingFaces.contains(key.name)
    }
    if fails { throw URLError(.cannotConnectToHost) }
    return makePicture(width: 400, height: 400)
  }

  var faces: [String] { state.withLock { $0.faces } }

  func birthdays(_ list: WidgetSource) async throws -> [ShelfBirthdayPerson]? {
    let (found, fails) = state.withLock { state in
      state.birthdaysAsked.append(list.identity)
      return (state.birthdays[list.identity], state.failingBirthdays.contains(list.identity))
    }
    if fails { throw URLError(.cannotConnectToHost) }
    return found
  }

  func cleanup() async throws -> ShelfCleanupFound? {
    let (found, fails) = state.withLock { state in
      state.cleanupAsked += 1
      return (state.cleanup, state.cleanupFails)
    }
    if fails { throw URLError(.cannotConnectToHost) }
    return found
  }

  func random(_ key: ShelfKey, count: Int) async throws -> [ShelfCandidate] {
    state.withLock { Array(($0.sets[key.name] ?? []).prefix(count)) }
  }

  func memories(count: Int) async throws -> [ShelfCandidate]? { state.withLock { $0.memories.map { Array($0.prefix(count)) } } }

  func recheck(_ key: ShelfKey, _ ids: [RemoteId]) async throws -> [ShelfCandidate] {
    state.withLock { state in
      ids.compactMap { id in
        if key.source.family != nil, state.members[key.name]?.contains(id) != true { return nil }
        return state.now[id]
      }
    }
  }

  func picture(_ candidate: ShelfCandidate, side: Int) async throws -> CGImage {
    let holds = state.withLock { $0.holds }
    if holds { await withCheckedContinuation { waiting in state.withLock { $0.waiting.append(waiting) } } }
    let (fails, size) = state.withLock { state in
      state.fetched.append(candidate.id)
      return (state.failing.contains(candidate.id), state.size)
    }
    if fails { throw URLError(.cannotConnectToHost) }
    return makePicture(width: size.width, height: size.height)
  }

  /// Lets those through that wait, and the rest from now on.
  func release() {
    let waiting = state.withLock { state in
      state.holds = false
      defer { state.waiting = [] }
      return state.waiting
    }
    for one in waiting { one.resume() }
  }

  var isWaiting: Bool { state.withLock { !$0.waiting.isEmpty } }
}
