import Foundation
import Synchronization
import Testing

/// G1 (spec 11, 8.1): the backup engine in a process of its own, killed with SIGKILL at every phase (index, hash, reading to
/// staging, upload, journal writes, the server's answers), started again until it is done, and held against the server.
///
///     GALLERY_KILLS=seeded swift test --manifest-cache none --filter BackupKillTests     # the list (nightly)
///     GALLERY_KILLS=random GALLERY_KILL_RUNS=50 swift test …                            # fifty new seeds (nightly)
///     GALLERY_KILLS=random GALLERY_KILL_SEEDS=4242,17 swift test …                      # these seeds again
///
/// `GALLERY_KILL_SERVER=gallery GNA_TESTSERVERS=<offset>` runs them against `gallery-android/tools/testserver.sh up gallery`.
@Suite(.serialized, .enabled(if: !KillSettings.which.isEmpty, "GALLERY_KILLS is not set: seeded, random or both"))
struct BackupKillTests {
  static func backend() async throws -> any KillBackend {
    switch KillSettings.server {
    case "gallery", "immich":
      let offset = try #require(KillSettings.offset, "GNA_TESTSERVERS is the port offset of testserver.sh's servers")
      return try await RealKillBackend(port: (KillSettings.server == "gallery" ? 24811 : 24813) + offset)
    default:
      return try await FakeKillBackend()
    }
  }

  /// Where each run keeps its phone and app. A run that failed is left there (`GALLERY_KILL_KEEP` keeps all).
  static let root = (KillSettings.environment["GALLERY_KILL_ROOT"].map { URL(fileURLWithPath: $0) } ?? URL.temporaryDirectory)
    .appendingPathComponent("gallery-kills-\(ProcessInfo.processInfo.processIdentifier)")

  /// A point of each phase. A hook that goes away, or a phase that stops passing it, fails the suite instead of shrinking it.
  static let phases = [
    "index put: before", "index put: after", "index finish: before", "index finish: after", "index choose: after",
    "hash store: before", "hash store: after", "read hash photo", "read hash video",
    "read upload photo", "read upload video", "step check: before", "step check: after",
    "step upload photo: before", "step upload photo: after", "step upload pairedVideo: before", "step upload pairedVideo: after",
    "step journal sending: before", "step journal sending: after", "step journal reading: after", "hash uploaded: before",
    "step journal accept: before", "step journal accept: after",
    "server POST /api/assets", "server POST /api/assets/bulk-upload-check",
  ]

  /// Every point of the last life of a plan in which nothing dies, with how often it is passed.
  static func discover(_ backend: any KillBackend, _ plan: KillPlan = KillPlan(kills: [], seed: 1)) async throws -> [String: Int] {
    let run = try await KillRun(backend, plan, root: root)
    defer { run.remove() }
    let problems = try await run.play()
    #expect(problems.isEmpty, "lives without death: \(problems)")
    var counts: [String: Int] = [:]
    for point in run.points().dropFirst(run.lastLife.withLock { $0 }) + backend.fates.of(run.user).points {
      counts[point, default: 0] += 1
    }
    return counts
  }

  /// Points a timer brings (checksums taken over from the server's iCloud ids, 2 s after a sync): a life may be over before.
  static let timed: Set<String> = ["hash inherit: before", "hash inherit: after"]

  /// First, middle and last passing of every point. The first must be reached. A later one may not be: how many rounds a life takes,
  /// and so how often it looks at the library, depends on timing (seen 2026-12-10: "index days: after" #2 never came).
  /// A plan whose life ends before its point is still checked to the end.
  static func seeded(_ counts: [String: Int], before: [Kill] = [], addedLater: Int = 0) -> [KillPlan] {
    counts.keys.sorted().flatMap { point in
      let count = counts[point] ?? 1
      return Set([1, (count + 1) / 2, count]).sorted().map {
        KillPlan(kills: before + [.at(point, $0)], addedLater: addedLater, mustDie: $0 == 1 && !Self.timed.contains(point))
      }
    }
  }

