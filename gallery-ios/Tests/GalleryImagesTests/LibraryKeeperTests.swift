import CoreAPI
import CoreGraphics
import CoreModel
import Foundation
import Synchronization
import Testing
@testable import GalleryImages

/// The whole library on the disk, behind whatever the screen wants (13.8), within the limit (13.12).
private func cacheKey(_ n: Int) -> String {
  locations(ImageRequest(orderedFacts(n), .cell, side: 320), preferRemote: false).first?.server?.cacheKey ?? ""
}

struct LibraryKeeperTests {
  private final class Server: Sendable {
    struct State {
      var asked: [Int] = []
      var holds = false
      var fails = false
      var missing = Set<Int>()
    }

    let state = Mutex(State())
    let data: Data

    init() throws { data = try OrderedServer().data }

    var asked: [Int] { state.withLock { $0.asked } }
    func set(_ change: (inout State) -> Void) { state.withLock { change(&$0) } }

    func fetch(_ picture: ServerPicture) async throws -> Data {
      let photo = Int(try #require(RemoteId(picture.path[1])).low)
      state.withLock { $0.asked.append(photo) }
      // Ends when it is cancelled, as a request does.
      while state.withLock({ $0.holds }) { try await Task.sleep(for: .milliseconds(1)) }
      return try state.withLock { state in
        if state.fails { throw AppError.unreachable }
        if state.missing.contains(photo) { throw AppError.gone }
        return data
      }
    }
  }

  private struct NoDevice: DevicePictures {
    func picture(
      _: DevicePicture, side _: Int, isSquare _: Bool, network _: Bool, progress _: @escaping @Sendable (Double) -> Void
    ) async throws -> CGImage { throw ImageError.missing }
  }

  private final class Rig: Sendable {
    let server: Server
    let scratch = Scratch()
    let loader: ImageLoader
    let keeper: LibraryKeeper
    let rest = Held<LibraryLoading.Rest?>(nil)
    let count: Int
    /// Those the device has itself.
    let onDevice: Set<Int>

    init(_ count: Int, limit: Int = 1 << 30, onDevice: Set<Int> = []) throws {
      let server = try Server()
      self.server = server
      self.count = count
      self.onDevice = onDevice
      loader = ImageLoader(
        server: { try await server.fetch($0) }, device: NoDevice(), preferRemote: { false },
        thumbnails: DiskCache(scratch.url.appendingPathComponent("t"), limit: limit, later: DiskCache.atOnce),
        previews: DiskCache(scratch.url.appendingPathComponent("p"), limit: limit, later: DiskCache.atOnce)
      )
      let keys = (1...count).map { Int64($0) }
      let snapshot = IndexSnapshot(
        version: 1, keysLow: keys, days: keys.map { _ in 0 }, colors: keys.map { _ in 0 },
        flags: keys.map { onDevice.contains(Int($0)) ? TileFlags([.onDevice, .onServer]).rawValue : TileFlags.onServer.rawValue },
        sectionStarts: [0]
      )
      let rest = rest
      keeper = LibraryKeeper(
        loader, snapshot: { snapshot },
        facts: { rows in
          Dictionary(uniqueKeysWithValues: rows.map { row in
            var facts = orderedFacts(Int(row.low))
            // The newest first, and taken in that order.
            facts.createdAt = (1_000 - row.low) * 1_000_000
            if onDevice.contains(Int(row.low)) {
              facts.ref = AssetRef(row: row, remote: RemoteId(high: 1, low: UInt64(row.low)), device: DeviceKey("d\(row.low)"))!
              facts.deviceVersion = 1
            }
            return (row, facts)
          })
        },
        rest: { rest.withLock { $0 } }, width: 2,
        timings: .init(quiet: .milliseconds(2), recount: .zero, rest: .milliseconds(5), retry: .milliseconds(20), tell: .milliseconds(1))
      )
    }

    var status: LibraryLoading? { keeper.status.value }

    var thumbnailFiles: [URL] {
      let folder = scratch.url.appendingPathComponent("t")
      let walk = FileManager.default.enumerator(at: folder, includingPropertiesForKeys: [.isDirectoryKey])
      return (walk?.allObjects as? [URL] ?? []).filter { (try? $0.resourceValues(forKeys: [.isDirectoryKey]))?.isDirectory == false }
    }

    func until(_ done: () -> Bool) async {
      for _ in 0..<5_000 where !done() { try? await Task.sleep(for: .milliseconds(2)) }
    }

    func running(_ body: () async throws -> Void) async rethrows {
      let task = Task { await keeper.run() }
      defer { task.cancel() }
      try await body()
    }
  }

  /// Each once, newest first. Started in order, but what reaches the server first is the scheduler's choice: a busy machine delays
  /// one task while its neighbour finishes and the next begins. So a tendency that no scheduling turns round: the first ten asked
  /// are of the newest fourteen.
  private func inOrder(_ asked: [Int], _ from: Int = 1) -> Bool {
    Set(asked) == Set(from..<from + asked.count) && asked.count == Set(asked).count && asked.prefix(10).allSatisfy { $0 < from + 14 }
  }

  @Test func theNewestComeFirstUntilAllAreThere() async throws {
    let rig = try Rig(30)
    await rig.running {
      await rig.until { rig.status?.state == .done }
      #expect(rig.status == LibraryLoading(here: 30, total: 30, state: .done))
      #expect(inOrder(rig.server.asked) && rig.server.asked.count == 30, "\(rig.server.asked)")
    }
  }

