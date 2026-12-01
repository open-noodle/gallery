@testable import CoreAPI
@testable import CoreBackup
@testable import CoreDB
@testable import CoreDevice
@testable import CoreHTTP
import CoreModel
import Foundation
import Synchronization
import Testing

struct Dice: RandomNumberGenerator {
  private var state: UInt64
  init(_ seed: UInt64) { state = seed }

  mutating func next() -> UInt64 {
    state &+= 0x9E37_79B9_7F4A_7C15
    var z = state
    z = (z ^ (z >> 30)) &* 0xBF58_476D_1CE4_E5B9
    z = (z ^ (z >> 27)) &* 0x94D0_49BB_1331_11EB
    return z ^ (z >> 31)
  }

  mutating func roll(_ sides: Int) -> Int { Int.random(in: 0..<sides, using: &self) }
}

/// Whatever happens, in whatever order: every photo arrives, once, whole and for whom it was meant. `GALLERY_SEEDS` says how many
/// seeds, `GALLERY_SEED` one of them alone.
@Suite(.timeLimit(.minutes(30)))
struct FaultTests {
  static var seeds: [UInt64] {
    let environment = ProcessInfo.processInfo.environment
    if let one = environment["GALLERY_SEED"].flatMap(UInt64.init) { return [one] }
    return Array(1...UInt64(environment["GALLERY_SEEDS"].flatMap(UInt64.init) ?? 12))
  }

  /// What was ever on the phone, and what the server lost on purpose.
  private final class Ledger: Sendable {
    let contents = Shared(Set<Data>())
    let lost = Shared(Set<Data>())
    let story = Events()

    func knew(_ phone: Phone) {
      for photo in phone.state.withLock({ Array($0.photos.values) }) {
        contents.change {
          $0.insert(sha1(photo.content))
          if let video = photo.video { $0.insert(sha1(video)) }
        }
      }
    }
  }

  @Test(arguments: FaultTests.seeds)
  func whateverHappensEveryPhotoArrivesOnceWholeAndForWhomItWasMeant(_ seed: UInt64) async throws {
    var dice = Dice(seed)
    let isGallery = dice.roll(4) != 0
    let cloud = try await Cloud(isGallery: isGallery), install = Install(), ledger = Ledger()
    install.wall.value = 1_800_000_000_000
    let phone = install.phone
    var limits = UploadLimits()
    limits.check = 1 + dice.roll(6)
    limits.page = 1 + dice.roll(8)
    limits.top = 1 + dice.roll(4)
    var app = try await App(install, cloud, limits: limits, stagingCap: 40)
    try await app.signIn()
    for n in 0..<(3 + dice.roll(8)) { add(phone, n, &dice) }
    ledger.knew(phone)
    try await app.scan()
    try await app.choose()
    var next = 100
    for round in 0..<14 {
      let faults = Dice(dice.next())
      rig(cloud, ledger, faults, isCalm: dice.roll(3) == 0)
      switch dice.roll(12) {
      case 0, 1:
        next += 1
        add(phone, next, &dice)
      case 2:
        if let photo = pick(phone, &dice) { phone.edit(photo, "edited \(round) \(dice.roll(3))") }
      case 3:
        if let photo = pick(phone, &dice) { phone.offload(photo, dice.roll(2) == 0) }
      case 4:
        if let photo = pick(phone, &dice) { phone.purge(photo) }
      case 5: serverSide(cloud, ledger, phone, &dice)
      case 6: install.wall.change { $0 += Int64(dice.roll(3) - 1) * 1_000_000_000 }
      case 7:
        // The process ends here.
        await app.close()
        app = try await App(install, cloud, limits: limits, stagingCap: 40)
      case 8:
        let free = dice.roll(2) == 0
        install.free.value = free ? .max : 10
      case 9: install.network.set(NetworkCost(isConnected: dice.roll(5) != 0, isCellular: dice.roll(2) == 0))
      case 10:
        if dice.roll(2) == 0 {
          try await app.signIn("ben")
          _ = try? await app.run()
          #expect(cloud.of("ben").isEmpty, "seed \(seed)")
        }
        try await app.signIn("anna")
      default:
        if let photo = pick(phone, &dice), let row = try await app.engine.parts.facts.find(DeviceKey(photo))?.row,
           let ref = AssetRef(row: row, device: DeviceKey(photo)) { _ = try await app.engine.upload([ref]) }
      }
      ledger.knew(phone)
      if app.sessions.active == nil { try await app.signIn() }
      app.sync.isBroken.value = dice.roll(4) == 0
      if dice.roll(5) == 0 { try await app.journal.limit(full: true) }
      let scanning = app, when = dice.roll(3)
      if when != 0 { try await scanning.scan() }
      let task = Task { [app] in _ = try? await app.run() }
      if dice.roll(3) == 0 {
        try await Task.sleep(for: .milliseconds(dice.roll(30)))
        switch dice.roll(3) {
        case 0: app.wire.endAll()
        case 1: task.cancel()
        default: if let photo = pick(phone, &dice) { phone.edit(photo, "edited while \(round)") }
        }
      }
      try await within(60) { await task.value }
      ledger.knew(phone)
      try await app.journal.limit(full: false)
    }
    // Everything is well again.
    cloud.before.value = { _ in nil }
    cloud.after.value = { $1 }
    install.free.value = .max
    install.network.set(NetworkCost())
    app.sync.isBroken.value = false
    if app.sessions.active?.session.account.userId != Cloud.id("anna") { try await app.signIn() }
    try await app.choose()
    for _ in 0..<8 {
      try await app.scan()
      // What was changed on the server.
      _ = await app.sync.sync()
      let result = try await app.run()
      ledger.story.add("\(result), staged \(app.staging.total), \(app.kept.keys.map(\.localIdentifier)) \(try await app.attempts().map { "\($0.device.localIdentifier) \($0.phase) \($0.error.map { "\($0)" } ?? "-")" })")
      app.later(Backoff.longest)
    }
    try await look(app, cloud, ledger, seed)
    await app.close()
    cloud.stop()
  }

