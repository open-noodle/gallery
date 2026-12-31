@testable import CoreAPI
@testable import CoreBackup
@testable import CoreDB
@testable import CoreDevice
@testable import CoreHTTP
import CoreModel
import Foundation
import Synchronization
import Testing

/// Never returns. What is left of a process that ended stays where it was.
func forever() async { await withUnsafeContinuation { (_: UnsafeContinuation<Void, Never>) in } }

/// A phone and a server where everything there is to do is to be done.
struct Everything {
  let install: Install
  let cloud: Cloud
  /// All bytes that have to be on the server in the end, as checksums.
  var expected = Set<String>()

  static func make() async throws -> Everything {
    let cloud = try await Cloud(), install = Install()
    var all = Everything(install: install, cloud: cloud)
    let app = try await App(install, cloud)
    let phone = install.phone
    try await app.signIn()
    phone.add("edited.HEIC", content: "original")
    try await app.scan()
    try await app.choose()
    try await app.run()
    phone.edit(phone.visible()[0].id, "edited")
    phone.add("plain.HEIC", content: "plain")
    phone.add("live.HEIC", content: "still", video: "moves")
    phone.add("there.HEIC", content: "there")
    phone.add("twin1.HEIC", content: "twin")
    phone.add("twin2.HEIC", content: "twin")
    phone.add("repair.HEIC", content: "lame", video: "cure")
    phone.offload(phone.add("cloud.HEIC", content: "from iCloud"))
    phone.offload(phone.add("cloudlive.HEIC", content: "far still", video: "far moves"))
    let kept = cloud.store("anna", "kept")
    phone.add("duplicate.HEIC", content: "duplicate")
    cloud.resolve(kept: kept.id, gone: cloud.store("anna", "duplicate"))
    cloud.store("anna", "lame")
    try await app.scan()
    _ = await app.sync.sync()
    cloud.store("anna", "there")
    let photo = try #require(phone.visible().first { $0.name == "plain.HEIC" })
    let row = try #require(try await app.engine.parts.facts.find(DeviceKey(photo.id))).row
    _ = try await app.engine.upload([try #require(AssetRef(row: row, device: DeviceKey(photo.id)))])
    await app.close()
    cloud.forget()
    let contents = [
      "original", "edited", "plain", "still", "moves", "there", "twin", "lame", "cure", "from iCloud", "far still", "far moves",
      "kept",
    ]
    all.expected = Set(contents.map { hex(sha1(Data($0.utf8))) })
    return all
  }

  /// Runs a new process until there is nothing to do, and looks at everything.
  func settles(_ what: String, sourceLocation: SourceLocation = #_sourceLocation) async throws {
    let app = try await App(install, cloud)
    for _ in 0..<6 {
      _ = try await app.run()
      app.later(Backoff.longest)
    }
    #expect(app.staging.isEmpty, "\(what)", sourceLocation: sourceLocation)
    #expect(try await app.attempts().isEmpty, "\(what)", sourceLocation: sourceLocation)
    let status = try await app.status()
    #expect(
      status.totals.map { [$0.total, $0.backedUp, $0.keptAsDuplicate, $0.waiting] } == [10, 9, 1, 0], "\(what): \(status)",
      sourceLocation: sourceLocation
    )
    #expect(try await app.journal.followups(app.account).isEmpty, "\(what)", sourceLocation: sourceLocation)
    #expect(try await app.engine.manualUploads().isEmpty, "\(what)", sourceLocation: sourceLocation)
    look(what, sourceLocation: sourceLocation)
    await app.close()
  }

  /// Whole and once, linked and stacked.
  func look(_ what: String, sourceLocation: SourceLocation = #_sourceLocation) {
    let there = cloud.of("anna").map { hex($0.sha1) }
    #expect(Set(there) == expected && there.count == expected.count, "\(what)", sourceLocation: sourceLocation)
    var created: [String: Int] = [:]
    for case let .uploaded(sha1, true, _) in cloud.events { created[sha1, default: 0] += 1 }
    #expect(created.values.allSatisfy { $0 == 1 }, "\(what): \(created)", sourceLocation: sourceLocation)
    #expect(!cloud.events.contains(.deleted), sourceLocation: sourceLocation)
    func asset(_ content: String) -> Cloud.Asset? { cloud.of("anna").first { $0.sha1 == sha1(Data(content.utf8)) } }
    for (still, video) in [("still", "moves"), ("lame", "cure"), ("far still", "far moves")] {
      let id = asset(video)?.id
      #expect(
        id != nil && asset(still)?.video == id && asset(video)?.visibility == "hidden", "\(what): \(still)",
        sourceLocation: sourceLocation)
    }
    let pair = Set([asset("edited")?.id, asset("original")?.id].compactMap(\.self))
    for case let .stacked(ids) in cloud.events {
      #expect(Set(ids) == pair && ids.first == asset("edited")?.id, "\(what)", sourceLocation: sourceLocation)
    }
    #expect(
      asset("edited")?.stack != nil && asset("edited")?.stack == asset("original")?.stack, "\(what)",
      sourceLocation: sourceLocation)
  }
}

