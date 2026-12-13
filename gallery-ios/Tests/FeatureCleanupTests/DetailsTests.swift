import CoreModel
import Foundation
import Testing
@testable import FeatureCleanup

/// The details sheet (`cleanup_details_sheet_test`): the card's data at once, the server's filled in after, nothing asked
/// offline, and the links only where the app gave them.
@MainActor struct DetailsTests {
  @Test func theCardsDataFirstThenTheServers() async {
    let h = Harness()
    let asset = CleanupAsset(id: "a", fileName: "a.jpg", localDateTime: "2022-08-15T09:00:00.000Z", city: "Porto")
    let model = DetailsModel(h.feature, asset, place: "Photo 1 of 5", signal: nil)
    #expect(model.details == nil && model.day == CalendarDay(year: 2022, month: 8, day: 15))
    await model.load()
    #expect(model.details?.camera == "X100V" && model.details?.albums == ["Holidays"])
  }

  @Test func offlineItShowsWhatTheCardHas() async {
    let h = Harness()
    h.online.value = false
    let model = DetailsModel(h.feature, photo("a"), place: nil, signal: nil)
    await model.load()
    #expect(model.details == nil)
  }

  @Test func openAndShowThatDayGoThroughTheApp() {
    let h = Harness()
    let model = DetailsModel(h.feature, photo("a"), place: nil, signal: nil)
    var days: [CalendarDay] = []
    #expect(model.canOpen && !model.canShowDay)
    h.feature.hooks.showDay = { days.append($0) }
    model.open()
    model.showDay()
    #expect(h.opened == ["a"] && days == [CalendarDay(year: 2022, month: 8, day: 15)])
  }
}
