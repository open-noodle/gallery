import CoreGraphics
import CoreModel
import Foundation
import Testing
@testable import HomeWidgets

/// A photo frame's place in its photos, kept in the group's folder so that a timeline built again goes on where it was, and the
/// files and wishes of that folder.
struct WidgetStateTests {
  private let start: Int64 = 1_800_000_000_000
  private var now: Date { Date(timeIntervalSince1970: Double(start) / 1000) }

  private var shelf: ShelfContents {
    var shelf = Shelf(writtenAt: 1)
    shelf[.all] = ShelfSet((1...20).map { ShelfPhoto(id: id($0), file: "\($0).jpg", link: .photo(id($0))) })
    return .ready(shelf)
  }

  private func plan(_ state: WidgetState, at now: Date? = nil) -> [RemoteId?] {
    WidgetPlanner.random(.all, showAlbumName: false, shelf: shelf, pixels: .zero, now: now ?? self.now, state: state).entries.map(\.photo?.id)
  }

  @Test func theOrderIsTheStatesNotTheClocks() {
    let state = WidgetState(seed: 7, start: start)
    #expect(plan(state) == plan(state))
    #expect(plan(state) != plan(WidgetState(seed: 8, start: start)))
    // Every photo once before any comes again.
    let twenty = WidgetPlanner.random(.all, showAlbumName: false, shelf: shelf, pixels: .zero, now: now, state: state)
    #expect(twenty.entries.count == 12 && Set(twenty.entries.compactMap(\.photo?.id)).count == 12)
  }

  @Test func anOffsetShowsTheNextPhotoFirst() {
    let first = plan(WidgetState(seed: 7, start: start))
    #expect(plan(WidgetState(seed: 7, start: start, offset: 1)).prefix(11) == first.dropFirst())
    #expect(plan(WidgetState(seed: 7, start: start, offset: -1)).dropFirst().prefix(11) == first.prefix(11))
  }

  /// Built again 25 minutes in, the second photo shows now and the next one at the next twenty minutes of the first timeline.
  @Test func builtAgainLaterItGoesOnWhereItWas() {
    let state = WidgetState(seed: 7, start: start)
    let later = now.addingTimeInterval(25 * 60)
    let plan = WidgetPlanner.random(.all, showAlbumName: false, shelf: shelf, pixels: .zero, now: later, state: state)
    #expect(plan.entries.map(\.photo?.id).prefix(11) == self.plan(state).dropFirst())
    #expect(plan.entries[0].date == later && plan.entries[1].date == now.addingTimeInterval(40 * 60))
    // A clock set back starts where it began.
    #expect(self.plan(state, at: now.addingTimeInterval(-3600)) == self.plan(state))
  }

  @Test func theStateIsKeptInTheFolderAndMadeOnce() throws {
    let url = FileManager.default.temporaryDirectory.appendingPathComponent("shelf-\(UUID().uuidString)")
    defer { try? FileManager.default.removeItem(at: url) }
    let folder = ShelfFolder(url)
    let key = WidgetStateKey(kind: "random", identity: "album:\(id(1))", family: "systemLarge")
    #expect(folder.widgetState(key) == nil)
    let made = folder.widgetState(key, now: start, seed: { 42 })
    #expect(made == WidgetState(seed: 42, start: start, offset: 0))
    #expect(folder.widgetState(key, now: start + 1, seed: { 43 }) == made)
    try folder.setWidgetState(WidgetState(seed: 42, start: start, offset: 3), for: key)
    #expect(folder.widgetState(key)?.offset == 3)
    // Another size is another state.
    #expect(folder.widgetState(WidgetStateKey(kind: "random", identity: "album:\(id(1))", family: "systemSmall")) == nil)
  }

  /// A seed the clock did not choose, and one that every JSON reader keeps exactly.
  @Test func aNewSeedIsRandomAndExactInJSON() {
    let seeds = (0..<20).map { _ in WidgetState.newSeed() }
    #expect(Set(seeds).count > 1 && seeds.allSatisfy { $0 < 1 << 53 })
  }

  /// Pictures go when nothing names them; the state files the folder declares stay. A clear leaves only the language.
  @Test func pruningKeepsTheDeclaredStateFilesAndAClearKeepsOnlyTheLanguage() async throws {
    try await withFolder { folder in
      try folder.write(Data("{}".utf8), "old.jpg")
      try folder.write(Data("{}".utf8), "kept.jpg")
      try folder.write(Data("{}".utf8), ShelfFolder.uploadProgressName)
      try folder.setWidgetState(WidgetState(seed: 1, start: 1), for: WidgetStateKey(kind: "random", identity: "all", family: "systemSmall"))
      try folder.wish(.space(id(2)), now: start)
      try folder.setLanguage("de")
      folder.prune(keeping: ["kept.jpg"])
      let names = Set(try FileManager.default.contentsOfDirectory(atPath: folder.url.path))
      #expect(names == ["kept.jpg", ShelfFolder.uploadProgressName, ShelfFolder.stateName, ShelfFolder.wishesName, ShelfFolder.languageName])
      try await ShelfKeeper(folder).clear()
      #expect(try FileManager.default.contentsOfDirectory(atPath: folder.url.path) == [ShelfFolder.languageName])
    }
  }

  @Test func wishesAreKeptByIdentityAndOldOnesReadAsAlbums() async throws {
    try await withFolder { folder in
      // As the first widgets wrote them: an album's bare id.
      try folder.write(JSONEncoder().encode(["\(id(1))": start - 5, "foo:1": start]), ShelfFolder.wishesName)
      #expect(folder.wishes() == [.album(id(1)): start - 5])
      try folder.wish(.space(id(2)), now: start)
      try folder.wish(.person(id(3)), now: start + 1)
      try folder.wish(.spacePerson(space: id(2), person: id(4)), now: start + 2)
      #expect(folder.wishes() == [
        .album(id(1)): start - 5, .space(id(2)): start, .person(id(3)): start + 1, .spacePerson(space: id(2), person: id(4)): start + 2,
      ])
      let raw = try JSONDecoder().decode([String: Int64].self, from: Data(contentsOf: folder.url.appendingPathComponent(ShelfFolder.wishesName)))
      #expect(raw.keys.contains("album:\(id(1))") && raw.keys.contains("space:\(id(2))"))
      // Only sources with photos are wished for.
      try folder.wish(.backup, now: start)
      #expect(folder.wishes()[.backup] == nil)
    }
  }
}
