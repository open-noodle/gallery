import CoreGraphics
import CoreModel
import Foundation
import Testing
@testable import HomeWidgets

/// The photo frame (`specs/2026-12-15-native-widgets-design.md`, "1. Photo frame"): its caption per size and setting, the source
/// badge, "from" for someone else's Space photo, the large size's controls and the state they move, and the picker's sections.
struct PhotoFrameTests {
  private let start: Int64 = 1_800_000_000_000
  private var now: Date { Date(timeIntervalSince1970: Double(start) / 1000) }
  private var state: WidgetState { WidgetState(seed: 7, start: start) }
  private let pixels = CGSize(width: 510, height: 510)

  private func photo(_ n: Int, place: String? = nil, takenAt: String? = nil, owner: String? = nil, in key: ShelfKey? = nil) -> ShelfPhoto {
    ShelfPhoto(
      id: id(n), file: "\(n).jpg", link: key.map { .of(id(n), memory: nil, in: $0) } ?? .photo(id(n)), takenAt: takenAt, place: place,
      ownerName: owner
    )
  }

  private var shelf: Shelf {
    var shelf = Shelf(
      writtenAt: 1, account: "a",
      collections: [
        ShelfCollection(identity: "album:\(id(50))", name: "Holidays", family: .album),
        ShelfCollection(identity: "space:\(id(60))", name: "Climbing crew", family: .space),
        ShelfCollection(identity: "person:\(id(70))", name: "Mia", family: .person),
        ShelfCollection(identity: "space-person:\(id(60)):\(id(71))", name: "Tom", family: .person, section: "Climbing crew"),
      ],
      facts: ["space:\(id(60))": ShelfFacts(name: "Climbing crew", color: "green")]
    )
    shelf[.all] = ShelfSet([photo(1, place: "Algarve", takenAt: "2023-08-14")])
    shelf[.favorites] = ShelfSet([photo(2, place: "Lisbon", takenAt: "2024-05-02")])
    shelf[.album(id(50))] = ShelfSet([photo(3, takenAt: "2022-01-01", in: .album(id(50)))])
    shelf[.space(id(60))] = ShelfSet([photo(4, place: "Dolomites", takenAt: "2025-09-03", owner: "Tom", in: .space(id(60)))])
    shelf[.person(id(70))] = ShelfSet([photo(5, place: "Vienna", in: .person(id(70)))])
    shelf[.spacePerson(space: id(60), person: id(71))] = ShelfSet([photo(6, owner: "Tom", in: .spacePerson(space: id(60), person: id(71)))])
    return shelf
  }

  private func first(_ source: WidgetSource?, _ caption: WidgetCaptionMode, _ size: HomeWidgetSize) -> WidgetEntryPlan {
    WidgetPlanner.frame(source, caption: caption, size: size, shelf: .ready(shelf), pixels: pixels, now: now, state: state).entries[0]
  }

  /// Small: the photo with its place, then its month and year, bottom-left; nothing else on it.
  @Test func smallShowsThePlaceAndDateAndNothingElse() {
    let entry = first(.all, .placeAndDate, .small)
    #expect(entry.caption == "Algarve" && entry.captionDate == "2023-08-14")
    #expect(entry.badge == nil && entry.from == nil && !entry.controls)
    // Off: the photo alone.
    let off = first(.all, .off, .small)
    #expect(off.caption == nil && off.captionDate == nil)
    // A photo without a place still says when.
    let album = first(.album(id(50)), .placeAndDate, .small)
    #expect(album.caption == nil && album.captionDate == "2022-01-01")
  }

