import CoreGraphics
import CoreModel
import Foundation
import Testing
@testable import HomeWidgets

/// What a widget is about, written as one string in the shelf, the wishes, the widget state and the settings of the widget.
struct WidgetSourceTests {
  private let now = Date(timeIntervalSince1970: 1_800_000_000)

  @Test func everyIdentityReadsBackAsItself() {
    let sources: [WidgetSource] = [
      .all, .favorites, .memories, .album(id(1)), .space(id(2)), .spaces, .person(id(3)), .spacePerson(space: id(2), person: id(4)),
      .birthdays(nil), .birthdays(.favorites), .birthdays(.space(id(2))), .backup, .cleanup, .feed, .place("Lisbon"),
    ]
    for source in sources {
      #expect(WidgetSource(identity: source.identity) == source, "\(source.identity)")
    }
    #expect(WidgetSource.spacePerson(space: id(2), person: id(4)).identity == "space-person:\(id(2)):\(id(4))")
    #expect(WidgetSource.birthdays(.space(id(2))).identity == "birthdays:space:\(id(2))")
  }

  /// A prefix this build does not know, or an id that is not one, is no source: never all photos, never another source.
  @Test func anUnknownPrefixIsUnknown() {
    for text in ["foo:1", "album:x", "space-person:\(id(2))", "space:\(id(2)):x", "birthdays:other", "place:", "All", "", id(1).description] {
      #expect(WidgetSource(identity: text) == .unknown(text), "\(text)")
      #expect(WidgetSource(identity: text).shelfKey == nil)
    }
  }

  /// Only photo sources have a set on the shelf.
  @Test func photoSourcesHaveASet() {
    #expect(WidgetSource.space(id(2)).shelfKey == .space(id(2)))
    #expect(WidgetSource.spacePerson(space: id(2), person: id(4)).shelfKey == .spacePerson(space: id(2), person: id(4)))
    for source: WidgetSource in [.spaces, .backup, .birthdays(nil), .place("Lisbon"), .feed, .cleanup] { #expect(source.shelfKey == nil) }
    for key: ShelfKey in [.all, .favorites, .memories, .album(id(1)), .space(id(2)), .person(id(3)), .spacePerson(space: id(2), person: id(4))] {
      #expect(ShelfKey(name: key.name) == key && key.source.shelfKey == key)
    }
  }

  /// The ids today's widgets were set to stay theirs: all, favorites, or an album's bare id.
  @Test func aWidgetAlbumIdReadsAsItsSource() {
    #expect(WidgetSource(entity: "all") == .all)
    #expect(WidgetSource(entity: "favorites") == .favorites)
    #expect(WidgetSource(entity: id(1).description) == .album(id(1)))
    #expect(WidgetSource(entity: "album:\(id(1))") == .album(id(1)))
    #expect(WidgetSource(entity: "space:\(id(2))") == .space(id(2)))
    #expect(WidgetSource(entity: "foo:bar") == .unknown("foo:bar"))
  }

  /// `Widgets.swift` took any id that was not an album's for all photos.
  @Test func aWidgetAlbumOfAnUnknownKindIsNotFoundNotAllPhotos() {
    var shelf = Shelf(writtenAt: 1)
    shelf[.all] = ShelfSet([ShelfPhoto(id: id(9), file: "9.jpg", link: .photo(id(9)))])
    let plan = WidgetPlanner.random(
      WidgetSource(entity: "foo:bar"), showAlbumName: false, shelf: .ready(shelf), pixels: .zero, now: now, state: WidgetState(seed: 1, start: 0)
    )
    #expect(plan.entries.map(\.message) == [.albumMissing] && plan.entries[0].photo == nil && plan.wish == nil)
  }

  @Test func theStateKeyIsKindSourceAndSize() {
    #expect(WidgetStateKey(kind: "random", identity: "album:\(id(1))", family: "systemLarge").text == "random|album:\(id(1))|systemLarge")
  }
}

/// What may be shown, for the sources of Batch 1. The whole matrix is `fixtures/widgets/rules.json`'s.
struct ShelfRulesTests {
  @Test func aSpaceShowsWhatItsPageShowsWhoeverAddedIt() {
    let space = ShelfKey.space(id(2))
    #expect(ShelfRules.allows(ShelfCandidate(id: id(1), visibility: .timeline, isOwn: false), in: space))
    #expect(ShelfRules.allows(ShelfCandidate(id: id(1), visibility: .archive, isOwn: false), in: space))
    for bad in [ShelfCandidate(id: id(2), visibility: .locked), ShelfCandidate(id: id(3), visibility: .hidden),
                ShelfCandidate(id: id(4), isTrashed: true), ShelfCandidate(id: id(5), isImage: false), ShelfCandidate(id: id(6), visibility: nil)] {
      #expect(!ShelfRules.allows(bad, in: space))
    }
  }

  @Test func aPersonShowsTheirTimelinePhotosOnly() {
    for person in [ShelfKey.person(id(3)), .spacePerson(space: id(2), person: id(3))] {
      #expect(ShelfRules.allows(ShelfCandidate(id: id(1), visibility: .timeline, isOwn: false), in: person))
      for bad in [ShelfCandidate(id: id(2), visibility: .archive), ShelfCandidate(id: id(3), visibility: .locked),
                  ShelfCandidate(id: id(4), visibility: .hidden), ShelfCandidate(id: id(5), isTrashed: true), ShelfCandidate(id: id(6), isImage: false)] {
        #expect(!ShelfRules.allows(bad, in: person))
      }
    }
  }
}
