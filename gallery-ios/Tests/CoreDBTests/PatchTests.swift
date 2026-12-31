import CoreAPI
import CoreModel
import Foundation
import Testing
@testable import CoreDB

/// What the user changed, against a stream that began before and one that began after.
struct PatchTests {
  private static let now = millis("2026-01-01T00:00:00Z")

  /// A change, where it shows, and a line of the server's that says `value`.
  struct Case: CustomTestStringConvertible, Sendable {
    let testDescription: String
    let field: String
    let before: StoredValue
    let after: StoredValue
    /// Another device's change.
    let other: StoredValue
    let change: @Sendable (World) async throws -> Void
    let line: @Sendable (World, StoredValue) async throws -> Void
    /// Where it is.
    var table = "remote_asset", row = "a"

    func read(_ w: World) async throws -> StoredValue {
      let value = try await w.db.read { [field, table, row] in
        try $0.single("SELECT \(field) FROM \(table) WHERE id = ?1", w.id(row)) { $0.value(0) } ?? .null
      }
      return value.id.map { .text(w.name($0)) } ?? value
    }
  }

  static let cases: [Case] = [
    Case(
      testDescription: "favorite, by the photo", field: "is_favorite", before: .long(0), after: .long(1), other: .long(0),
      change: { w in try await w.db.write { try $0.patchFavorites([w.id("a")], true, at: now) } },
      line: { w, value in try await w.asset("a", favorite: value == .long(1)) }
    ),
    Case(
      testDescription: "favorite, by the viewer's stream", field: "is_favorite", before: .long(0), after: .long(1), other: .long(0),
      change: { w in try await w.db.write { try $0.patchFavorites([w.id("a")], true, at: now) } },
      line: { w, value in try await w.db.write { try $0.setFavorite(w.id("a"), value == .long(1)) } }
    ),
    Case(
      testDescription: "archive", field: "visibility", before: .text("timeline"), after: .text("archive"), other: .text("locked"),
      change: { w in try await w.db.write { try $0.patchVisibility([w.id("a")], "archive", at: now) } },
      line: { w, value in try await w.asset("a", visibility: value.text ?? "") }
    ),
    Case(
      testDescription: "trash", field: "deleted_at IS NOT NULL", before: .long(0), after: .long(1), other: .long(0),
      change: { w in try await w.db.write { try $0.patchTrashed([w.id("a")], at: now) } },
      line: { w, value in try await w.asset("a", deleted: value == .long(1)) }
    ),
    Case(
      testDescription: "stack", field: "stack_id", before: .null, after: .text("s"), other: .text("another"),
      change: { w in
        try await w.db.write { try $0.patchStacked(w.id("s"), owner: w.id("viewer"), cover: w.id("a"), [w.id("a")], at: now) }
      },
      line: { w, value in try await w.asset("a", stack: value.text) }
    ),
    Case(
      testDescription: "the cover of a stack", field: "primary_asset_id", before: .text("a"), after: .text("b"), other: .text("c"),
      change: { w in try await w.db.write { try $0.patchStackCover(w.id("t"), w.id("b"), at: now) } },
      line: { w, value in try await w.stack("t", cover: value.text ?? "") }, table: "stack", row: "t"
    ),
  ]

  private func begin(_ w: World) async throws { try await w.db.write { try $0.beginStream() } }

  private func whole(_ w: World, now: Int64 = PatchTests.now) async throws {
    try await w.db.write { _ = try $0.completeSync(w.session, now: now) }
  }

  private func patches(_ w: World) async throws -> Int64 { try await w.long("SELECT count(*) FROM patch") }

  private func given(_ c: Case, _ body: @escaping @Sendable (World) async throws -> Void) async throws {
    try await world { w in
      try await w.asset("a")
      try await w.stack("t", cover: "a")
      #expect(try await c.read(w) == c.before)
      try await body(w)
    }
  }

  @Test(arguments: cases) func aStreamThatWasUnderWayCannotTakeItBackAndTheNextOneSettlesIt(_ c: Case) async throws {
    try await given(c) { w in
      try await begin(w)
      try await c.change(w)
      #expect(try await c.read(w) == c.after)
      try await c.line(w, c.before)
      #expect(try await c.read(w) == c.after, "from before the change")
      try await whole(w)
      #expect(try await c.read(w) == c.after)
      #expect(try await patches(w) > 0, "the stream began before it")
      try await begin(w)
      try await c.line(w, c.after)
      try await whole(w)
      #expect(try await c.read(w) == c.after)
      #expect(try await patches(w) == 0)
    }
  }

