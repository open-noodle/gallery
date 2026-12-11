import CoreModel
import Foundation
import Testing
@testable import FeatureLibrary

/// The pinned row's own rules (20.5), as Android's `PinsTest`.
struct PinsTests {
  private let album = Route.album(RemoteId(high: 1, low: 1))
  private let space = Route.space(RemoteId(high: 2, low: 2))
  private let videos = Route.photoList(.videos)

  @Test func untouchedItHoldsFavorites() {
    #expect(Pins.read(nil) == [.photoList(.favorites)])
    #expect(Pins.read([]) == [], "emptied by the user, it stays empty")
  }

  @Test func whatIsWrittenIsReadBackInItsOrder() {
    let pins: [Route] = [space, .photoList(.favorites), album, .deviceAlbum("Recents"), .partner(RemoteId(high: 3, low: 3))]
    #expect(Pins.read(Pins.write(pins)) == pins)
  }

  @Test func onePinThisVersionCannotReadIsLeftOutAndNotTheRow() {
    let saved = Pins.write([album]) + ["{\"aPageOfALaterVersion\":{}}", "not even json"] + Pins.write([videos])
    #expect(Pins.read(saved) == [album, videos])
  }

  @Test func onlyCollectionsOfPhotosArePinnedOnceEachAndAtMostTwelve() {
    #expect(Pins.add([], .settings) == [])
    #expect(Pins.add([], .asset(RemoteId(high: 4, low: 4))) == [])
    #expect(Pins.add([album], album) == [album])
    let full = (1...12).map { Route.album(RemoteId(high: 9, low: UInt64($0))) }
    #expect(Pins.add(full, space) == full)
    #expect(Pins.read(Pins.write(full + [space])).count == 12)
    #expect(Pins.read(Pins.write([album, album, .settings])) == [album])
  }

  @Test func movingStaysInsideTheRow() {
    let pins: [Route] = [album, space, videos]
    #expect(Pins.move(pins, videos, by: -1) == [album, videos, space])
    #expect(Pins.move(pins, album, by: -5) == pins)
    #expect(Pins.move(pins, album, by: 9) == [space, videos, album])
    #expect(Pins.remove(pins, space) == [album, videos])
  }

  /// A pin whose page is gone keeps its place while the others step around it.
  @Test func aStepAmongThoseShownLeavesTheHiddenWhereTheyAre() {
    let gone = Route.album(RemoteId(high: 7, low: 7))
    let pins: [Route] = [album, gone, space, videos]
    #expect(Pins.step(pins, shown: [album, space, videos], space, toward: -1) == [space, album, gone, videos])
    #expect(Pins.step(pins, shown: [album, space, videos], album, toward: 1) == [gone, space, album, videos])
    #expect(Pins.step(pins, shown: [album, space, videos], videos, toward: 1) == pins)
  }

  // MARK: the sheet of what may be pinned

  private var offered: [(Route, String)] {
    [
      (.deviceAlbum("Recents"), "Recents"), (album, "Été à Nice"), (.photoList(.favorites), "Favorites"),
      (.partner(RemoteId(high: 3, low: 3)), "Pat's photos"), (space, "Family"), (.places, "Places"),
      (.album(RemoteId(high: 5, low: 5)), "Berlin"), (.photoList(.archive), "Archive"), (.person(RemoteId(high: 6, low: 6)), "Nina"),
    ]
  }

  @Test func theSheetIsInSectionsPagesAlbumsSpacesThenTheRestEachInItsOrder() {
    let sections = PinGroup.sections(offered, matching: "")
    #expect(sections.map(\.0) == [.pages, .albums, .spaces, .people, .partners, .device])
    #expect(sections[0].1.map(\.1) == ["Favorites", "Places", "Archive"])
    #expect(sections[1].1.map(\.1) == ["Été à Nice", "Berlin"])
    #expect(sections[2].1.map(\.0) == [space])
  }

  @Test func aSearchKeepsTheNamesThatHoldItWhateverTheCaseAndAccentsAndDropsEmptySections() {
    let sections = PinGroup.sections(offered, matching: " ete ")
    #expect(sections.map(\.0) == [.albums])
    #expect(sections[0].1.map(\.1) == ["Été à Nice"])
    #expect(PinGroup.sections(offered, matching: "A").map(\.0) == [.pages, .albums, .spaces, .people, .partners])
    #expect(PinGroup.sections(offered, matching: "zzz").isEmpty)
    #expect(PinGroup.sections([], matching: "").isEmpty)
  }

  @Test func eachKindHasItsSection() {
    #expect(PinGroup(.photoList(.trash)) == .pages)
    #expect(PinGroup(.map) == .pages)
    #expect(PinGroup(.spaceAlbum(RemoteId(high: 1, low: 1), album: RemoteId(high: 2, low: 2))) == .albums)
    #expect(PinGroup(.spacePerson(RemoteId(high: 1, low: 1), space: RemoteId(high: 2, low: 2))) == .people)
  }
}
