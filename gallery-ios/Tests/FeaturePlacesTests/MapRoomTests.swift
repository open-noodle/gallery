import Foundation
import Testing
@testable import FeaturePlaces

/// Heights as on an iPhone 17 Pro Max: 840 points from under the title to the bottom of the screen, of which the two bars take
/// 141, folded into one 85, and none of them while searching (the home indicator's 34).
@Suite struct MapRoomTests {
  private let whole = 840.0
  private func room(below: Double, keyboard: Double = 0, isSearching: Bool = false) -> MapRoom {
    MapRoom(height: whole - below, below: below, bars: 141, keyboard: keyboard, isSearching: isSearching)
  }
  /// From the bottom of the screen to the sheet's top.
  private func top(_ room: MapRoom, below: Double, expanded: Bool = false) -> Double { room.sheet(expanded: expanded) + below }

  @Test func theSheetPeeksAQuarterOfThePageOverTheBars() {
    let room = room(below: 141)
    #expect(room.peek == 699 * 0.25)
    #expect(room.sheet(expanded: false) == room.peek)
    #expect(room.sheet(expanded: true) == 699 * 0.75)
  }

  @Test(arguments: [85.0, 34.0]) func barsThatFoldOrGoMoveNeitherTheMapNorTheSheet(below: Double) {
    let open = room(below: 141), folded = room(below: below)
    #expect(folded.peek == open.peek)
    for expanded in [false, true] {
      #expect(top(folded, below: below, expanded: expanded) == top(open, below: 141, expanded: expanded))
    }
  }

  @Test func theKeyboardMovesOnlyTheButtons() {
    let open = room(below: 141), typing = room(below: 34, keyboard: 335, isSearching: true)
    #expect(typing.peek == open.peek)
    #expect(top(typing, below: 34) == top(open, below: 141))
    // Above the field, which stands on the keyboard.
    #expect(typing.buttons + 34 >= 335 + 72)
    #expect(open.buttons == open.peek)
  }

  @Test func withoutAKeyboardTheButtonsStandOnTheSheet() {
    let searched = room(below: 34, keyboard: 34, isSearching: true)
    #expect(searched.buttons == searched.sheet(expanded: false))
    #expect(searched.field == 0)
  }

  @Test func aLowPageStillShowsHowManyThereAre() {
    #expect(MapRoom(height: 300, below: 50, bars: 50, keyboard: 50, isSearching: false).peek == 148)
  }
}