  @Test(arguments: cases) func oneThatBeginsLaterBringsWhatAnotherDeviceMadeOfIt(_ c: Case) async throws {
    try await given(c) { w in
      try await begin(w)
      try await whole(w)
      try await c.change(w)
      try await begin(w)
      try await c.line(w, c.other)
      #expect(try await c.read(w) == c.other)
      try await whole(w)
      #expect(try await c.read(w) == c.other)
      #expect(try await patches(w) == 0)
    }
  }

  @Test(arguments: cases) func whatAnotherDeviceDidMeanwhileIsNotLostThoughTheServerSaysItOnce(_ c: Case) async throws {
    try await given(c) { w in
      try await begin(w)
      try await c.change(w)
      try await c.line(w, c.other)
      #expect(try await c.read(w) == c.after, "it may be from before")
      try await whole(w)
      try await begin(w)
      try await whole(w)
      #expect(try await c.read(w) == c.other)
      #expect(try await patches(w) == 0)
    }
  }

  @Test(arguments: cases) func whereNothingWasSaidAboutItItStays(_ c: Case) async throws {
    try await given(c) { w in
      try await begin(w)
      try await c.change(w)
      try await whole(w)
      try await begin(w)
      try await whole(w)
      #expect(try await c.read(w) == c.after)
      #expect(try await patches(w) == 0)
    }
  }

  @Test(arguments: cases) func aStreamThatBreaksOffSettlesNothing(_ c: Case) async throws {
    try await given(c) { w in
      try await begin(w)
      try await c.change(w)
      try await c.line(w, c.before)
      try await begin(w)
      #expect(try await c.read(w) == c.after)
      #expect(try await patches(w) > 0)
      // The next one takes up where that ended, and is whole.
      try await begin(w)
      try await c.line(w, c.other)
      try await whole(w)
      #expect(try await c.read(w) == c.other)
    }
  }

  @Test func whatIsNotHereIsNeitherChangedNorRemembered() async throws {
    try await world { w in
      try await w.db.write {
        let gone = [w.id("not here")]
        try $0.patchFavorites(gone, true, at: Self.now)
        try $0.patchVisibility(gone, "archive", at: Self.now)
        try $0.patchTrashed(gone, at: Self.now)
        try $0.patchRestored(gone, at: Self.now)
        try $0.patchDeleted(gone, at: Self.now)
      }
      #expect(try await patches(w) == 0)
      try await w.asset("not here")
      #expect(try await w.timeline() == ["not here"])
    }
  }

  @Test func aDeletionByTheServerEndsItAndSoDoesAnotherAccount() async throws {
    try await world { w in
      try await w.asset("a")
      try await w.asset("b")
      try await w.db.write { try $0.patchFavorites([w.id("a"), w.id("b")], true, at: Self.now) }
      try await w.db.write { try $0.deleteAssets([w.id("a")]) }
      #expect(try await patches(w) == 1)
      #expect(try await w.db.write { try $0.belongs(to: w.session.account) })
      #expect(try await w.db.write { try !$0.belongs(to: AccountKey(userId: w.id("peer"), local: "here")) })
      #expect(try await w.db.write { try !$0.belongs(to: AccountKey(userId: w.id("viewer"), local: "elsewhere")) })
      try await w.db.write { try $0.wipeRemote() }
      #expect(try await patches(w) == 0)
      #expect(try await w.db.write { try !$0.belongs(to: w.session.account) })
    }
  }

  @Test func deletedForGoodStaysAwayWhileTheServerStillHasItInItsTrash() async throws {
    try await world { w in
      try await w.asset("a")
      try await w.asset("b")
      try await begin(w)
      try await w.db.write { try $0.patchDeleted([w.id("a")], at: Self.now) }
      #expect(try await w.timeline() == ["b"])
      try await w.asset("a")
      #expect(try await w.timeline() == ["b"], "from before")
      try await whole(w)
      try await begin(w)
      try await w.asset("a", deleted: true)
      try await whole(w)
      #expect(try await w.texts("SELECT visibility FROM remote_asset WHERE id = ?1", w.id("a")) == ["hidden"])
      try await w.db.write { try $0.deleteAssets([w.id("a")]) }
      #expect(try await patches(w) == 0)
    }
  }

  @Test func aServerThatDoesNotDeleteItShowsItInTheTrashAgain() async throws {
    try await world { w in
      try await w.asset("a")
      try await w.db.write { try $0.patchDeleted([w.id("a")], at: Self.now) }
      try await begin(w)
      try await w.asset("a", deleted: true)
      try await whole(w, now: Self.now + deletionTakes - 1)
      #expect(try await w.texts("SELECT visibility FROM remote_asset") == ["hidden"])
      try await begin(w)
      try await whole(w, now: Self.now + deletionTakes)
      #expect(try await w.texts("SELECT visibility FROM remote_asset") == ["timeline"])
      #expect(try await patches(w) == 0)
    }
  }

