import CoreAPI
import CoreModel
import Foundation
import Synchronization
import Testing
@testable import CoreDB
@testable import CoreDevice

/// Whatever happens to a photo library, in whatever order and with the process dying wherever it likes: no photo is lost, none is
/// there twice, no checksum is on other bytes than it was made of, and nothing goes because something could not be read.
///
/// GALLERY_SEQUENCES=500 GALLERY_SEED=7 for more of them, or for one of them again.
struct RandomTests {
  struct Generator: RandomNumberGenerator {
    var state: UInt64
    mutating func next() -> UInt64 {
      state &+= 0x9E37_79B9_7F4A_7C15
      var z = state
      z = (z ^ (z >> 30)) &* 0xBF58_476D_1CE4_E5B9
      z = (z ^ (z >> 27)) &* 0x94D0_49BB_1331_11EB
      return z ^ (z >> 31)
    }
  }

  struct Tally: Sendable {
    var scans = 0
    var deaths = 0
    var failures = 0
    var removed = 0
    var hashed = 0
  }

  @Test func anySequenceOfChangesFailuresAndDeaths() async throws {
    let environment = ProcessInfo.processInfo.environment
    let count = environment["GALLERY_SEQUENCES"].flatMap { Int($0) } ?? 120
    let from = environment["GALLERY_SEED"].flatMap { UInt64($0) } ?? 1
    let tallies = try await withThrowingTaskGroup(of: Tally.self) { group in
      for seed in from..<from + UInt64(count) {
        group.addTask {
          let box = Mutex(Tally())
          try await rig { r in
            let sequence = Sequence(r, seed)
            do {
              for _ in 0..<40 { try await sequence.step() }
              try await sequence.settle()
            } catch {
              if !(error is CancellationError) { Issue.record("seed \(seed): \(error)\n\(sequence.story.joined(separator: "\n"))") }
              throw error
            }
            box.withLock { $0 = sequence.tally }
          }
          return box.withLock { $0 }
        }
      }
      return try await group.reduce(into: []) { $0.append($1) }
    }
    // That the sequences do what they are for.
    if count >= 100 {
      let all = tallies.reduce(into: Tally()) {
        $0.scans += $1.scans
        $0.deaths += $1.deaths
        $0.failures += $1.failures
        $0.removed += $1.removed
        $0.hashed += $1.hashed
      }
      #expect(all.scans > count * 3 && all.deaths > count / 2 && all.failures > count && all.removed > count && all.hashed > count, "\(all)")
    }
  }

  struct Wrong: Error, CustomStringConvertible { let description: String }

  private final class Sequence: @unchecked Sendable {
    let rig: Rig
    var random: Generator
    var story: [String] = []
    var tally = Tally()
    private var phone: Phone { rig.phone }
    private var names = 0
    /// Every content a photo ever had.
    private var contents: [String: Set<Data>] = [:]
    private var versions: [String: [DeviceVersion: Data]] = [:]
    private var rows: [String: Int64] = [:]

    init(_ rig: Rig, _ seed: UInt64) {
      self.rig = rig
      random = Generator(state: seed)
    }

    private func tell(_ what: String) { story.append(what) }

    private func check(_ condition: Bool, _ what: @autoclosure () -> String) throws {
      if !condition { throw Wrong(description: what()) }
    }

    private func photo() -> Phone.Photo? {
      let all = phone.state.withLock { $0.photos.values.sorted { $0.id < $1.id } }
      return all.randomElement(using: &random)
    }

    private func album(shared: Bool) -> String? {
      let all = phone.state.withLock { state in state.albums.values.filter { $0.kind == (shared ? .shared : .user) }.map(\.id).sorted() }
      return all.randomElement(using: &random)
    }

    private func content() -> String { "x\(Int.random(in: 0..<1_000_000, using: &random))" }

    private func wrote(_ id: String) {
      guard let photo = phone.state.withLock({ $0.photos[id] }) else { return }
      contents[id, default: []].insert(sha1(photo.content))
      versions[id, default: [:]][Phone.version(photo)] = sha1(photo.content)
    }