  /// Medium: a collection's badge top-left, a Space with its colour; someone else's Space photo says whose.
  @Test func mediumAddsTheSourceBadgeAndWhoseItIs() {
    let space = first(.space(id(60)), .placeAndDate, .medium)
    #expect(space.badge == WidgetBadge(kind: .space, name: "Climbing crew", color: "green"))
    #expect(space.caption == "Dolomites" && space.captionDate == "2025-09-03" && space.from == "Tom" && !space.controls)
    #expect(first(.favorites, .placeAndDate, .medium).badge == WidgetBadge(kind: .favorites))
    #expect(first(.album(id(50)), .placeAndDate, .medium).badge == WidgetBadge(kind: .album, name: "Holidays"))
    #expect(first(.person(id(70)), .placeAndDate, .medium).badge == WidgetBadge(kind: .person, name: "Mia"))
    #expect(first(.spacePerson(space: id(60), person: id(71)), .placeAndDate, .medium).badge == WidgetBadge(kind: .person, name: "Tom"))
    // All photos has no badge; a Space person's photo is not "from" anyone (the person is the subject).
    #expect(first(.all, .placeAndDate, .medium).badge == nil)
    #expect(first(.spacePerson(space: id(60), person: id(71)), .placeAndDate, .medium).from == nil)
    // Small never says whose.
    #expect(first(.space(id(60)), .placeAndDate, .small).from == nil)
  }

  /// The collection's name as the caption: the badge would say it twice, so there is none; all photos has no name.
  @Test func theCollectionsNameAsCaptionReplacesTheBadge() {
    let space = first(.space(id(60)), .collectionName, .medium)
    #expect(space.caption == "Climbing crew" && space.captionDate == nil && space.badge == nil && space.from == "Tom")
    #expect(first(.all, .collectionName, .large).caption == nil)
    // Off says nothing of whose either.
    #expect(first(.space(id(60)), .off, .medium).from == nil)
  }

  /// Large: the same, with previous, shuffle and next.
  @Test func largeHasTheControls() {
    let entry = first(.favorites, .placeAndDate, .large)
    #expect(entry.controls && entry.badge == WidgetBadge(kind: .favorites) && entry.caption == "Lisbon")
    #expect(first(.all, .off, .extraLarge).controls)
    // A message has no controls.
    let missing = WidgetPlanner.frame(.space(id(99)), caption: .off, size: .large, shelf: .ready(shelf), pixels: pixels, now: now, state: state)
    #expect(missing.entries.map(\.message) == [.albumMissing] && !missing.entries[0].controls)
  }