/// Kills the process at every step it takes: no photo is lost, none is sent without asking, nothing stays behind.
@Suite(.timeLimit(.minutes(10)))
struct DeathTests {
  /// The nth time something happens.
  private struct Moment: Hashable {
    let name: String
    let nth: Int
  }

  private final class Fate: Sendable {
    private struct State {
      var seen: [String: Int] = [:]
      var isDead = false
    }

    private let state = Mutex(State())
    private let moment: Moment?
    let died = Latch()
    init(_ moment: Moment?) { self.moment = moment }

    var isDead: Bool { state.withLock { $0.isDead } }
    var moments: [Moment] {
      state.withLock { $0.seen }.flatMap { name, count in (1...count).map { Moment(name: name, nth: $0) } }
    }

    /// True once it is dead.
    func tick(_ name: String) -> Bool {
      let (dies, isDead) = state.withLock { state in
        state.seen[name, default: 0] += 1
        let dies = moment == Moment(name: name, nth: state.seen[name] ?? 0)
        if dies { state.isDead = true }
        return (dies, state.isDead)
      }
      if dies { died.open() }
      return isDead
    }

    func step(_ name: String) async { if tick(name) { await forever() } }
  }

  /// Ends at `moment`, if there is one. Returns all there were.
  private func life(_ all: Everything, _ moment: Moment?, atOnce: Int, inServer: Bool) async throws -> (
    died: Bool, moments: [Moment]
  ) {
    let fate = Fate(moment)
    var limits = UploadLimits()
    limits.inFront = atOnce
    let app = try await App(all.install, all.cloud, limits: limits)
    if inServer {
      // The server has done what it was asked, and nobody hears of it.
      all.cloud.after.value = { request, reply in
        guard request.path.hasPrefix("/api/assets") || request.path == "/api/stacks" else { return reply }
        let path =
          request.path.contains("check") || request.path == "/api/stacks" || request.path == "/api/assets"
          ? request.path : "asset"
        return fate.tick("\(request.method) \(path)") ? Reply(hangsUp: true) : reply
      }
      app.onStep.value = { _ in if fate.isDead { await forever() } }
    } else {
      app.onStep.value = { await fate.step($0) }
    }
    let over = Latch()
    let running = Task.detached { [engine = app.engine] in
      _ = try? await engine.run(.front, RunBudget())
      over.open()
    }
    while !fate.died.isOpen, !over.isOpen { try await Task.sleep(for: .milliseconds(2)) }
    let died = fate.isDead
    if !died { await app.engine.stop() }
    // What was on its way hangs up.
    app.wire.endAll()
    await app.journal.close()
    await app.db.close()
    if !died { _ = await running.value }
    all.cloud.after.value = { $1 }
    return (died, fate.moments)
  }

  /// The same of a burst long enough to be stacked in more than one go: whatever the process was doing, every frame arrives
  /// once and they end up as one stack under the cover.
  @Test(arguments: [(1, false), (3, true)])
  func aDeathAnywhereInABurstLosesNoFrameAndLeavesOneStack(_ atOnce: Int, _ inServer: Bool) async throws {
    let names = ["cover.HEIC"] + (1...11).map { String(format: "b%02d.HEIC", $0) }
    func make() async throws -> Everything {
      let cloud = try await Cloud(), install = Install()
      let app = try await App(install, cloud)
      let phone = install.phone
      try await app.signIn()
      let cover = phone.add(names[0])
      _ = phone.frames(of: cover, names[1], names[2], names[3], names[4], names[5], names[6], names[7], names[8], names[9],
        names[10], names[11])
      try await app.scan()
      try await app.choose()
      await app.close()
      return Everything(install: install, cloud: cloud)
    }
    func settles(_ all: Everything, _ what: String) async throws {
      let app = try await App(all.install, all.cloud)
      for _ in 0..<6 {
        _ = try await app.run()
        app.later(Backoff.longest)
      }
      #expect(all.cloud.stacks == [names], "\(what)")
      #expect(all.cloud.of("anna").count == names.count, "\(what)")
      #expect(try await app.totals().backedUp == names.count, "\(what)")
      #expect(try await app.journal.followups(app.account).isEmpty, "\(what)")
      #expect(try await app.attempts().isEmpty, "\(what)")
      await app.close()
    }

    let one = try await make()
    let moments = try await life(one, nil, atOnce: atOnce, inServer: inServer).moments
    try await settles(one, "no death")
    one.cloud.stop()
    var deaths = Set<String>()
    for moment in moments.sorted(by: { ($0.name, $0.nth) < ($1.name, $1.nth) }) {
      let all = try await make()
      if try await life(all, moment, atOnce: atOnce, inServer: inServer).died { deaths.insert(moment.name) }
      try await settles(all, "death at \(moment)")
      all.cloud.stop()
    }
    #expect(deaths.contains(inServer ? "POST /api/stacks" : "burst: before"), "\(deaths)")
  }

