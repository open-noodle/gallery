@testable import BackupKillHarness
import CryptoKit
import Foundation
import Synchronization

/// The same numbers from the same seed, on every machine.
struct SplitMix: RandomNumberGenerator {
  var state: UInt64
  init(_ seed: UInt64) { state = seed }
  mutating func next() -> UInt64 {
    state &+= 0x9E37_79B9_7F4A_7C15
    var z = state
    z = (z ^ (z >> 30)) &* 0xBF58_476D_1CE4_E5B9
    z = (z ^ (z >> 27)) &* 0x94D0_49BB_1331_11EB
    return z ^ (z >> 31)
  }
}

/// Where one life ends.
enum Kill: Hashable, Sendable, CustomStringConvertible {
  /// The nth time the process passes the point, or the server answers a request of that kind ("server …").
  case at(String, Int)
  /// This many milliseconds after the start: anywhere, a write to SQLite or a file included. Not exactly repeatable.
  case after(Int)
  /// None: the life goes on to its end (and then the camera adds photos, when the plan says so).
  case never

  var description: String {
    switch self {
    case let .at(point, nth): "\"\(point)\" #\(nth)"
    case let .after(millis): "after \(millis) ms"
    case .never: "none"
    }
  }
}

struct KillPlan: Sendable, CustomStringConvertible {
  var kills: [Kill]
  var atOnce = 1
  /// Photos the camera adds after the first death.
  var addedLater = 0
  var seed: UInt64 = 1
  /// Each kill must come: the seeded list, whose points were all passed in a life without death.
  var mustDie = false

  var description: String {
    mustDie ? "kill at \(kills.map(\.description).joined(separator: ", "))" : "seed \(seed), \(atOnce) at once, \(addedLater) added later, kills: \(kills.map(\.description).joined(separator: ", "))"
  }
}

/// How one life of the harness ended.
struct LifeEnd: Sendable {
  /// By SIGKILL.
  let wasKilled: Bool
  let status: Int32
  let report: Life.Report?
  let errors: String
  let killedAt: String?
}

/// A phone, a user on the server, and lives of the backup one after the other, each killed where the plan says.
final class KillRun: Sendable {
  let backend: any KillBackend
  let user: KillUser
  let home: URL
  let plan: KillPlan
  private let phoneState: Mutex<KillPhone>
  /// What has to be on the server in the end, by checksum.
  private let wanted = Mutex<Set<String>>([])
  /// Already on the server before the first life, by another client.
  let there = Mutex<Set<String>>([])
  /// Of each photo, its checksum and its video's.
  let truth = Mutex<[String: (sha1: String, video: String?)]>([:])
  private let random: Mutex<SplitMix>
  /// Where in `points()` the last life of `play` began.
  let lastLife = Mutex(0)

  var phone: URL { home.appendingPathComponent("phone") }
  var expected: Set<String> { wanted.withLock { $0 } }

  init(_ backend: any KillBackend, _ plan: KillPlan, root: URL) async throws {
    self.backend = backend
    self.plan = plan
    user = try await backend.newUser()
    home = root.appendingPathComponent("\(plan.seed)-\(UUID().uuidString.prefix(8))")
    try FileManager.default.createDirectory(at: home, withIntermediateDirectories: true)
    phoneState = Mutex(KillPhone())
    random = Mutex(SplitMix(plan.seed))
    // Six photos, a Live Photo, twins, and one another client of the user uploaded already.
    for n in 1...6 { try add("IMG_000\(n).HEIC") }
    try add("IMG_0100.HEIC", video: true)
    let twin = bytes()
    try add("IMG_0200.HEIC", content: twin)
    try add("IMG_0201.HEIC", content: twin)
    let other = bytes()
    try add("IMG_0300.HEIC", content: other)
    try await backend.upload(user, other, name: "IMG_0300.HEIC")
    _ = there.withLock { $0.insert(hex(CoreBackupTests.sha1(other))) }
  }

  /// Between 20 and 90 KB of bytes of this run and this user alone: a few chunks of the reader each.
  private func bytes() -> Data {
    var data = random.withLock { random in
      Data((0..<Int.random(in: 20_000...90_000, using: &random)).map { _ in UInt8.random(in: 0...255, using: &random) })
    }
    data.append(Data(user.name.utf8))
    return data
  }

  func add(_ name: String, content: Data? = nil, video: Bool = false) throws {
    let content = content ?? bytes()
    let paired = video ? bytes() : nil
    let photo = try phoneState.withLock { phone in
      let photo = try phone.add(self.phone, name: name, content: content, video: paired)
      try phone.save(self.phone)
      return photo
    }
    let sums = (hex(CoreBackupTests.sha1(content)), paired.map { hex(CoreBackupTests.sha1($0)) })
    truth.withLock { $0[photo.id] = sums }
    wanted.withLock { wanted in
      wanted.insert(sums.0)
      if let video = sums.1 { wanted.insert(video) }
    }
  }

  // Lives

