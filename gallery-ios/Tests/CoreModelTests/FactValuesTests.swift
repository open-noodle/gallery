import Foundation
import Testing
@testable import CoreModel

/// The values the details edit (23), in the server's words.
struct FactValuesTests {
  @Test func aTimeIsSentOnItsOwnClockWithItsOffset() {
    #expect(TakenAt(year: 2024, month: 5, day: 1, hour: 13, minute: 45, offset: 7200).wire == "2024-05-01T13:45:00+02:00")
    #expect(TakenAt(year: 999, month: 12, day: 31, hour: 0, minute: 5, second: 9, offset: -16200).wire == "0999-12-31T00:05:09-04:30")
    #expect(TakenAt(year: 2024, month: 1, day: 1, hour: 0, minute: 0, offset: 0).wire == "2024-01-01T00:00:00+00:00")
  }

  @Test func anInstantAndItsWallClockAreOneAnother() {
    // 2024-05-01 11:45 UTC is 13:45 in +02:00.
    let at = TakenAt(instantMillis: 1_714_563_900_000, offset: 7200)
    #expect(at == TakenAt(year: 2024, month: 5, day: 1, hour: 13, minute: 45, offset: 7200))
    #expect(at.instantMillis == 1_714_563_900_000)
  }

  /// `edit_datetime.action.dart`: the zone the file names, else this device's.
  @Test func thePickerOpensWhereThePhotoWasTaken() {
    let instant: Int64 = 1_714_563_900_000
    let named = takenAtToEdit(takenAt: instant, zone: "Asia/Tokyo", createdAt: 0, here: .gmt)
    #expect(named.hour == 20 && named.offset == 9 * 3600)
    let written = takenAtToEdit(takenAt: instant, zone: "UTC-5", createdAt: 0, here: .gmt)
    #expect(written.hour == 6 && written.offset == -5 * 3600)
    let unknown = takenAtToEdit(takenAt: instant, zone: "Mars/Olympus", createdAt: 0, here: TimeZone(secondsFromGMT: 3600)!)
    #expect(unknown.offset == 0, "a zone nobody knows is UTC, as the file's time is read")
    let none = takenAtToEdit(takenAt: nil, zone: nil, createdAt: instant, here: TimeZone(secondsFromGMT: 3600)!)
    #expect(none.hour == 12 && none.offset == 3600)
  }

  @Test func zonesAreReadAsTheServerWritesThem() {
    #expect(timeZone(named: "UTC+08:00")?.secondsFromGMT() == 8 * 3600)
    #expect(timeZone(named: "utc-5")?.secondsFromGMT() == -5 * 3600)
    #expect(timeZone(named: "UTC")?.secondsFromGMT() == 0)
    #expect(timeZone(named: "Europe/Berlin")?.identifier == "Europe/Berlin")
    #expect(timeZone(named: "nowhere") == nil)
  }

  @Test func thePickerFindsTagsByPathAndOffersWhatNobodyHas() {
    let tags = [
      PhotoTag(id: RemoteId(high: 1, low: 1), value: "Trips/Žilina"), PhotoTag(id: RemoteId(high: 1, low: 2), value: "Family"),
      PhotoTag(id: RemoteId(high: 1, low: 3), value: "Trips"),
    ]
    let all = tagChoices(tags, query: "")
    #expect(all.tags.map(\.value) == ["Family", "Trips", "Trips/Žilina"])
    #expect(!all.canCreate)
    #expect(tagChoices(tags, query: "zil").tags.map(\.value) == ["Trips/Žilina"])
    #expect(tagChoices(tags, query: "Trips").canCreate == false, "an exact path exists")
    #expect(tagChoices(tags, query: " Pets ").canCreate)
    #expect(tagChoices(tags, query: "Pets").tags.isEmpty)
  }

  @Test func textIsReadTopToBottomThenFromTheLeft() {
    func line(_ t: String, _ x: Double, _ y: Double) -> RecognizedText {
      RecognizedText(t, corners: [.init(x, y), .init(x + 0.1, y), .init(x + 0.1, y + 0.02), .init(x, y + 0.02)])
    }
    let lines = [line("c", 0.1, 0.5), line("b", 0.6, 0.1), line("a", 0.1, 0.105), line("d", 0.5, 0.5)]
    #expect(RecognizedText.readingOrder(lines).map(\.text) == ["a", "b", "c", "d"])
    let at = line("x", 0.25, 0.5).corners(inWidth: 200, height: 100)
    #expect(at.first == .init(50, 50))
  }

  /// `asset_troubleshoot.page.dart`, with the iOS lines always there.
  @Test func troubleshootingListsTheIcloudLinesEvenWhenEmpty() {
    var f = TroubleshootFacts()
    f.cloudId = "ABC:001"
    f.latitude = 1.5
    f.longitude = 2
    let lines = Dictionary(f.lines.map { ($0.0, $0.1) }, uniquingKeysWith: { a, _ in a })
    #expect(lines["Cloud ID"] == .some("ABC:001"))
    #expect(lines["Adjustment Time"] == .some(nil))
    #expect(lines["GPS Coordinates"] == .some("1.5, 2.0"))
    #expect(lines["Album"] == nil, "no line for albums it is in none of")
  }
}
