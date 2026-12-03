@testable import CoreAPI
@testable import CoreBackup
@testable import CoreDB
@testable import CoreDevice
@testable import CoreHTTP
import CoreModel
@testable import CoreSync
import Foundation
import Synchronization
import Testing

/// Album sync (32) killed at every step it takes, in the app and after the server did what it was asked: every photo ends up in
/// the albums of its device albums once, no album is made twice, nothing is left to do, nothing is deleted.
@Suite(.timeLimit(.minutes(10)))
struct AlbumDeathTests {
  private struct Moment: Hashable {
    let name: String
    let nth: Int
  }

  private final class Fate: Sendable {
    private let seen = Mutex<[String: Int]>([:])
    private let dead = Mutex(false)
    private let moment: Moment?
    let died = Latch()
    init(_ moment: Moment?) { self.moment = moment }

    var isDead: Bool { dead.withLock { $0 } }
    var moments: [Moment] { seen.withLock { $0 }.flatMap { name, count in (1...count).map { Moment(name: name, nth: $0) } } }

    func tick(_ name: String) -> Bool {
      let nth = seen.withLock { seen in
        seen[name, default: 0] += 1
        return seen[name] ?? 0
      }
      if moment == Moment(name: name, nth: nth) {
        dead.withLock { $0 = true }
        died.open()
      }
      return isDead
    }

    func step(_ name: String) async { if tick(name) { await forever() } }
  }

  enum Work: Sendable { case uploads, organize }

  /// The phone, the server, and what has to be in the albums in the end.
  private struct World {
    let install: Install
    let cloud: Cloud
    let expected: [String: [String]] = ["Best": ["c.HEIC", "d.HEIC"], "Trip": ["a.HEIC", "b.HEIC", "c.HEIC"]]

    static func make(_ work: Work) async throws -> World {
      let world = World(install: Install(), cloud: try await Cloud())
      let app = try await App(world.install, world.cloud)
      try await app.signIn()
      let phone = world.install.phone
      let a = phone.add("a.HEIC"), b = phone.add("b.HEIC"), c = phone.add("c.HEIC"), d = phone.add("d.HEIC")
      let trip = phone.album("Trip", [a, b, c]), best = phone.album("Best", [c, d])
      try await app.scan()
      let albums: [String: AlbumSelection] = [Phone.recents: .none, trip: .selected, best: .selected]
      switch work {
      case .uploads:
        try await app.choose(albums: albums, syncAlbums: true)
        _ = await app.sync.sync()
        guard case .done = await app.albums.link() else { throw NotLinked() }
      case .organize:
        // Backed up before album sync was turned on.
        try await app.choose(albums: albums)
        try await app.run()
        try await app.choose(albums: albums, syncAlbums: true)
        _ = await app.sync.sync()
      }
      await app.close()
      world.cloud.forget()
      return world
    }

    struct NotLinked: Error {}

    func settles(_ work: Work, _ what: String, sourceLocation: SourceLocation = #_sourceLocation) async throws {
      let app = try await App(install, cloud)
      for _ in 0..<4 {
        if work == .uploads {
          _ = try await app.run()
        } else {
          _ = await app.sync.sync()
          _ = await app.albums.organize()
        }
        app.later(Backoff.longest)
      }
      let contents = cloud.albumContents("anna").mapValues { $0.sorted() }
      #expect(contents == expected, "\(what): \(contents)", sourceLocation: sourceLocation)
      #expect(cloud.albums(of: "anna").count == 2, "\(what): one album of each name", sourceLocation: sourceLocation)
      #expect(try await app.journal.followups(app.account).isEmpty, "\(what)", sourceLocation: sourceLocation)
      #expect(!cloud.events.contains(.deleted), sourceLocation: sourceLocation)
      #expect(!cloud.server.requests.contains { $0.method == "DELETE" }, sourceLocation: sourceLocation)
      await app.close()
    }
  }

  /// Ends at `moment`, if there is one. Returns all there were.
  private func life(_ world: World, _ work: Work, _ moment: Moment?, inServer: Bool) async throws -> (died: Bool, moments: [Moment]) {
    let fate = Fate(moment)
    let app = try await App(world.install, world.cloud)
    if inServer {
      // The server did what it was asked, and nobody hears of it.
      world.cloud.after.value = { request, reply in
        guard request.path.hasPrefix("/api/albums") else { return reply }
        return fate.tick("\(request.method) \(request.path.hasSuffix("/assets") ? "album assets" : "albums")")
          ? Reply(hangsUp: true) : reply
      }
      app.onStep.value = { _ in if fate.isDead { await forever() } }
    } else {
      app.onStep.value = { await fate.step($0) }
    }
    let over = Latch()
    let running = Task.detached { [engine = app.engine, albums = app.albums] in
      switch work {
      case .uploads: _ = try? await engine.run(.front, RunBudget())
      case .organize: _ = await albums.organize()
      }
      over.open()
    }
    while !fate.died.isOpen, !over.isOpen { try await Task.sleep(for: .milliseconds(2)) }
    let died = fate.isDead
    if !died { await app.engine.stop() }
    app.wire.endAll()
    await app.journal.close()
    await app.db.close()
    if !died { _ = await running.value }
    world.cloud.after.value = { $1 }
    return (died, fate.moments)
  }

  @Test(arguments: [(Work.uploads, false), (.uploads, true), (.organize, false), (.organize, true)])
  func aDeathAnywherePutsEveryPhotoInOnceAndMakesNoAlbumTwice(_ work: Work, _ inServer: Bool) async throws {
    let one = try await World.make(work)
    let moments = try await life(one, work, nil, inServer: inServer).moments
    try await one.settles(work, "no death")
    one.cloud.stop()
    var deaths = Set<String>()
    for moment in moments.sorted(by: { ($0.name, $0.nth) < ($1.name, $1.nth) }) {
      let world = try await World.make(work)
      if try await life(world, work, moment, inServer: inServer).died { deaths.insert(moment.name) }
      try await world.settles(work, "death at \(moment)")
      world.cloud.stop()
    }
    switch (work, inServer) {
    case (.uploads, false):
      for step in ["album", "journal accept", "journal follow-up done"] {
        #expect(deaths.contains("\(step): before") && deaths.contains("\(step): after"), "\(step): \(deaths.sorted())")
      }
    case (.organize, false):
      for step in ["album create", "album add"] {
        #expect(deaths.contains("\(step): before") && deaths.contains("\(step): after"), "\(step): \(deaths.sorted())")
      }
    case (.uploads, true):
      #expect(deaths == ["PUT album assets"], "\(deaths)")
    case (.organize, true):
      #expect(deaths == ["GET albums", "POST albums", "PUT album assets"], "\(deaths)")
    }
  }
}