  func life(_ kill: Kill?, command: String = "life", seconds: Double = 180) async throws -> LifeEnd {
    let fate = backend.fates.of(user)
    if case let .at(point, nth) = kill, point.hasPrefix("server ") { fate.aim(point, nth) } else { fate.aim(nil, 0) }
    var arguments = [
      command, "--home", home.path, "--server", backend.address, "--user-id", user.id, "--token", user.token, "--sync", backend.sync,
      "--at-once", "\(plan.atOnce)",
    ]
    if case let .at(point, nth) = kill, !point.hasPrefix("server ") { arguments += ["--kill", point, "--nth", "\(nth)"] }
    let process = Process()
    process.executableURL = KillSettings.harness
    process.arguments = arguments
    let out = Pipe(), err = Pipe()
    process.standardOutput = out
    process.standardError = err
    let ended = Latch()
    process.terminationHandler = { _ in ended.open() }
    // Read as it comes, so that a full pipe never holds the process up.
    let output = Task.detached { await Self.readAll(out.fileHandleForReading) }
    let errors = Task.detached { await Self.readAll(err.fileHandleForReading) }
    try process.run()
    fate.running(process.processIdentifier)
    if case let .after(millis) = kill {
      try await Task.sleep(for: .milliseconds(millis))
      if process.isRunning { Darwin.kill(process.processIdentifier, SIGKILL) }
    }
    var waited = 0.0
    while !ended.isOpen {
      try await Task.sleep(for: .milliseconds(10))
      waited += 0.01
      if waited > seconds {
        process.terminate()
        Darwin.kill(process.processIdentifier, SIGKILL)
        process.waitUntilExit()
        break
      }
    }
    fate.running(nil)
    let data = await output.value, text = String(decoding: await errors.value, as: UTF8.self)
    let killed = process.terminationReason == .uncaughtSignal && process.terminationStatus == SIGKILL
    let report = killed ? nil : try? JSONDecoder().decode(Life.Report.self, from: data)
    let tail = (try? String(contentsOf: home.appendingPathComponent("points.log"), encoding: .utf8))?
      .split(separator: "\n").last { $0.hasPrefix("KILLED ") }.map { String($0.dropFirst(7)) }
    return LifeEnd(
      wasKilled: killed, status: process.terminationStatus, report: report,
      errors: waited > seconds ? "took more than \(seconds) s. \(text)" : text, killedAt: fate.killed ?? tail)
  }

  /// On a thread of its own. Swift's threads are as many as the machine has cores: with three runs at once these reads held all of
  /// them on a CI Mac, and the server, which is in this process, answered nobody.
  private static func readAll(_ file: FileHandle) async -> Data {
    await withCheckedContinuation { done in
      Thread { done.resume(returning: file.readDataToEndOfFile()) }.start()
    }
  }

  /// Every point the process passed, in all its lives so far, with the server's answers.
  func points() -> [String] {
    ((try? String(contentsOf: home.appendingPathComponent("points.log"), encoding: .utf8)) ?? "")
      .split(separator: "\n").filter { !$0.hasPrefix("KILLED ") }.map(String.init)
  }

  // What must hold

  /// After any death, and at the end: nothing on the server that should not be, nothing twice, nothing called backed up that the
  /// server lacks, and every checksum the app keeps is that of the photo's bytes.
  func problems(_ report: Life.Report, server: [ServerAsset], deaths: Int) -> [String] {
    var found: [String] = []
    let expected = expected, created = backend.created(user), truth = truth.withLock { $0 }
    // Sent again only when a death may have kept the answer from the journal; what the server had before is never sent.
    for (sha1, n) in backend.sent(user) where n > 1 + deaths { found.append("\(sha1) was sent \(n) times with \(deaths) deaths") }
    for sha1 in there.withLock({ $0 }) where backend.sent(user)[sha1, default: 0] > 0 { found.append("\(sha1) was there and was sent") }
    var count: [String: Int] = [:]
    for asset in server { count[asset.sha1, default: 0] += 1 }
    for (sha1, n) in count where n > 1 { found.append("the server has \(sha1) \(n) times") }
    for sha1 in count.keys where !expected.contains(sha1) { found.append("the server has \(sha1), which is no photo of the phone") }
    for (sha1, n) in created where n > 1 { found.append("\(sha1) was created \(n) times") }
    for sha1 in there.withLock({ $0 }) where created[sha1, default: 0] > 0 { found.append("\(sha1) was there and was uploaded again") }
    let byChecksum = Dictionary(server.map { ($0.sha1, $0) }) { first, _ in first }
    for photo in report.photos {
      guard let real = truth[photo.device] else {
        found.append("\(photo.name): no such photo on the phone")
        continue
      }
      if let sha1 = photo.sha1, sha1 != real.sha1 { found.append("\(photo.name): checksum \(sha1) is not that of its bytes") }
      if let paired = photo.paired, paired != real.video { found.append("\(photo.name): video checksum \(paired) is not that of its video") }
      guard photo.standing == "backedUp" else { continue }
      guard let asset = byChecksum[real.sha1] else {
        found.append("\(photo.name) is called backed up and the server lacks it")
        continue
      }
      if let video = real.video {
        guard let moves = byChecksum[video] else {
          found.append("\(photo.name) is called backed up and the server lacks its video")
          continue
        }
        if asset.video != moves.id { found.append("\(photo.name) is called backed up and its video is not attached") }
      }
    }
    return found
  }

