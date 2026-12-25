import CoreAPI
import CoreModel
import Foundation
import Synchronization
import Testing
@testable import CoreDB

/// The page of somebody of a space (#1548): their photos in it, by the rules of the server's `getPersonAssetIds`, from the faces
/// that were synced; and from the server's list where they were not.
struct SpacePersonPhotosTests {
  private final class Faces: Sendable { let next = Mutex(0) }

  private struct Given {
    let w: World
    private let faces = Faces()

    init(_ w: World) async throws {
      self.w = w
      try await w.db.write { try $0.execute("UPDATE sync_state SET space_people = 1") }
      for space in ["Family", "Work"] {
        try await w.space(space)
        try await w.member(space)
      }
      for (person, space) in [("Ann", "Family"), ("Bob", "Family"), ("Ann at work", "Work")] {
        try await w.upsert(.sharedSpacePerson, w.id(person), w.id(space), person, nil, false, "person", w.id("identity"), nil, 1, 1, 0, 9)
      }
    }

    func on(_ person: String, _ asset: String, space: String = "Family", visible: Bool = true, deleted: Bool = false) async throws {
      let face = w.id("space face \(faces.next.withLock { $0 += 1; return $0 })")
      try await w.upsert(.assetFace, face, w.id(asset), nil, 100, 100, 1, 1, 2, 2, "machine-learning", visible, deleted ? Int64(1) : nil)
      try await w.upsert(.sharedSpacePersonFace, w.id(person), face, w.id(space))
    }

    /// Another member's photo, put into the space straight.
    func photo(_ name: String, at: String = noon, visibility: String = "timeline", deleted: Bool = false, stack: String? = nil) async throws {
      try await w.asset(name, owner: "owner", at: at, visibility: visibility, deleted: deleted, stack: stack)
      try await w.inSpace("Family", name)
    }

    func photos(_ person: String = "Ann", _ space: String = "Family") async throws -> [String] {
      try await w.photos(SpacePersonTimeline(person: w.id(person), space: w.id(space)))
    }
  }

  private func given(_ body: (Given) async throws -> Void) async throws { try await world { try await body(Given($0)) } }

  @Test func theyAreThePhotosOfTheSpaceTheyAreOnOnceEachNewestFirstWhoeverOwnsThem() async throws {
    try await given { g in
      try await g.photo("old", at: "2020-01-01T12:00:00Z")
      try await g.photo("new", at: "2024-01-01T12:00:00Z")
      try await g.photo("without them")
      try await g.w.asset("mine", at: "2022-01-01T12:00:00Z")
      try await g.w.inSpace("Family", "mine")
      for asset in ["old", "new", "new", "mine"] { try await g.on("Ann", asset) }
      try await g.on("Bob", "without them")
      #expect(try await g.photos() == ["new", "mine", "old"])
      #expect(try await g.photos("Bob") == ["without them"])
    }
  }

  @Test func theArchiveBelongsToItButNoHiddenLockedOrTrashedPhotoAndNoHiddenFace() async throws {
    try await given { g in
      for visibility in ["timeline", "archive", "hidden", "locked"] {
        try await g.photo(visibility, visibility: visibility)
        try await g.on("Ann", visibility)
      }
      try await g.photo("trashed", deleted: true)
      try await g.on("Ann", "trashed")
      try await g.photo("unseen")
      try await g.on("Ann", "unseen", visible: false)
      try await g.on("Ann", "unseen", deleted: true)
      #expect(Set(try await g.photos()) == ["timeline", "archive"])
    }
  }

  @Test func aPhotoCountsByAnyOfTheSpacesThreeWaysAndByNoOther() async throws {
    try await given { g in
      let w = g.w
      try await g.photo("straight")
      try await w.asset("library", owner: "owner", library: "books")
      try await w.linkLibrary("Family", "books")
      try await w.asset("album", owner: "owner")
      try await w.linkAlbum("Family", "trip")
      try await w.inAlbum("trip", "album")
      try await w.asset("album not shown", owner: "owner")
      try await w.linkAlbum("Family", "hidden trip", shown: false)
      try await w.inAlbum("hidden trip", "album not shown")
      try await w.asset("elsewhere", owner: "owner")
      try await w.inSpace("Work", "elsewhere")
      for asset in ["straight", "library", "album", "album not shown", "elsewhere"] { try await g.on("Ann", asset) }
      #expect(Set(try await g.photos()) == ["straight", "library", "album"])
      #expect(try await g.photos("Ann", "Work").isEmpty, "nobody of that space")
    }
  }

