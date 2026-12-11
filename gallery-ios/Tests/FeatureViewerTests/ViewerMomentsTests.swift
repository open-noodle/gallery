import Testing
@testable import FeatureViewer

/// The face marked over a paused video (38.2): Flutter's `hasLeftMoment`.
struct ViewerMomentsTests {
  @Test func theMarkGoesOnlyWhenThePlayerMovesAwayFromTheMoment() {
    #expect(!MomentMarkRule.hasLeft(position: 12.5, moment: 12.5), "the seek that placed it")
    #expect(!MomentMarkRule.hasLeft(position: 14.4, moment: 12.5) && !MomentMarkRule.hasLeft(position: 10.6, moment: 12.5))
    #expect(MomentMarkRule.hasLeft(position: 14.6, moment: 12.5) && MomentMarkRule.hasLeft(position: 0, moment: 12.5))
  }

  /// The switch has its place in the menu, after Edit, and nowhere else (15.9).
  @Test func spatialSceneIsInTheMenuAfterEdit() {
    #expect(Array(ViewerBars.inMenu.prefix(2)) == [.edit, .spatialScene])
    #expect(!ViewerBars.underAdd.contains(.spatialScene))
  }
}
