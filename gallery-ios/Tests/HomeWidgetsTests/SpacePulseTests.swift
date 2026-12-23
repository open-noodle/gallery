import CoreGraphics
import CoreModel
import Foundation
import Testing
@testable import HomeWidgets

/// Space pulse (`specs/2026-12-15-native-widgets-design.md`, "3. Space pulse"): what the app writes for it, and when it is drawn
/// again. What each size shows is the shared cases' (`fixtures/widgets/pulse.json`).
@Suite(.timeLimit(.minutes(1)))
struct SpacePulseTests {
  private let now: Int64 = 1_800_000_000_000
  private var date: Date { Date(timeIntervalSince1970: Double(now) / 1000) }

  /// Six Spaces: Family has news from Ana, Trip was never opened, the others are up to date in order of activity.
  private func library() -> FakeLibrary {
    let library = FakeLibrary()
    let names = ["Family", "Trip", "Garden", "Books", "Work", "Old"]
    library.state.withLock { state in
      state.collections = names.enumerated().map { at, name in
        ShelfCollection(identity: "space:\(id(60 + at))", name: name, family: .space)
      }
      state.pulse = names.enumerated().map { at, name in
        let space = id(60 + at)
        var facts = ShelfFacts(name: name, color: "blue", count: 10, newCount: 0, lastActivityAt: now - Int64(at + 1) * 3_600_000)
        if at == 0 {
          facts.newCount = 3
          facts.lastContributor = ShelfContributor(id: id(90), name: "Ana", color: "red")
        }
        if at == 1 {
          facts.newCount = 10
          facts.neverOpened = true
        }
        let recent = at == 0 ? (1...5).map { ShelfCandidate(id: id(200 + $0), isOwn: false) } : []
        return ShelfPulseSpace(space: space, facts: facts, cover: ShelfCandidate(id: id(100 + at), isOwn: false), recent: recent)
      }
      for one in state.pulse {
        for photo in [one.cover].compactMap(\.self) + one.recent {
          state.now[photo.id] = photo
          state.members["space:\(one.space)", default: []].insert(photo.id)
        }
      }
    }
    return library
  }

  /// Given a pulse widget set to one Space, when the app writes, then that Space's facts are on the shelf with its cover and up
  /// to four recent photos, opening within the Space; no other Space's.
  @Test func oneSpaceHasItsFactsCoverAndRecentPhotos() async throws {
    try await withFolder { folder in
      let library = library(), family = id(60)
      try folder.wish(.space(family), now: now)
      let keeper = ShelfKeeper(folder) { [now] in now }
      try await keeper.commit(keeper.prepare(library))
      let shelf = try #require(folder.shelf())
      #expect(Set(shelf.facts.keys) == ["space:\(family)"])
      let facts = try #require(shelf.facts["space:\(family)"])
      #expect(facts.newCount == 3 && facts.lastContributor?.name == "Ana" && facts.cover?.id == id(100))
      #expect(facts.recent?.map(\.id) == (1...4).map { id(200 + $0) })
      #expect(facts.cover?.link.path == "asset?id=\(id(100))&in=space:\(family)")
      #expect(shelf.files.count == Set((facts.recent ?? []).map(\.file) + [facts.cover!.file]).count)
      let card = try #require(WidgetPlanner.pulse(.space(family), family: "systemMedium", shelf: folder.contents(), now: date).space)
      #expect(card.photos.count == 4 && card.more == nil && card.count == 3)
    }
  }

  /// Given a pulse widget on All Spaces, then every Space's facts are written, the covers of the five a large widget lists and
  /// the recent photos of the first only.
  @Test func allSpacesHasEverySpacesFactsAndOnlyTheListedPictures() async throws {
    try await withFolder { folder in
      let library = library()
      try folder.wish(.spaces, now: now)
      #expect(folder.wishes()[.spaces] == now, "All Spaces is a wish of its own")
      let keeper = ShelfKeeper(folder) { [now] in now }
      try await keeper.commit(keeper.prepare(library))
      let shelf = try #require(folder.shelf())
      #expect(shelf.facts.count == 6)
      let covered = shelf.facts.filter { $0.value.cover != nil }.keys.sorted()
      // New first (Family, Trip), then by last activity: Garden, Books, Work. Old is sixth.
      #expect(covered == [60, 61, 62, 63, 64].map { "space:\(id($0))" }.sorted())
      #expect(shelf.facts.filter { $0.value.recent?.isEmpty == false }.keys.sorted() == ["space:\(id(60))"])
      let plan = WidgetPlanner.pulse(.spaces, family: "systemLarge", shelf: folder.contents(), now: date)
      #expect(plan.rows.map(\.name) == ["Family", "Trip", "Garden", "Books", "Work"])
    }
  }

  /// Without a pulse widget, Spaces' facts stay as the photo frame's badge needs them: no counts, no pictures.
  @Test func withoutAPulseWidgetNothingOfItIsWritten() async throws {
    try await withFolder { folder in
      let library = library()
      let keeper = ShelfKeeper(folder) { [now] in now }
      try await keeper.commit(keeper.prepare(library))
      #expect(folder.shelf()?.facts.isEmpty == true)
      #expect(library.fetched.isEmpty)
    }
  }

  /// A cover or recent photo that may not be shown any more (locked, or gone from the Space) is never written, and a sweep takes
  /// one off that was.
  @Test func aPhotoThatMayNotBeShownLeavesTheFacts() async throws {
    try await withFolder { folder in
      let library = library(), family = id(60)
      // Locked since: the database says so.
      library.state.withLock { $0.pulse[0].recent[0].visibility = .locked }
      try folder.wish(.space(family), now: now)
      let keeper = ShelfKeeper(folder) { [now] in now }
      try await keeper.commit(keeper.prepare(library))
      #expect(folder.shelf()?.facts["space:\(family)"]?.recent?.map(\.id) == [202, 203, 204, 205].map(id))
      library.change(ShelfCandidate(id: id(100), isTrashed: true))
      library.change(ShelfCandidate(id: id(202), visibility: .hidden))
      #expect(try await keeper.sweep(library))
      let facts = try #require(folder.shelf()?.facts["space:\(family)"])
      #expect(facts.cover == nil && facts.recent?.map(\.id) == [203, 204, 205].map(id))
    }
  }

  /// A write reloads Space pulse when what it reads changed: the facts or the Spaces listed; a photo set alone does not.
  @Test func pulseReloadsWhenItsFactsChange() {
    let base = Shelf(writtenAt: now, account: "a", collections: [ShelfCollection(identity: "space:\(id(60))", name: "Family", family: .space)])
    var counted = base
    counted.facts["space:\(id(60))"] = ShelfFacts(newCount: 3)
    #expect(WidgetKinds.changed(base, counted).contains(WidgetKinds.pulse))
    var photos = base
    photos[.space(id(60))] = ShelfSet([ShelfPhoto(id: id(1), file: "1.jpg", link: .photo(id(1)))])
    #expect(!WidgetKinds.changed(base, photos).contains(WidgetKinds.pulse))
  }
}