    /// Sometimes while it is being read.
    private func change() {
      let photo = photo()
      switch Int.random(in: 0..<20, using: &random) {
      case 0, 1, 2:
        names += 1
        let isVideo = Int.random(in: 0..<4, using: &random) == 0
        let id = phone.add("\(names).jpg", content: content(), video: isVideo ? nil : Bool.random(using: &random) ? "v\(names)" : nil, isVideo: isVideo)
        phone.pick(id, Bool.random(using: &random))
        wrote(id)
        tell("add \(id)")
      case 3:
        names += 1
        guard let album = album(shared: true) else { return }
        let id = phone.add("\(names).jpg", content: content(), shared: true)
        phone.members(album) { $0.append(id) }
        wrote(id)
        tell("shared \(id) in \(album)")
      case 4, 5:
        guard let photo else { return }
        phone.edit(photo.id, content())
        wrote(photo.id)
        tell("edit \(photo.id)")
      case 6:
        guard let photo else { return }
        phone.revert(photo.id, to: content())
        wrote(photo.id)
        tell("revert \(photo.id)")
      case 7:
        guard let photo else { return }
        phone.favorite(photo.id, !photo.isFavorite)
        tell("favorite \(photo.id)")
      case 8:
        guard let photo, !photo.isShared else { return }
        phone.hide(photo.id, !photo.isHidden)
        tell("hide \(photo.id) \(!photo.isHidden)")
      case 9, 10:
        guard let photo, !photo.isShared else { return }
        phone.delete(photo.id, !photo.isDeleted)
        tell("delete \(photo.id) \(!photo.isDeleted)")
      case 11:
        guard let photo, !photo.isShared else { return }
        phone.purge(photo.id)
        tell("purge \(photo.id)")
      case 12:
        guard let photo else { return }
        phone.pick(photo.id, !photo.isPicked)
        tell("pick \(photo.id) \(!photo.isPicked)")
      case 13:
        guard let photo else { return }
        phone.offload(photo.id, !photo.isInCloud)
        tell("in cloud \(photo.id) \(!photo.isInCloud)")
      case 14:
        let shared = Bool.random(using: &random)
        names += 1
        tell("album \(phone.album("album \(names)", photo.map { $0.isShared == shared ? [$0.id] : [] } ?? [], shared: shared)) \(shared)")
      case 15, 16:
        guard let photo, let album = album(shared: photo.isShared) else { return }
        phone.members(album) { members in
          if members.contains(photo.id) { members.removeAll { $0 == photo.id } } else { members.append(photo.id) }
        }
        tell("\(photo.id) in or out of \(album)")
      case 17:
        guard let album = album(shared: Bool.random(using: &random)) else { return }
        phone.deleteAlbum(album)
        tell("album \(album) deleted")
      case 18:
        let access = [PhotoAccess.full, .full, .limited, .denied].randomElement(using: &random) ?? .full
        phone.access(access)
        tell("access \(access)")
      default:
        phone.forgetHistory()
        tell("history forgotten")
      }
    }

    func step() async throws {
      switch Int.random(in: 0..<10, using: &random) {
      case 0...4: change()
      case 5: try await scan()
      case 6:
        let at = phone.reads + Int.random(in: 0..<10, using: &random)
        tell("a read fails")
        try await scan { if $0 == at { throw LibraryUnavailable("broken") } }
      case 7:
        // Changes cannot be made from inside a read of the library they are in, so they are made by the read before.
        let at = phone.reads + Int.random(in: 0..<10, using: &random)
        tell("something happens while it is read")
        try await scan { [self] in if $0 == at { for _ in 0..<2 { change() } } }
      case 8:
        let dieAt = Int.random(in: 0..<5, using: &random), isCommitted = Bool.random(using: &random)
        rig.mortal.state.withLock { $0 = .init(writes: 0, dieAt: dieAt, isCommitted: isCommitted) }
        tell("dies at write \(dieAt) \(isCommitted)")
        try await scan()
        try await rig.restart()
      default: try await hash()
      }
    }