  /// When everything is over: all of it there once, nothing left behind.
  func endProblems(_ report: Life.Report, server: [ServerAsset], deaths: Int) -> [String] {
    var found = problems(report, server: server, deaths: deaths)
    let expected = expected, there = there.withLock { $0 }, created = backend.created(user)
    let truth = truth.withLock { $0 }
    let has = Set(server.map(\.sha1))
    for sha1 in expected.subtracting(has) { found.append("the server lacks \(sha1)") }
    for sha1 in expected.subtracting(there) where created[sha1, default: 0] != 1 {
      found.append("\(sha1) was created \(created[sha1, default: 0]) times, not once")
    }
    if report.photos.count != truth.count { found.append("\(report.photos.count) photos selected, the phone has \(truth.count)") }
    for photo in report.photos where photo.standing != "backedUp" { found.append("\(photo.name) is \(photo.standing)") }
    if report.total != truth.count || report.backedUp != truth.count || report.waiting != 0 || report.confirming != 0 {
      found.append("totals: \(report.total) photos, \(report.backedUp) backed up, \(report.waiting) waiting, \(report.confirming) confirming")
    }
    if report.hashWaiting != 0 || report.hashFailed != 0 { found.append("hashing: \(report.hashWaiting) waiting, \(report.hashFailed) failed") }
    if report.attempts != 0 || report.followups != 0 || report.manual != 0 {
      found.append("journal: \(report.attempts) attempts, \(report.followups) follow-ups, \(report.manual) manual uploads left")
    }
    if !report.staged.isEmpty { found.append("staging keeps \(report.staged)") }
    for (id, sums) in truth {
      guard let video = sums.video else { continue }
      let photo = server.first { $0.sha1 == sums.sha1 }, moves = server.first { $0.sha1 == video }
      if moves?.visibility != "hidden" { found.append("the video of \(id) is not hidden") }
      if photo?.video == nil || photo?.video != moves?.id { found.append("the video of \(id) is not attached") }
    }
    for name in ["core.sqlite", "backup.sqlite"] {
      let check = integrity(home.appendingPathComponent("app").appendingPathComponent(name))
      if check != "ok" { found.append("\(name): \(check)") }
    }
    return found
  }

  private func integrity(_ file: URL) -> String {
    let process = Process(), out = Pipe()
    process.executableURL = URL(fileURLWithPath: "/usr/bin/sqlite3")
    process.arguments = [file.path, "PRAGMA integrity_check;"]
    process.standardOutput = out
    process.standardError = out
    do {
      try process.run()
    } catch {
      return "\(error)"
    }
    let data = out.fileHandleForReading.readDataToEndOfFile()
    process.waitUntilExit()
    return String(decoding: data, as: UTF8.self).trimmingCharacters(in: .whitespacesAndNewlines)
  }

  // A whole run

  /// Dies as the plan says, looking after each death; then lives to the end and looks at everything. Empty when all held.
  func play() async throws -> [String] {
    var found: [String] = []
    var deaths = 0
    for (i, kill) in plan.kills.enumerated() {
      let end = try await life(kill == .never ? nil : kill)
      if kill == .never {
        if end.status != 0 { found.append("life \(i + 1), which was to end by itself, ended with \(end.status): \(end.errors)") }
        if let report = end.report {
          found += try await problems(report, server: backend.assets(user), deaths: deaths).map { "after life \(i + 1): \($0)" }
        }
        if i == 0 { for n in 0..<plan.addedLater { try add("IMG_9\(n)00.HEIC", video: n % 2 == 1) } }
        continue
      }
      if !end.wasKilled {
        if plan.mustDie { found.append("life \(i + 1) never came to \(kill)") }
        // Done before the point came: the rest of the plan has nothing to kill.
        if end.status != 0 { found.append("life \(i + 1) (\(kill)) ended with \(end.status): \(end.errors)") }
        break
      }
      deaths += 1
      if i == 0 { for n in 0..<plan.addedLater { try add("IMG_9\(n)00.HEIC", video: n % 2 == 1) } }
      let look = try await life(nil, command: "report")
      guard let report = look.report else {
        found.append("no report after death \(i + 1) (\(kill)): \(look.status) \(look.errors)")
        continue
      }
      found += try await problems(report, server: backend.assets(user), deaths: deaths).map {
        "after death \(i + 1) (\(end.killedAt ?? "\(kill)")): \($0)"
      }
    }
    lastLife.withLock { $0 = points().count }
    let last = try await life(nil)
    guard last.status == 0, let report = last.report else {
      return found + ["the last life ended with \(last.status): \(last.errors) \(last.report.map { "\($0)" } ?? "")"]
    }
    return found + (try await endProblems(report, server: backend.assets(user), deaths: deaths))
  }

  /// Unless `GALLERY_KILL_KEEP` is set, to look at afterwards.
  func remove() { if KillSettings.environment["GALLERY_KILL_KEEP"] == nil { try? FileManager.default.removeItem(at: home) } }
}