  /// One at a time, and three at once, with others under way beside what it is.
  @Test(arguments: [(1, false), (3, false), (3, true)])
  func aDeathAnywhereLosesNoPhotoSendsNoneTwiceAndLeavesNothingBehind(_ atOnce: Int, _ inServer: Bool) async throws {
    let one = try await Everything.make()
    let moments = try await life(one, nil, atOnce: atOnce, inServer: inServer).moments
    try await one.settles("no death")
    one.cloud.stop()
    var deaths = Set<String>()
    for moment in moments.sorted(by: { ($0.name, $0.nth) < ($1.name, $1.nth) }) {
      let all = try await Everything.make()
      if try await life(all, moment, atOnce: atOnce, inServer: inServer).died { deaths.insert(moment.name) }
      try await all.settles("death at \(moment)")
      all.cloud.stop()
    }
    #expect(moments.count > (inServer ? 12 : 60), "\(moments.count)")
    if inServer {
      #expect(deaths == ["POST /api/assets", "POST /api/assets/bulk-upload-check", "POST /api/stacks", "PATCH asset"], "\(deaths)")
    } else {
      for step in [
        "check", "upload photo", "upload pairedVideo", "journal video", "journal sending", "journal accept", "attach",
        "journal attached", "stack",
        "journal follow-up done", "journal settled", "journal recover",
      ] { #expect(deaths.contains("\(step): before") && deaths.contains("\(step): after"), "\(step)") }
    }
  }

  /// Every call to the server, and every look at the library, goes wrong once.
  @Test(arguments: ["hangs up", "hangs up after", "500", "page", "library"])
  func whateverCallFailsOnceItIsMadeUpFor(_ kind: String) async throws {
    var at = 0
    while true {
      let all = try await Everything.make()
      let app = try await App(all.install, all.cloud)
      let count = Shared(0), hit = Shared(false), number = at
      @Sendable func isIt(_ request: Received) -> Bool {
        guard request.path != "/api/server/ping", request.path != "/api/users/me" else { return false }
        count.change { $0 += 1 }
        if count.value == number + 1 { hit.value = true }
        return count.value == number + 1
      }
      switch kind {
      case "hangs up": all.cloud.before.value = { isIt($0) ? Reply(hangsUp: true) : nil }
      case "500": all.cloud.before.value = { isIt($0) ? .json(#"{"message":"x"}"#, 500) : nil }
      case "page": all.cloud.before.value = { isIt($0) ? .page() : nil }
      case "library":
        let from = all.install.phone.reads
        all.install.phone.onRead { read in
          guard read == from + number else { return }
          hit.value = true
          throw LibraryUnavailable("once")
        }
      default: all.cloud.after.value = { isIt($0) ? Reply(hangsUp: true) : $1 }
      }
      _ = try await app.run()
      all.cloud.before.value = { _ in nil }
      all.cloud.after.value = { $1 }
      all.install.phone.onRead(nil)
      await app.close()
      try await all.settles("\(kind) at call \(at)")
      all.cloud.stop()
      if !hit.value { break }
      at += 1
    }
    #expect(at > 12, "\(at) calls")
  }

  /// The same photo, and the process ends with it time and again.
  @Test func aPhotoWithWhichTheProcessEndsTimeAndAgainLetsOthersGo() async throws {
    let cloud = try await Cloud(), install = Install()
    var limits = UploadLimits()
    limits.inFront = 1
    var app = try await App(install, cloud, limits: limits)
    try await app.signIn()
    app.phone.add("good.HEIC")
    app.phone.add("bad.HEIC")
    try await app.scan()
    try await app.choose()
    await app.close()
    let bad = try #require(app.phone.visible().first { $0.name == "bad.HEIC" }).id
    for _ in 0..<3 {
      app = try await App(install, cloud, limits: limits)
      let died = Latch()
      install.phone.onOpen { id, _, _ in
        guard id == bad else { return }
        died.open()
        await forever()
      }
      let engine = app.engine
      Task.detached { _ = try? await engine.run(.front, RunBudget()) }
      await died.wait(20)
      app.wire.endAll()
      await app.journal.close()
      await app.db.close()
    }
    #expect(cloud.uploads.isEmpty)
    install.phone.onOpen { id, _, _ in if id == bad { await forever() } }
    app = try await App(install, cloud, limits: limits)
    #expect(try await app.run().uploaded == 1)
    #expect(cloud.uploads == ["good.HEIC"])
    install.phone.onOpen(nil)
    app.later(Backoff.longest)
    #expect(try await app.run().uploaded == 1)
    await app.close()
    cloud.stop()
  }
}