  /// Runs plans side by side and records each that fails, with what it takes to run it again.
  static func play(_ backend: any KillBackend, _ plans: [KillPlan]) async throws -> Int {
    let failed = Mutex(0)
    try await withThrowingTaskGroup(of: Void.self) { group in
      var next = plans.makeIterator()
      func start() {
        guard let plan = next.next() else { return }
        group.addTask {
          let run = try await KillRun(backend, plan, root: root)
          var problems = try await run.play()
          if problems.isEmpty { run.remove() } else {
            problems.insert("home \(run.home.path)", at: 0)
            failed.withLock { $0 += 1 }
            Issue.record(Comment(rawValue: "\(plan)\n  " + problems.joined(separator: "\n  ")))
          }
        }
      }
      for _ in 0..<max(1, KillSettings.parallel) { start() }
      while try await group.next() != nil { start() }
    }
    return failed.withLock { $0 }
  }

  @Test(.enabled(if: KillSettings.seeded), .timeLimit(.minutes(60)))
  func everyPointIsKilledAtItsFirstMiddleAndLastPassing() async throws {
    let backend = try await Self.backend()
    defer { backend.stop() }
    let counts = try await Self.discover(backend)
    for phase in Self.phases { #expect(counts[phase, default: 0] > 0, "no life passes \"\(phase)\"") }
    // And a life after one that finished, in which the camera added a photo and a Live Photo: the index's look at what changed.
    let later = try await Self.discover(backend, KillPlan(kills: [.never], addedLater: 2, seed: 1))
    for phase in ["index put: after", "index finish: before", "hash store: after", "step upload photo: after"] {
      #expect(later[phase, default: 0] > 0, "no later life passes \"\(phase)\"")
    }
    let plans = Self.seeded(counts) + Self.seeded(later, before: [.never], addedLater: 2)
    let failed = try await Self.play(backend, plans)
    #expect(failed == 0, "\(failed) of \(plans.count) seeded kills failed")
  }

  /// A seed is a whole run: how many die and where, how many go at once, the photos' sizes and what the camera adds meanwhile.
  static func plan(_ seed: UInt64, _ counts: [String: Int]) -> KillPlan {
    var random = SplitMix(seed)
    let points = counts.keys.sorted()
    var plan = KillPlan(kills: [], atOnce: Int.random(in: 1...3, using: &random), seed: seed)
    plan.addedLater = Int.random(in: 0...3, using: &random) == 0 ? Int.random(in: 1...3, using: &random) : 0
    for _ in 0..<Int.random(in: 1...4, using: &random) {
      if Int.random(in: 0..<5, using: &random) == 0 {
        plan.kills.append(.after(Int.random(in: 50...2000, using: &random)))
      } else {
        let point = points[Int.random(in: 0..<points.count, using: &random)]
        plan.kills.append(.at(point, Int.random(in: 1...max(1, counts[point] ?? 1), using: &random)))
      }
    }
    return plan
  }

  @Test(.enabled(if: KillSettings.random), .timeLimit(.minutes(120)))
  func randomRunsLoseNothing() async throws {
    let backend = try await Self.backend()
    defer { backend.stop() }
    let counts = try await Self.discover(backend)
    let seeds: [UInt64] =
      KillSettings.seeds.isEmpty
      ? (0..<KillSettings.runs).map { _ in UInt64.random(in: 1_000_000...999_999_999) }
      : KillSettings.seeds.split(separator: ",").compactMap { UInt64($0.trimmingCharacters(in: .whitespaces)) }
    let plans = seeds.map { Self.plan($0, counts) }
    // In the log of every run, so that a failure is repeated with its seed.
    print("kill seeds: \(seeds.map(String.init).joined(separator: ","))")
    let failed = try await Self.play(backend, plans)
    #expect(failed == 0, "\(failed) of \(plans.count) random runs failed; run one again with GALLERY_KILLS=random GALLERY_KILL_SEEDS=<seed>")
  }
}
