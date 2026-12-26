import CoreAPI
import CoreModel
import Foundation
import GalleryStrings
import Testing
@testable import FeatureMemories

func photo(
  _ n: Int64, _ day: CalendarDay = CalendarDay(year: 2020, month: 5, day: 10), video: Int64? = nil, owner: UInt64 = 1, width: Int? = nil, height: Int? = nil,
  at: Int64? = nil
) -> MemoryPhoto {
  let ref = AssetRef(row: RowKey(low: n), remote: RemoteId(high: 7, low: UInt64(n)))!
  let at = at ?? Int64(day.number) * 86_400_000 + 43_200_000
  return MemoryPhoto(
    PhotoFacts(ref: ref, owner: RemoteId(high: 0, low: owner), kind: video == nil ? .image : .video, createdAt: at, width: width, height: height, milliseconds: video),
    localDateTime: at)
}

func memory(
  _ n: UInt64, _ data: String = #"{"year":2020}"#, _ kind: MemoryKind = .onThisDay, photos: [MemoryPhoto]? = nil, saved: Bool = false,
  show: Int64? = nil, seen: Bool = false
) -> Memory {
  let day = Int64(CalendarDay(year: 2020, month: 5, day: 10).number) * 86_400_000
  return Memory(
    id: RemoteId(high: 9, low: n), kind: kind, data: Data(data.utf8), isSaved: saved, memoryAt: day, showAt: show, isSeen: seen,
    photos: photos ?? [photo(Int64(n) * 10), photo(Int64(n) * 10 + 1), photo(Int64(n) * 10 + 2)])!
}