  @Test func whatTheDeviceHasIsNotCountedNorFetched() async throws {
    let rig = try Rig(10, onDevice: [2, 3])
    await rig.running {
      await rig.until { rig.status?.state == .done }
      #expect(rig.status?.total == 8 && !rig.server.asked.contains(2))
    }
  }

  @Test func whatTheServerHasNoThumbnailOfIsSaidSoAndTheRestIsDone() async throws {
    let rig = try Rig(10)
    rig.server.set { $0.missing = [4, 7] }
    await rig.running {
      await rig.until { rig.status?.state == .done }
      #expect(rig.status == LibraryLoading(here: 8, total: 10, none: 2, state: .done))
    }
  }

  /// And comes back where it stopped once nobody waits.
  @Test(.timeLimit(.minutes(1))) func itStopsAtOnceWhenTheScreenWantsSomething() async throws {
    let rig = try Rig(40)
    rig.server.set { $0.holds = true }
    try await rig.running {
      await rig.until { rig.server.asked.count == 2 }
      let screen = Task { try await rig.loader.load(ImageRequest(orderedFacts(500), .cell, side: 100)) }
      await rig.until { rig.server.asked.contains(500) }
      // The two of the background ended, and nothing else began.
      try await Task.sleep(for: .milliseconds(50))
      #expect(rig.server.asked.count == 3 && rig.status?.state == .loading)
      rig.server.set { $0.holds = false }
      _ = try await screen.value
      await rig.until { rig.status?.state == .done }
      #expect(rig.status?.here == 40)
    }
  }

  @Test(arguments: [LibraryLoading.Rest.network, .lowPower, .away, .server])
  func itRestsWhileItMayNotAndSaysWhy(_ why: LibraryLoading.Rest) async throws {
    let rig = try Rig(10)
    rig.rest.withLock { $0 = why }
    await rig.running {
      await rig.until { rig.status?.state == .resting(why) }
      #expect(rig.status == LibraryLoading(here: 0, total: 10, state: .resting(why)) && rig.server.asked.isEmpty)
      rig.rest.withLock { $0 = nil }
      await rig.until { rig.status?.state == .done }
      #expect(rig.status?.here == 10)
    }
  }

  @Test func aServerThatFailsIsRestedForAndWhatFailedComesLater() async throws {
    let rig = try Rig(10)
    rig.server.set { $0.fails = true }
    await rig.running {
      await rig.until { rig.status?.state == .resting(.server) }
      // The keeper rests a moment and tries again, so a busy machine may see this after a few rounds; each round asks for the same
      // first few, never for the rest.
      #expect(Set(rig.server.asked).count < 6, "not asked for everything: \(rig.server.asked)")
      rig.server.set { $0.fails = false }
      await rig.until { rig.status?.state == .done }
      #expect(rig.status?.here == 10)
    }
  }

  /// At the limit it stops, without pushing out anything, and does not go round and round when what is looked at makes room.
  @Test func itEndsAtTheLimitAndStaysThere() async throws {
    let size = try Server().data.count
    let rig = try Rig(40, limit: size * 20)
    try await rig.running {
      await rig.until { rig.status?.state == .resting(.full) }
      let came = rig.server.asked.count
      let here = rig.status?.here ?? 0
      #expect(rig.loader.sizes.thumbnails <= DiskCache.fill(size * 20) && here * size == rig.loader.sizes.thumbnails)
      #expect(here >= DiskCache.fill(size * 20) / size - 1 && here < came)
      #expect(inOrder(rig.server.asked), "the newest")
      // Looked at: room is made for it, of the oldest.
      for n in 600..<604 { _ = try await rig.loader.load(ImageRequest(orderedFacts(n), .cell, side: 100)) }
      try await Task.sleep(for: .milliseconds(100))
      #expect(rig.server.asked.count == came + 4, "nothing brought again")
      #expect(rig.status?.state == .resting(.full) && (rig.status?.here ?? 0) < here)
      // What went is the oldest of what was brought.
      let kept = (1...came).filter { rig.loader.has(DiskCache.Name(cacheKey($0))) }
      #expect(kept == Array(1...kept.count))
      // The system removed some of it: it goes on, once it is found out.
      for file in rig.thumbnailFiles.prefix(10) { try FileManager.default.removeItem(at: file) }
      rig.loader.check()
      let before = rig.server.asked.count
      await rig.until { rig.server.asked.count > before && rig.status?.state == .resting(.full) }
      #expect(rig.server.asked.count > before)
      // A larger limit lets it go on.
      rig.loader.setLimits(thumbnails: size * 100, previews: size * 100)
      await rig.until { rig.status?.state == .done }
      #expect(rig.status?.here == 40)
    }
  }

  @Test func aStatusOfAnotherAccountIsNotShown() async throws {
    let rig = try Rig(10)
    await rig.running {
      await rig.until { rig.status?.state == .done }
      // Counted again from nothing: none of it is there. Seen as it is told, as it is brought again at once after: a look every
      // few milliseconds misses it on a busy machine.
      let sawNothing = Mutex(false)
      let status = rig.keeper.status
      status.observe { if status.value == nil || status.value?.here == 0 { sawNothing.withLock { $0 = true } } }
      await rig.loader.clear()
      await rig.until { sawNothing.withLock { $0 } }
      #expect(sawNothing.withLock { $0 })
      await rig.until { rig.status?.state == .done }
      #expect(rig.status?.here == 10)
    }
  }
}