  @Test func oneThatWasTakenBackIsBack() async throws {
    try await world { w in
      try await w.asset("a")
      try await begin(w)
      try await w.db.write { try $0.patchDeleted([w.id("a")], at: Self.now) }
      try await begin(w)
      try await w.asset("a")
      #expect(try await w.timeline() == ["a"])
      #expect(try await patches(w) == 0)
    }
  }

  @Test func aStackShowsItsCoverAndUnstackedAllOfIt() async throws {
    try await world { w in
      for name in ["a", "b", "c"] { try await w.asset(name) }
      try await w.stack("old", cover: "c")
      try await w.asset("c", stack: "old")
      try await w.db.write {
        try $0.patchStacked(w.id("s"), owner: w.id("viewer"), cover: w.id("b"), [w.id("b"), w.id("a"), w.id("c")], at: Self.now)
      }
      #expect(try await w.timeline() == ["b"])
      #expect(try await w.long("SELECT count(*) FROM stack WHERE id = ?1", w.id("old")) == 0, "the stack that went into it")
      try await w.db.write { try $0.patchUnstacked([w.id("s")], at: Self.now) }
      #expect(Set(try await w.timeline()) == ["a", "b", "c"])
      #expect(try await w.count(.stack) == 0)
    }
  }

  @Test func anotherCoverIsTheOneATimelineShows() async throws {
    try await world { w in
      for name in ["a", "b"] { try await w.asset(name, stack: "s") }
      try await w.stack("s", cover: "a")
      #expect(try await w.timeline() == ["a"])
      try await w.db.write { try $0.patchStackCover(w.id("s"), w.id("b"), at: Self.now) }
      #expect(try await w.timeline() == ["b"])
      try await w.db.write { try $0.patchStackCover(w.id("gone"), w.id("b"), at: Self.now) }
      #expect(try await patches(w) == 1, "a stack that is not here has nothing to remember")
    }
  }

  /// The trash of the server, and a copy on this device: until device deletion is allowed the copy stays, and stays hidden.
  @Test func aDeviceCopyStaysHiddenBehindAPhotoThatIsArchivedLockedOrInTheTrash() async throws {
    try await world { w in
      try await w.selectRecents()
      try await w.asset("a")
      try await w.photo("a")
      for visibility in ["archive", "locked"] {
        try await w.db.write { try $0.patchVisibility([w.id("a")], visibility, at: Self.now) }
        #expect(try await w.timeline() == [])
      }
      try await w.db.write { try $0.patchVisibility([w.id("a")], "timeline", at: Self.now) }
      try await w.db.write { try $0.patchTrashed([w.id("a")], at: Self.now) }
      #expect(try await w.timeline() == [])
      try await w.db.write { try $0.patchDeleted([w.id("a")], at: Self.now) }
      #expect(try await w.timeline().count == 1, "the server has it no more")
    }
  }

  @Test func aFavoriteOnlyChangesTilesAndTheTrashRebuilds() async throws {
    try await world { w in
      try await w.asset("a")
      var before = w.db.version
      try await w.db.write { try $0.patchFavorites([w.id("a")], true, at: Self.now) }
      #expect(w.db.changes(since: before).retiled == [try await w.rowKey("a")])
      before = w.db.version
      try await w.db.write { try $0.patchTrashed([w.id("a")], at: Self.now) }
      #expect(w.db.changes(since: before).retiled == nil)
    }
  }

  /// A server whose photos change by this user, here, and by others elsewhere; which streams what changed since the last one,
  /// each line as it was when it was read, and the lines late. Two things always hold: what the user did here shows until a
  /// stream that began later has come, and after a whole stream with nothing going on both sides are the same.
  @Test func whateverComesWhenNothingRevertsWhatTheUserDidAndBothSidesEndTheSame() async throws {
    var streams = 0, masked = 0
    for seed in UInt64(1)...60 {
      try await world { w in
        var run = Run(w, seed)
        try await run.all()
        streams += run.streams
        masked += run.masked
      }
    }
    #expect(streams > 400)
    #expect(masked > 100, "lines against a change")
  }

  private struct Run {
    struct Photo {
      var favorite = false
      var visibility = "timeline"
      var isDeleted = false
      var version = 0
    }

    struct Wanted {
      let value: StoredValue
      let stream: Int
    }