  /// A tap opens the photo within its source.
  @Test func aTapOpensThePhotoWithinItsSource() {
    #expect(first(.space(id(60)), .off, .small).photo?.link.path == "asset?id=\(id(4))&in=space:\(id(60))")
    #expect(first(.spacePerson(space: id(60), person: id(71)), .off, .small).photo?.link.path
      == "asset?id=\(id(6))&in=space-person:\(id(60)):\(id(71))")
  }

  /// The setting a widget was placed with before captions: its "show album name" decides.
  @Test func theCaptionDefaultsFromShowAlbumName() {
    #expect(WidgetCaptionMode.resolve(nil, showAlbumName: true) == .collectionName)
    #expect(WidgetCaptionMode.resolve(nil, showAlbumName: false) == .off)
    #expect(WidgetCaptionMode.resolve(.placeAndDate, showAlbumName: true) == .placeAndDate)
    // `random` is the frame at small with that caption, as today's widgets drew it.
    let old = WidgetPlanner.random(.album(id(50)), showAlbumName: true, shelf: .ready(shelf), pixels: pixels, now: now, state: state)
    #expect(old.entries.map(\.caption) == ["Holidays"] && old.entries.allSatisfy { $0.badge == nil && !$0.controls })
  }

  @Test(arguments: [("systemSmall", HomeWidgetSize.small), ("systemMedium", .medium), ("systemLarge", .large),
                    ("systemExtraLarge", .extraLarge), ("accessoryCircular", .small), ("later", .small)])
  func sizesByTheirFamilysName(_ name: String, _ size: HomeWidgetSize) {
    #expect(HomeWidgetSize(family: name) == size)
  }

  // MARK: Previous, shuffle, next

  @Test func nextAndPreviousMoveTheOffsetAndShuffleTakesAnotherSeed() {
    let state = WidgetState(seed: 7, start: start, offset: 2)
    #expect(state.stepped(.next, seed: 99) == WidgetState(seed: 7, start: start, offset: 3))
    #expect(state.stepped(.previous, seed: 99) == WidgetState(seed: 7, start: start, offset: 1))
    #expect(state.stepped(.shuffle, seed: 99) == WidgetState(seed: 99, start: start, offset: 2))
  }

  /// What a button's intent does in the extension: the state file changes, and the timeline built again shows the next photo.
  @Test func aStepIsKeptInTheFolderAndTheNextTimelineShowsIt() async throws {
    try await withFolder { folder in
      var all = Shelf(writtenAt: 1)
      all[.all] = ShelfSet((1...20).map { photo($0) })
      let key = WidgetStateKey(kind: "random", identity: "all", family: "systemLarge")
      func shown() -> RemoteId? {
        let state = folder.widgetState(key, now: start, seed: { 7 })
        return WidgetPlanner.frame(.all, caption: .off, size: .large, shelf: .ready(all), pixels: pixels, now: now, state: state)
          .entries[0].photo?.id
      }
      let before = shown()
      let order = WidgetPlanner.frame(.all, caption: .off, size: .large, shelf: .ready(all), pixels: pixels, now: now, state: state)
        .entries.map(\.photo?.id)
      try folder.step(key, .next, now: start, seed: { 8 })
      #expect(shown() == order[1])
      try folder.step(key, .next, now: start, seed: { 8 })
      #expect(shown() == order[2])
      try folder.step(key, .previous, now: start, seed: { 8 })
      #expect(shown() == order[1])
      try folder.step(key, .shuffle, now: start, seed: { 8 })
      #expect(folder.widgetState(key) == WidgetState(seed: 8, start: start, offset: 1) && before == order[0])
      // A step on a widget that has no state yet makes one first.
      let other = WidgetStateKey(kind: "random", identity: "favorites", family: "systemLarge")
      try folder.step(other, .next, now: start, seed: { 5 })
      #expect(folder.widgetState(other) == WidgetState(seed: 5, start: start, offset: 1))
    }
  }

  // MARK: The picker

  @Test func thePickerListsAllAndFavoritesThenAlbumsSpacesAndPeople() {
    let sections = WidgetChoices.sections(shelf)
    #expect(sections.map(\.title) == ["library", "albums", "spaces", "people"])
    #expect(sections[0].choices.map(\.id) == ["all", "favorites"] && sections[0].choices.map(\.name) == ["all_photos", "favorites"])
    // An album by its bare id, as the first widgets stored it; the others by identity.
    #expect(sections[1].choices == [WidgetChoice(id: "\(id(50))", name: "Holidays")])
    #expect(sections[2].choices == [WidgetChoice(id: "space:\(id(60))", name: "Climbing crew")])
    #expect(sections[3].choices == [
      WidgetChoice(id: "person:\(id(70))", name: "Mia"),
      WidgetChoice(id: "space-person:\(id(60)):\(id(71))", name: "Tom", subtitle: "Climbing crew"),
    ])
    // Without a shelf, or with no Spaces: the empty sections are left out.
    #expect(WidgetChoices.sections(nil).map(\.title) == ["library"])
  }

  @Test func searchingMatchesNamesAndSpacesWithoutCaseOrAccents() {
    var shelf = shelf
    shelf.collections.append(ShelfCollection(identity: "album:\(id(51))", name: "Été à Nice", family: .album))
    let sections = WidgetChoices.sections(shelf)
    #expect(WidgetChoices.matching("ete", sections).flatMap(\.choices).map(\.name) == ["Été à Nice"])
    #expect(WidgetChoices.matching("CLIMB", sections).map(\.title) == ["spaces", "people"])
    #expect(WidgetChoices.matching("  ", sections) == sections)
    #expect(WidgetChoices.matching("zzz", sections).isEmpty)
  }
}