  @Test func aTileOfTheSpacesOwnPhotosCarriesNoSpaceBadgeAndSaysWhatIsOnThePhone() async throws {
    try await given { g in
      let w = g.w
      try await w.asset("both", owner: "owner", checksum: "same")
      try await w.inSpace("Family", "both")
      try await w.photo("on the phone", checksum: "same")
      try await g.on("Ann", "both")
      for tiles in [try await w.snapshot(SpacePersonTimeline(person: w.id("Ann"), space: w.id("Family"))), try await w.snapshot(NamedTimeline([w.id("both")]))] {
        let flags = TileFlags(rawValue: try #require(tiles.flags.first))
        #expect(tiles.flags.count == 1 && flags.spaces == 0 && flags.contains(.onDevice) && flags.contains(.onServer))
      }
      #expect(try await w.photos(PersonTimeline(person: w.id("Ann"))).isEmpty, "their faces belong to nobody of the viewer's own")
    }
  }

  /// As the server's list and the count in the header have them, not one per stack.
  @Test func photosOfAStackStayApart() async throws {
    try await given { g in
      for name in ["cover", "below"] {
        try await g.photo(name, stack: "burst")
        try await g.on("Ann", name)
      }
      try await g.w.stack("burst", cover: "cover", owner: "owner")
      #expect(Set(try await g.photos()) == ["cover", "below"])
    }
  }

  // The page's source

  private final class Server: Sendable {
    private let state: Mutex<(answers: [Result<[RemoteId], AppError>], asked: Int)>
    init(_ answers: Result<[RemoteId], AppError>...) { state = Mutex((answers, 0)) }
    var asked: Int { state.withLock { $0.asked } }
    func ask() throws -> [RemoteId] {
      try state.withLock { s in
        s.asked += 1
        return try (s.answers.count > 1 ? s.answers.removeFirst() : s.answers[0]).get()
      }
    }
  }

  private func source(_ g: Given, _ server: Server) -> any TimelineSource {
    DatabaseTimelines(g.w.db, session: LiveValue(.active(g.w.session)), pace: Pace(rest: 0, least: .zero))
      .spacePerson(g.w.id("Ann"), in: g.w.id("Family")) { try server.ask() }
  }

  /// What the page shows until `done`: "loading", "failed" or the photos.
  private func shown(_ g: Given, _ source: any TimelineSource, until done: @escaping @Sendable ([String]) async throws -> Bool) async throws {
    let w = g.w
    try await withThrowingTaskGroup(of: Bool.self) { group in
      group.addTask {
        for await state in source.states() {
          let now: [String] = switch state {
          case .loading: ["loading"]
          case .failed: ["failed"]
          case let .ready(snapshot): try await w.names(snapshot)
          }
          if try await done(now) { return true }
        }
        return false
      }
      group.addTask {
        try await Task.sleep(for: .seconds(8))
        return false
      }
      let wasShown = try await group.next()
      group.cancelAll()
      #expect(wasShown == true, "never shown")
    }
  }

  @Test func syncedFacesAreReadHereWithoutTheServerAndFollowTheNextSync() async throws {
    try await given { g in
      try await g.photo("one")
      try await g.on("Ann", "one")
      try await g.photo("two")
      let server = Server(.failure(.offline)), added = Mutex(false)
      try await shown(g, source(g, server)) { now in
        if now == ["one"], added.withLock({ let first = !$0; $0 = true; return first }) { try await g.on("Ann", "two") }
        return Set(now) == ["one", "two"]
      }
      #expect(server.asked == 0)
    }
  }

  @Test func withoutSyncedPeopleTheServerSaysWhichPhotosAndOnlyThoseThatMayBeShownAre() async throws {
    try await given { g in
      try await g.w.db.write { try $0.execute("UPDATE sync_state SET space_people = 0") }
      try await g.photo("named")
      try await g.photo("archived", visibility: "archive")
      try await g.photo("locked", visibility: "locked")
      try await g.photo("trashed", deleted: true)
      try await g.photo("not named")
      let server = Server(.success(["named", "archived", "locked", "trashed", "never synced"].map { g.w.id($0) }))
      try await shown(g, source(g, server)) { Set($0) == ["named", "archived"] }
      #expect(server.asked == 1)
    }
  }

  @Test func aServerThatNamesNoPhotoLeavesThePageEmpty() async throws {
    try await given { g in
      try await g.w.db.write { try $0.execute("UPDATE sync_state SET space_people = 0") }
      try await g.photo("not named")
      try await shown(g, source(g, Server(.success([])))) { $0.isEmpty }
    }
  }

  @Test func aServerThatCannotBeAskedIsSaidAndAskedAgainWhenTheUserRetries() async throws {
    try await given { g in
      try await g.w.db.write { try $0.execute("UPDATE sync_state SET space_people = 0") }
      try await g.photo("named")
      let server = Server(.failure(.offline), .success([g.w.id("named")])), page = source(g, server), failed = Mutex(false)
      try await shown(g, page) { now in
        if now == ["failed"] {
          failed.withLock { $0 = true }
          page.refresh()
        }
        return now == ["named"]
      }
      #expect(failed.withLock { $0 } && server.asked == 2)
    }
  }
}
