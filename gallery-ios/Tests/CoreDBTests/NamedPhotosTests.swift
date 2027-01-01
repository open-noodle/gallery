import CoreAPI
import CoreModel
import Foundation
import Synchronization
import Testing
@testable import CoreDB

/// A tag's photos: those the server named last at once, then those it names now.
struct NamedPhotosTests {
  private final class Server: Sendable {
    private let answers: Mutex<[Result<[RemoteId], AppError>]>
    let asked = Mutex(0)
    init(_ answers: Result<[RemoteId], AppError>...) { self.answers = Mutex(answers) }
    func ask() throws -> [RemoteId] {
      asked.withLock { $0 += 1 }
      return try answers.withLock { $0.count > 1 ? $0.removeFirst() : $0[0] }.get()
    }
  }

  private func source(_ w: World, kept: [RemoteId]? = nil, _ server: Server) -> any TimelineSource {
    DatabaseTimelines(w.db, session: LiveValue(.active(w.session)), pace: Pace(rest: 0, least: .zero)).named(kept: { kept }) { try server.ask() }
  }

  /// What the page shows, one after the other, until `last`; `at` is told each.
  private func shown(
    _ w: World, _ source: any TimelineSource, until last: [String], at: @escaping @Sendable ([String]) -> Void = { _ in }
  ) async throws -> [[String]] {
    try await withThrowingTaskGroup(of: [[String]]?.self) { group in
      group.addTask {
        var all: [[String]] = []
        for await state in source.states() {
          let now: [String] = switch state {
          case .loading: ["loading"]
          case .failed: ["failed"]
          case let .ready(snapshot): try await w.names(snapshot)
          }
          all.append(now)
          at(now)
          if now == last { return all }
        }
        return nil
      }
      group.addTask {
        try await Task.sleep(for: .seconds(8))
        return nil
      }
      let all = try await group.next() ?? nil
      group.cancelAll()
      return try #require(all, "never shown")
    }
  }

  private func photos(_ w: World) async throws {
    try await w.asset("old", at: "2020-01-01T12:00:00Z")
    try await w.asset("new", at: "2024-01-01T12:00:00Z")
    try await w.asset("archived", at: "2022-01-01T12:00:00Z", visibility: "archive")
    try await w.asset("locked", visibility: "locked")
    try await w.asset("other")
  }

  @Test func theLastOnesShowAtOnceAndNeverGoWhileTheServerIsAsked() async throws {
    try await world { w in
      try await photos(w)
      let server = Server(.success(["old", "new", "archived", "locked", "never synced"].map { w.id($0) }))
      let all = try await shown(w, source(w, kept: [w.id("old")], server), until: ["new", "archived", "old"])
      #expect(!all.contains(["loading"]) && !all.contains([]))
    }
  }

  @Test func withoutTheServerTheLastOnesStayAndWithNoneItSaysSoAndAsksAgain() async throws {
    try await world { w in
      try await photos(w)
      let away = Server(.failure(.offline))
      let page = source(w, kept: [w.id("old")], away)
      #expect(try await shown(w, page, until: ["old"]).last == ["old"])

      let back = Server(.failure(.offline), .success([w.id("new")])), other = source(w, back)
      let all = try await shown(w, other, until: ["new"]) { if $0 == ["failed"] { other.refresh() } }
      #expect(all.first == ["loading"] && all.contains(["failed"]))
    }
  }

  /// A tag taken off one of them, on its page.
  @Test func aRefreshAsksAgain() async throws {
    try await world { w in
      try await photos(w)
      let server = Server(.success([w.id("old"), w.id("new")]), .success([w.id("new")])), page = source(w, server)
      _ = try await shown(w, page, until: ["new"]) { if $0 == ["new", "old"] { page.refresh() } }
      #expect(server.asked.withLock { $0 } == 2)
    }
  }

  @Test func coversAreTheRowsThatMayBeShown() async throws {
    try await world { w in
      try await photos(w)
      let rows = try await DatabaseTimelines(w.db, session: LiveValue(.active(w.session))) { _ in }
        .rows(of: ["old", "archived", "locked", "never synced"].map { w.id($0) })
      #expect(Set(rows.keys) == [w.id("old"), w.id("archived")])
    }
  }
}