    private func scan(_ onRead: @escaping @Sendable (Int) throws -> Void = { _ in }) async throws {
      tally.scans += 1
      let before = try await rig.index(), access = phone.access(), quiet = story.count
      phone.onRead(onRead)
      let result = try await rig.scan(full: Int.random(in: 0..<6, using: &random) == 0)
      phone.onRead(nil)
      let isUndisturbed = story.count == quiet
      tell("scan \(result.access) \(result.failure ?? "")")
      let after = try await rig.index()
      try checkRows(after)
      let hasDied = result.failure?.contains("Died") == true
      if hasDied { tally.deaths += 1 }
      if result.failure != nil { tally.failures += 1 }
      if !result.isComplete {
        // A death after the commit of the last write is a success nobody heard of.
        if !(hasDied && rig.mortal.state.withLock { $0.isCommitted }) {
          try check(Set(after.map(\.row)).isSuperset(of: before.map(\.row)), "rows were lost")
        }
        if isUndisturbed, !access.canRead { try check(after == before, "not frozen") }
        return
      }
      tally.removed += Set(before.map(\.row)).subtracting(after.map(\.row)).count
      if access == .limited, isUndisturbed {
        try check(Set(after.map(\.row)).isSuperset(of: before.map(\.row)), "limited access lost rows")
      }
      guard isUndisturbed, access == phone.access() else { return }
      let visible = phone.visible()
      // A library that is empty but for shared photos is not believed.
      let isEmpty = access == .full && !visible.contains { !$0.isShared }
      let shown = after.filter(\.isAvailable)
      try check(Set(shown.map(\.id)).isSuperset(of: visible.map(\.id)), "something is missing: \(shown.map(\.id)) of \(visible.map(\.id))")
      if isEmpty { return }
      try check(Set(shown.map(\.id)) == Set(visible.map(\.id)), "something else shows: \(shown.map(\.id)) of \(visible.map(\.id))")
      for photo in visible {
        let row = after.first { $0.id == photo.id }
        try check(row?.version == Phone.version(photo) && row?.isFavorite == photo.isFavorite, "\(photo.id) is stale")
      }
      if access == .full {
        try check(after.count == shown.count, "what is gone is kept")
        let inside = try await memberships()
        for photo in visible {
          try check(inside[photo.id] ?? [] == phone.albums(of: photo.id), "\(photo.id) is in \(inside[photo.id] ?? []), not \(phone.albums(of: photo.id))")
        }
      }
    }

    private func memberships() async throws -> [String: Set<String>] {
      try await rig.db.read { sql in
        var out: [String: Set<String>] = [:]
        try sql.each("""
          SELECT d.id, a.id FROM device_album_asset m JOIN device_album a ON a.album_key = m.album_key
          JOIN device_asset d ON d.row_key = m.row_key
          """, []) { out[$0.text(0), default: []].insert($0.text(1)) }
        return out
      }
    }

    /// At any time, complete or not.
    private func checkRows(_ index: [Indexed]) throws {
      try check(Set(index.map(\.id)).count == index.count, "a photo is there twice")
      for row in index {
        guard let checksum = row.checksum else { continue }
        try check(versions[row.id]?[row.version] == checksum, "\(row.id) has the checksum of other bytes")
        if let previous = row.previous { try check(contents[row.id]?.contains(previous) == true, "\(row.id): previous") }
        tally.hashed += 1
      }
    }

    /// The real hasher until nothing is left, with photos being edited under it.
    private func hash(disturbed: Bool? = nil) async throws {
      let isDisturbed = disturbed ?? Bool.random(using: &random)
      tell("hash \(isDisturbed)")
      let edits = Mutex((left: isDisturbed ? 3 : 0, done: [String]()))
      phone.onLastByte { [phone] id in
        let edit = edits.withLock { edits in
          if edits.left == 0 { return false }
          edits.left -= 1
          edits.done.append(id)
          return true
        }
        if edit { phone.edit(id, "written while hashed \(id) \(phone.reads)") }
      }
      try await rig.store.retryFailed()
      let hasher = rig.hasher(), account = rig.account
      let task = Task { try await hasher.run(account) }
      var rounds = 0
      while true {
        rig.clock.advance(.milliseconds(500))
        try await Task.sleep(for: .milliseconds(1))
        for id in edits.withLock({ $0.done }) { wrote(id) }
        let queue = try await rig.store.hashQueue(account, .local, now: 0, limit: 1, except: [])
        if queue.isEmpty || !phone.access().canRead { break }
        rounds += 1
        if rounds > 20_000 { throw Wrong(description: "hashing never ends") }
      }
      task.cancel()
      _ = await task.result
      phone.onLastByte(nil)
      for id in edits.withLock({ $0.done }) { wrote(id) }
      try checkRows(try await rig.index())
    }

    /// Everything is well again: the index is the library and every checksum is right.
    func settle() async throws {
      phone.access(.full)
      for id in phone.state.withLock({ Array($0.photos.keys) }) { phone.offload(id, false) }
      if !phone.visible().contains(where: { !$0.isShared }) { wrote(phone.add("last.jpg")) }
      tell("all is well")
      try await scan()
      try await scan()
      try await hash(disturbed: false)
      let index = try await rig.index()
      try check(Set(index.map(\.id)) == Set(phone.visible().map(\.id)), "\(index.map(\.id)) is not the library")
      let photos = phone.state.withLock { $0.photos }
      // Shared ones are hashed when their album is selected.
      for row in index where !row.isShared {
        try check(row.checksum == photos[row.id].map { sha1($0.content) }, "\(row.id) is not hashed")
        try check(row.paired == photos[row.id]?.video.map(sha1), "\(row.id): the video is not hashed")
      }
    }
  }
}