    let w: World
    var random: SplitMix64
    let seed: UInt64
    let names = (0..<4).map { "asset \($0)" }
    var server: [String: Photo] = [:]
    var versions = 1
    var acknowledged = 0
    var wanted: [String: [String: Wanted]] = [:]
    var running: [(String, Photo)]?
    var number = 0
    var upTo = 0
    var streams = 0
    var masked = 0

    init(_ w: World, _ seed: UInt64) {
      self.w = w
      self.seed = seed
      random = SplitMix64(seed)
    }

    private mutating func touch(_ name: String) {
      server[name]?.version = versions
      versions += 1
    }

    private func value(_ name: String, _ field: String) async throws -> StoredValue {
      try await w.db.read { try $0.single("SELECT \(field) FROM remote_asset WHERE id = ?1", w.id(name)) { $0.value(0) } } ?? .null
    }

    private func check() async throws {
      for (name, fields) in wanted {
        for (field, want) in fields where want.stream >= number {
          let here = try await value(name, field == "deleted_at" ? "deleted_at IS NOT NULL" : field)
          #expect(here == want.value, "seed \(seed): \(name) \(field)")
        }
      }
    }

    private mutating func forget(_ name: String? = nil) {
      for key in wanted.keys where name == nil || key == name { wanted[key] = wanted[key]?.filter { $0.value.stream >= number } }
    }

    private mutating func deliver(_ line: (String, Photo)) async throws {
      forget(line.0)
      if wanted[line.0]?.isEmpty == false { masked += 1 }
      try await w.asset(line.0, visibility: line.1.visibility, deleted: line.1.isDeleted, favorite: line.1.favorite)
    }

    private mutating func stream() async throws {
      try await w.db.write { try $0.beginStream() }
      number += 1
      streams += 1
      upTo = versions
      running = names.compactMap { name in server[name].flatMap { $0.version > acknowledged ? (name, $0) : nil } }
    }

    private mutating func finish() async throws {
      while let line = running?.first {
        running?.removeFirst()
        try await deliver(line)
      }
      acknowledged = upTo - 1
      try await w.db.write { [w] in _ = try $0.completeSync(w.session, now: PatchTests.now) }
      forget()
      running = nil
    }

    private mutating func other(_ name: String) {
      switch random.below(3) {
      case 0: server[name]?.favorite.toggle()
      case 1:
        let archived = server[name]?.visibility == "archive"
        server[name]?.visibility = archived ? "timeline" : "archive"
      default: server[name]?.isDeleted.toggle()
      }
      touch(name)
    }

    private mutating func user(_ name: String) async throws {
      let on = random.below(2) == 1, id = w.id(name)
      switch random.below(3) {
      case 0:
        server[name]?.favorite = on
        try await w.db.write { try $0.patchFavorites([id], on, at: PatchTests.now) }
        wanted[name, default: [:]]["is_favorite"] = Wanted(value: .long(on ? 1 : 0), stream: number)
      case 1:
        let visibility = on ? "archive" : "timeline"
        server[name]?.visibility = visibility
        try await w.db.write { try $0.patchVisibility([id], visibility, at: PatchTests.now) }
        wanted[name, default: [:]]["visibility"] = Wanted(value: .text(visibility), stream: number)
      default:
        server[name]?.isDeleted = on
        try await w.db.write { if on { try $0.patchTrashed([id], at: PatchTests.now) } else { try $0.patchRestored([id], at: PatchTests.now) } }
        wanted[name, default: [:]]["deleted_at"] = Wanted(value: .long(on ? 1 : 0), stream: number)
      }
      touch(name)
    }

    mutating func all() async throws {
      for name in names {
        server[name] = Photo()
        touch(name)
      }
      try await stream()
      try await finish()
      for _ in 0..<60 {
        let name = names[random.below(names.count)]
        switch random.below(8) {
        case 0, 1: if running == nil { try await stream() }
        case 2: if running != nil { try await finish() }
        case 3:
          if let line = running?.first {
            running?.removeFirst()
            try await deliver(line)
          }
        case 4: other(name)
        default: try await user(name)
        }
        try await check()
      }
      if running != nil { try await finish() }
      try await stream()
      try await finish()
      for (name, photo) in server {
        #expect(try await value(name, "is_favorite") == .long(photo.favorite ? 1 : 0), "seed \(seed): \(name)")
        #expect(try await value(name, "visibility") == .text(photo.visibility), "seed \(seed): \(name)")
        #expect(try await value(name, "deleted_at IS NOT NULL") == .long(photo.isDeleted ? 1 : 0), "seed \(seed): \(name)")
      }
      #expect(try await w.long("SELECT count(*) FROM patch") == 0)
    }
  }
}