  private func look(_ app: App, _ cloud: Cloud, _ ledger: Ledger, _ seed: UInt64) async throws {
    let what = "seed \(seed), gallery \(cloud.isGallery)\n\(ledger.story.all.suffix(40).joined(separator: "\n"))\n\(app.logged.all.suffix(10))"
    let there = cloud.of("anna")
    let bySha1 = Dictionary(grouping: there, by: \.sha1)
    #expect(bySha1.values.allSatisfy { $0.count == 1 }, "\(what)")
    // Nothing torn, nothing made up.
    for asset in there where asset.fields["deviceId"] != nil { #expect(ledger.contents.value.contains(asset.sha1), "\(asset.name)\n\(what)") }
    let kept = cloud.state.withLock { $0.tombstones }
    for photo in app.phone.visible() {
      let sha1 = CoreBackupTests.sha1(photo.content)
      let isKept = kept["anna" + hex(sha1)] != nil && cloud.isGallery
      let asset = bySha1[sha1]?.first
      if asset == nil, !isKept {
        let item = try await app.engine.parts.facts.find(DeviceKey(photo.id))
        let remote = try await app.db.read { try $0.query("SELECT id, name, mark, deleted_at FROM remote_asset WHERE checksum = ?1", sha1) { "\($0.id(0)) \($0.text(1)) \($0.long(2))" } }
        let events = cloud.events.filter { "\($0)".contains(hex(sha1)) }
        Issue.record("\(remote) \(events) \(try await app.journal.accepted(app.account)) ALL \(there.map { "\($0.name) \(hex($0.sha1).prefix(5)) \($0.owner)" }) \(photo) is missing, \(hex(sha1)); \(item.map { "\($0)" } ?? "no row") \(item?.sha1.map(hex) ?? "-")\n\(what)")
      }
      if let video = photo.video, let asset, !asset.isTrashed {
        let there = bySha1[CoreBackupTests.sha1(video)]?.first
        let isLinked = asset.video != nil || kept["anna" + hex(CoreBackupTests.sha1(video))] != nil || there?.isTrashed == true
        #expect(isLinked, "\(photo.name) has no video\n\(what)")
      }
    }
    #expect(cloud.of("ben").isEmpty, "\(what)")
    #expect(!cloud.events.contains(.deleted) && !cloud.server.requests.contains { $0.method == "DELETE" })
    var created: [String: Int] = [:]
    for case let .uploaded(sha1, true, _) in cloud.events { created[sha1, default: 0] += 1 }
    for (sha1, count) in created where count > 1 {
      #expect(ledger.lost.value.contains { hex($0) == sha1 }, "\(sha1) was made \(count) times\n\(what)")
    }
    // What is said of it is true.
    let totals = try await app.totals()
    #expect(totals.waiting == 0 && totals.confirming == 0, "\(totals)\n\(what)")
    let untrashed = app.phone.visible().filter { photo in bySha1[CoreBackupTests.sha1(photo.content)]?.first.map { !$0.isTrashed } ?? false }
    #expect(totals.backedUp <= untrashed.count && totals.backedUp + totals.needsAttention >= untrashed.count, "\(totals)\n\(what)")
    #expect(app.staging.isEmpty, "\(what)")
    for ids in cloud.events.compactMap({ if case let .stacked(ids) = $0 { ids } else { nil } }) { #expect(Set(ids).count == ids.count) }
  }

  private func add(_ phone: Phone, _ n: Int, _ dice: inout Dice) {
    let content = dice.roll(5) == 0 ? "twin" : "content \(n) " + String(repeating: "x", count: dice.roll(60))
    let id = switch dice.roll(5) {
    case 0: phone.add("\(n).HEIC", content: content, video: "moves \(n)")
    case 1: phone.add("\(n).MOV", content: content, isVideo: true)
    default: phone.add("\(n).HEIC", content: content)
    }
    if dice.roll(4) == 0 { phone.offload(id) }
  }

  private func pick(_ phone: Phone, _ dice: inout Dice) -> String? {
    let all = phone.visible().map(\.id).sorted()
    return all.isEmpty ? nil : all[dice.roll(all.count)]
  }

  private func serverSide(_ cloud: Cloud, _ ledger: Ledger, _ phone: Phone, _ dice: inout Dice) {
    let all = cloud.of("anna").sorted { $0.id.low < $1.id.low }
    guard !all.isEmpty else { return }
    let asset = all[dice.roll(all.count)]
    switch dice.roll(4) {
    case 0:
      ledger.lost.change { $0.insert(asset.sha1) }
      cloud.delete(asset.id)
    case 1: cloud.edit(asset.id) { $0.isTrashed.toggle() }
    case 2:
      // Somebody else's photo with the same bytes says nothing.
      let theirs = all[dice.roll(all.count)]
      _ = theirs
    default:
      // Resolved as a duplicate of another: the photo stays, as another.
      let kept = all[dice.roll(all.count)]
      guard kept.id != asset.id, cloud.isGallery, asset.visibility != "hidden", kept.visibility != "hidden", kept.video == nil, asset.video == nil
      else { return }
      ledger.lost.change { $0.insert(asset.sha1) }
      cloud.resolve(kept: kept.id, gone: asset)
    }
  }

  /// One answer in a few is not what it should be.
  private func rig(_ cloud: Cloud, _ ledger: Ledger, _ dice: Dice, isCalm: Bool) {
    if isCalm {
      cloud.before.value = { _ in nil }
      cloud.after.value = { $1 }
      return
    }
    let box = DiceBox(dice)
    cloud.before.value = { request in
      guard request.path != "/api/server/ping", request.path != "/api/users/me" else { return nil }
      switch box.roll(24) {
      case 0: return told(Reply(hangsUp: true), "before", request)
      case 1: return told(.json(#"{"message":"x"}"#, 500), "before", request)
      case 2: return told(.page(502), "before", request)
      case 3: return told(.page(), "before", request)
      case 4 where request.path == "/api/assets": return told(.json(#"{"message":"Checksum mismatch"}"#, 400), "before", request)
      case 5 where request.path == "/api/assets": return told(.page(413), "before", request)
      default: return nil
      }
    }
    cloud.after.value = { request, reply in
      guard request.path != "/api/server/ping", request.path != "/api/users/me" else { return reply }
      switch box.roll(24) {
      case 0: return told(Reply(hangsUp: true), "after", request)
      case 1: return told(.json("{}", 201), "after", request)
      case 2: return told(.json(#"{"message":"x"}"#, 500), "after", request)
      case 3: return told(.json(#"{"id""#, 200), "after", request)
      default: return reply
      }
    }
    @Sendable func told(_ reply: Reply, _ when: String, _ request: Received) -> Reply {
      ledger.story.add("\(when) \(request.method) \(request.path) \(Form(request)?.fileName ?? ""): \(reply.hangsUp ? "hangs up" : "\(reply.code)")")
      return reply
    }
  }

  private final class DiceBox: Sendable {
    private let dice: Mutex<Dice>
    init(_ dice: Dice) { self.dice = Mutex(dice) }
    func roll(_ sides: Int) -> Int { dice.withLock { $0.roll(sides) } }
  }
}