func yearRecap(_ n: UInt64, seen: Bool = false, saved: Bool = false, show: CalendarDay = CalendarDay(year: 2026, month: 1, day: 1)) -> Memory {
  memory(
    n, #"{"ruleId":"year_recap","context":{"year":2025,"count":1302}}"#, .rule, saved: saved, show: Int64(show.number) * 86_400_000, seen: seen)
}

/// `memory_card_text_test.dart`, `memory_title_test.dart`, `memory_list_page_test.dart`, `memory_bottom_info_test.dart`: the words, from
/// the strings that ship. Which title a memory has is in `MemoryTitleTests`.
struct MemoryWordsTests {
  private func words(_ locale: String = "en") -> MemoryWords {
    MemoryWords(
      StringCatalog.shared.strings(AppLocale(locale)), today: { CalendarDay(year: 2026, month: 4, day: 23) }, zone: { TimeZone(identifier: "UTC")! }
    )
  }

  private func title(_ rule: String, _ facts: String, _ locale: String = "en") -> String {
    words(locale).title(memory(1, #"{"ruleId":"\#(rule)","context":\#(facts)}"#, .rule))
  }

  @Test(arguments: [
    ("month_recap", #"{"year":2025,"month":9,"count":12}"#, "September 2025"),
    ("season_recap", #"{"seasonYear":2025,"season":"autumn","count":20}"#, "Autumn 2025"),
    ("season_recap", #"{"seasonYear":2024,"season":"winter"}"#, "Winter 2024"),
    ("season_recap", #"{"seasonYear":2024,"season":"spring"}"#, "Spring 2024"),
    ("season_recap", #"{"seasonYear":2024,"season":"summer"}"#, "Summer 2024"),
    ("trip_anniversary", #"{"placeLabel":"Munich, Germany","yearsAgo":2}"#, "Your trip to Munich, Germany"),
    ("recent_trip", #"{"placeLabel":"Paris, France"}"#, "Recent trip to Paris, France"),
    ("birthday", #"{"personName":"Alice","variant":"across_years"}"#, "Happy birthday, Alice"),
    ("favorites_throwback", #"{"year":2023,"month":7,"count":6}"#, "Favorite moments from July 2023"),
    ("on_this_day_place", #"{"city":"Lisbon","count":11,"years":[2021,2023]}"#, "On this day in Lisbon"),
    ("people_together", #"{"personAName":"Anna","personBName":"Ben","count":6}"#, "Anna & Ben"),
    ("video_moments", #"{"year":2023,"month":7,"count":9}"#, "Video moments from July 2023"),
    ("themed", #"{"year":2023,"theme":"sunset","count":18}"#, "Sunsets from 2023"),
    ("themed", #"{"year":2023,"theme":"beach"}"#, "Beach days from 2023"),
    ("themed", #"{"year":2023,"theme":"food"}"#, "Food from 2023"),
    ("themed", #"{"year":2023,"theme":"mountains"}"#, "Mountains from 2023"),
    ("themed", #"{"year":2023,"theme":"snow"}"#, "Snow days from 2023"),
    ("themed", #"{"year":2023,"theme":"city_night"}"#, "City lights from 2023"),
    ("person_throwback", #"{"personName":"Anna","count":23,"month":8,"year":2023}"#, "Times with Anna"),
    ("year_recap", #"{"year":2025,"count":1302}"#, "Your 2025"),
    ("year_recap", #"{"count":1302}"#, "Memory"),
    ("some_future_rule", "{}", "Memory"),
    ("season_recap", #"{"count":20}"#, "Memory"),
  ])
  func everyRuleHasItsTitle(_ rule: String, _ facts: String, _ expected: String) { #expect(title(rule, facts) == expected) }

  @Test func aTitleTheServerWroteIsKept() {
    #expect(words().title(memory(1, #"{"ruleId":"month_recap","context":{"year":2025,"month":9},"title":"Our September"}"#, .rule)) == "Our September")
  }

  @Test func onThisDayCountsTheYearsAndIsADateInTheList() {
    #expect(words().title(memory(1, #"{"year":2024}"#)) == "2 years ago")
    #expect(words().title(memory(1, #"{"year":2025}"#)) == "1 year ago")
    #expect(words().title(memory(1, "{}")) == "Memory")
    #expect(words().listTitle(memory(1, #"{"year":2024}"#)) == "May 10, 2020")
    #expect(words().listTitle(memory(1, #"{"title":"Trip"}"#, .rule)) == "Trip", "a rule keeps its title there")
    #expect(words().listTitle(memory(1, #"{"personName":"Katie"}"#, .birthday)) == "Katie's birthday")
  }

  @Test func aBirthdayHasTheAgeOnThePhotoThatShows() {
    let katie = memory(1, #"{"year":1995,"personName":"Katie"}"#, .birthday)
    func on(_ year: Int) -> String { words().title(katie, photo: photo(1, CalendarDay(year: year, month: 9, day: 28))) }
    #expect(words().title(katie) == "Katie's birthday")
    #expect(on(2015) == "Katie's birthday · 20 years old" && on(1996) == "Katie's birthday · 1 year old")
    #expect(on(1995) == "Katie's birthday" && on(1990) == "Katie's birthday")
    #expect(words().title(memory(1, "{}", .birthday)) == "Unknown")
    #expect(words().title(memory(1, #"{"year":2024}"#), photo: photo(1)) == "2 years ago", "the photo says nothing of another")
    #expect(words().hasCake(katie) && !words().hasCake(memory(1)))
  }

  @Test func datesAndYearsAreTheReadersAndGregorian() {
    #expect(words().date(photo(1, CalendarDay(year: 2015, month: 9, day: 28))) == "September 28, 2015")
    #expect(words("de").date(photo(1, CalendarDay(year: 2015, month: 9, day: 28))) == "28. September 2015")
    #expect(title("month_recap", #"{"year":2025,"month":9}"#, "fr") == "septembre 2025")
    // Where the region counts other years, the photo's is still the one the server has.
    #expect(words("th").date(photo(1, CalendarDay(year: 2015, month: 9, day: 28))).contains("2015"))
    #expect(title("themed", #"{"year":2023,"theme":"food"}"#).contains("2,023") == false)
  }

  @Test func theDayIsTheOneWhereItWasTaken() {
    var late = photo(1, CalendarDay(year: 2020, month: 5, day: 10))
    late.localDateTime = Int64(CalendarDay(year: 2020, month: 5, day: 11).number) * 86_400_000
    #expect(words().date(late) == "May 11, 2020")
    late.localDateTime = nil
    #expect(words().date(late) == "May 10, 2020", "where that is not known, as the device has it")
    late.localDateTime = -1
    #expect(words().date(late) == "December 31, 1969")
  }

  @Test func aCardSaysWhatItIs() {
    #expect(words().label(memory(1), "2 years ago") == "Memory, 2 years ago")
    #expect(words().label(memory(1), "Memory") == "Memory")
  }

  /// Every language that is kept up with has words for all of this.
  @Test(arguments: ["de", "fr", "it", "nl", "pl", "es", "ru", "zh-Hans", "zh-Hant"])
  func theLanguagesWeKeepHaveTheWords(_ locale: String) {
    let strings = StringCatalog.shared.strings(AppLocale(locale)), english = StringCatalog.shared.strings(.english)
    for key in [
      S.memories_next_photo, S.memories_previous_photo, S.memories_not_found, S.memories_not_in_timeline, S.memories_offline_own,
      S.memories_photo_of, S.memories_saved_empty, S.memories_show_saved, S.memories_video_needs_server,
    ] {
      #expect(strings(key) != english(key) && !strings(key).isEmpty, "\(locale): \(english(key))")
    }
  }
}
