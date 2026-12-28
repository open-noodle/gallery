@testable import CoreHTTP
@testable import CoreREST
import CoreAPI
import CoreModel
import Foundation
import Testing

private final class RecapServer: HTTPTransport {
  let answer = Shared<@Sendable () throws -> String>({ "{}" })
  let sent = Shared<[String]>([])

  func execute(_ request: ApiRequest) async throws -> Data {
    sent.change { $0.append("\(request.method) \(request.path.joined(separator: "/"))") }
    return Data(try answer.value().utf8)
  }
}

private func asset(_ n: UInt64, _ date: String = "2025-07-04") -> String {
  #"{"id":"\#(RemoteId.number(n))","type":"IMAGE","date":"\#(date)","thumbhash":"1QcSHQRnh493V4dIh4eXh1h4kJUI"}"#
}

private func place(_ city: String, _ more: String = "") -> String {
  #"{"country":"France","city":"\#(city)","latitude":48.08,"longitude":7.36,"count":9,"days":2,"firstDate":"2025-07-04","years":[2023,2025],"distanceKm":610\#(more)}"#
}

private func person(_ n: UInt64, _ name: String) -> String {
  #"{"id":"\#(RemoteId.number(n))","name":"\#(name)","isPet":false,"count":12,"days":5,"firstDate":"1969-12-30"}"#
}

struct RecapCallsTests {
  private let server = RecapServer()
  private var calls: RecapCalls { RecapCalls(ApiCaller(server), user: .number(1)) }

  private func recap(_ json: String, _ year: Int? = 2025) async throws -> Recap {
    server.answer.change { $0 = { json } }
    return try await calls.recap(year)
  }

  @Test func theYearsComeWithTheirCoversAndAllTimeWithItsCount() async throws {
    server.answer.change { $0 = { #"{"years":[{"year":2025,"count":1302,"asset":\#(asset(7))},{"year":2024,"count":88,"asset":null},{"count":1}],"allTimeCount":10796,"since":"2009-05-01"}"# } }
    let list = try await calls.list()
    #expect(list.years.map(\.year) == [2025, 2024] && list.years.map(\.count) == [1302, 88] && list.allTimeCount == 10796)
    #expect(list.years[0].cover?.photo.id == .number(7) && list.years[1].cover == nil)
    #expect(server.sent.value == ["GET recaps"])
  }

  /// An older Gallery and stock Immich do not know the address.
  @Test(arguments: [AppError.unsupported, .gone]) func aServerWithoutRecapsHasNone(_ error: AppError) async throws {
    server.answer.change { $0 = { throw error } }
    #expect(try await calls.list() == RecapList(years: [], allTimeCount: 0))
  }

  @Test func aServerThatIsAwayIsNoServerWithoutRecaps() async {
    server.answer.change { $0 = { throw AppError.unreachable } }
    await #expect(throws: AppError.self) { try await calls.list() }
  }

  @Test func aYearAndAllTimeHaveAddressesOfTheirOwn() async throws {
    _ = try await recap("{}")
    #expect(try await recap("{}", nil).year == nil)
    #expect(server.sent.value == ["GET recaps/2025", "GET recaps/all-time"])
  }

  @Test func aPageOfALaterServerIsLeftOutAndSoIsOneWithoutWhatItIsAbout() async throws {
    let found = try await recap(#"{"pages":["cover","weather","people","pair","hours","poster"],"people":[\#(person(3, "Ada"))],"hours":[1,2]}"#)
    #expect(found.pages == [.cover, .people, .poster])
  }

  @Test func everythingIsRead() async throws {
    let pages = RecapPage.allCases.map { "\"\($0.rawValue)\"" }.joined(separator: ",")
    let hours = (0..<24).map { "\($0)" }.joined(separator: ",")
    let found = try await recap(#"""
      {"year":2025,"pages":[\#(pages)],"count":1302,"previousCount":1000,"videoSeconds":4200.5,
      "periods":[{"period":1,"count":30,"asset":null},{"period":7,"count":400,"asset":\#(asset(7))}],"dayCount":180,"days":["2025-01-01","2025-07-04"],
      "longestStreak":{"start":"2025-07-01","end":"2025-07-14","days":14},"longestBreak":{"start":"2025-02-01","end":"2025-02-09","days":9},
      "busiestDay":{"date":"2025-07-04","count":96,"city":"Vík","asset":\#(asset(8))},"hours":[\#(hours)],"countries":["Iceland","France"],"cityCount":9,
      "distanceKm":7800,"tripCount":3,"home":\#(place("Hamburg")),"places":[\#(place("Colmar")),{"latitude":120,"longitude":0}],"furthest":\#(place("Vík", ",\"asset\":\(asset(9))")),
      "newPlaces":[\#(place("Flåm"))],"newPlaceCount":4,"returnedPlaces":[\#(place("Colmar"))],"people":[\#(person(3, "Ada"))],"pets":[\#(person(4, "Rex"))],
      "newPeople":[\#(person(5, "Bo"))],"newPeopleCount":2,"pair":{"people":[\#(person(3, "Ada")),\#(person(5, "Bo"))],"count":31,"asset":\#(asset(10))},
      "biggestGroup":{"people":11,"asset":\#(asset(11))},"cameras":[{"name":"Pixel 9","count":800}],"milestones":[{"number":10000,"asset":\#(asset(12))}],
      "firstAsset":\#(asset(13, "2025-01-01")),"lastAsset":\#(asset(14, "2025-12-31")),"colors":["#0a0b0c","red"]}
      """#)
    #expect(found.pages == RecapPage.allCases)
    #expect(found.count == 1302 && found.previousCount == 1000 && found.videoSeconds == 4200.5 && found.periods.map(\.period) == [1, 7])
    #expect(found.days == [CalendarDay(year: 2025, month: 1, day: 1), CalendarDay(year: 2025, month: 7, day: 4)])
    #expect(found.longestStreak == 14 && found.longestBreak == 9 && found.busiestDay?.city == "Vík" && found.hours.count == 24)
    #expect(found.countryCount == 2 && found.cityCount == 9 && found.kilometers == 7800 && found.tripCount == 3)
    #expect(found.home?.city == "Hamburg" && found.places.map(\.city) == ["Colmar"], "a place that is nowhere is none")
    #expect(found.furthest?.kilometers == 610 && found.returnedPlaces.first?.years == [2023, 2025] && found.newPlaceCount == 4)
    #expect(found.people.first?.firstDay == CalendarDay(year: 1969, month: 12, day: 30), "older than 1970 is a day too")
    #expect(found.pets.map(\.name) == ["Rex"] && found.newPeopleCount == 2 && found.pair?.people.map(\.name) == ["Ada", "Bo"])
    #expect(found.biggestGroup?.people == 11 && found.cameras.first?.name == "Pixel 9" && found.milestones.first?.number == 10000)
    #expect(found.firstPhoto?.day.month == 1 && found.lastPhoto?.day.month == 12 && found.colors == [0x0A0B0C])
    #expect(found.lastPhoto?.photo.facts.thumbHash != nil && found.lastPhoto?.photo.facts.owner == .number(1))
  }
}
