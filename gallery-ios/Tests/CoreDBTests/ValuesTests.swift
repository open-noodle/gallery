import CoreModel
import Foundation
import Testing
@testable import CoreDB

struct ValuesTests {
  @Test func anIdIsItsSixteenBytesInTheOrderOfItsText() {
    let id = RemoteId("00112233-4455-6677-8899-aabbccddeeff")!
    #expect(id.bytes == Data((0..<16).map { UInt8($0 * 0x11) }))
    #expect(RemoteId(bytes: id.bytes) == id)
    #expect(RemoteId(bytes: Data(count: 15)) == nil)
    #expect(RemoteId(bytes: Data(count: 17)) == nil)
  }

  @Test func everyKindOfValueSurvivesTheDatabase() async throws {
    try await world { w in
      let blob = Data([0, 1, 255])
      let id = RemoteId("ffeeddcc-bbaa-9988-7766-554433221100")!
      try await w.db.read { sql in
        let out = try sql.single(
          "SELECT ?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9", Int64.min, 1.5, "naïve\u{0}🙂", blob, id, true, nil, "", Data()
        ) { row in
          #expect(row.long(0) == .min && row.real(1) == 1.5 && row.text(2) == "naïve\u{0}🙂" && row.blob(3) == blob && row.id(4) == id)
          #expect(row.bool(5) && row.longOrNil(6) == nil && row.textOrNil(6) == nil && row.blobOrNil(6) == nil && row.idOrNil(6) == nil)
          #expect(row.realOrNil(6) == nil)
          // Empty is not NULL.
          #expect(row.textOrNil(7) == "" && row.blobOrNil(8) == Data())
          #expect(row.idOrNil(3) == nil)
          return true
        }
        #expect(out == true)
        #expect(try sql.single("SELECT 1 WHERE 0") { $0.long(0) } == nil)
      }
    }
  }

  @Test func timesOutsideTheYears1To9999AreClampedAsInTheFlutterApp() {
    #expect(clampTime(.min) == -62_135_596_800_000)
    #expect(clampTime(.max) == millis("9999-12-31T00:00:00Z"))
    #expect(clampTime(millis("9999-12-31T18:00:00Z")) == millis("9999-12-31T00:00:00Z"))
    #expect(clampTime(millis("2024-02-29T12:34:56.789Z")) == millis("2024-02-29T12:34:56.789Z"))
  }

  @Test func theDayOfAWallClockDoesNotDependOnAnyZone() {
    #expect(wallDay(millis("2024-02-29T23:59:59.999Z")) == Int64(day("2024-02-29")))
    #expect(wallDay(0) == 0 && wallDay(-1) == -1 && wallDay(-86_400_000) == -1 && wallDay(-86_400_001) == -2)
    #expect(wallDay(.max) == Int64(day("9999-12-31")))
  }

  /// Foundation's calendar is Julian before 1582, Dart's and SQLite's is not.
  @Test func aDayIsWrittenAsDartWritesItInAllYears() async throws {
    let days: [Int64] = [-719_162, -141_428, -141_427, -25_509, -1, 0, 19_782, 2_932_896]
    let expected = ["0001-01-01", "1582-10-14", "1582-10-15", "1900-02-28", "1969-12-31", "1970-01-01", "2024-02-29", "9999-12-31"]
    #expect(days.map(dayText) == expected)
    try await world { w in
      let sqlite = try await w.db.read { sql in try days.map { try sql.single("SELECT date(?1 * 86400, 'unixepoch')", $0) { $0.text(0) } } }
      #expect(sqlite == expected)
    }
  }

  @Test func theDayOfAnInstantIsTheLocalOneAlsoAcrossAChangeOfTheClocks() {
    let berlin = TimeZone(identifier: "Europe/Berlin")!
    #expect(localDay(millis("2024-01-01T23:00:00Z"), berlin) == Int64(day("2024-01-02")))
    #expect(localDay(millis("2024-01-01T22:59:59.999Z"), berlin) == Int64(day("2024-01-01")))
    #expect(localDay(millis("2024-07-01T22:00:00Z"), berlin) == Int64(day("2024-07-02")))
    #expect(localDay(millis("2024-07-01T21:59:59Z"), berlin) == Int64(day("2024-07-01")))
    #expect(localDay(-1, TimeZone(identifier: "America/New_York")!) == -1)
    // Whatever a day it is, it fits a tile.
    for instant in [Int64.min, .max] { #expect(abs(localDay(instant, berlin)) < 1 << 23) }
  }

  /// The reference values are thumbHashToAverageRGBA of the reference JavaScript implementation.
  @Test func theColorIsTheAverageTheThumbhashCarries() {
    #expect(thumbhashColor(Data(base64Encoded: "1QcSHQRnh493V4dIh4eXh1h4kJUI")) == 0xFF56_5258)
    #expect(thumbhashColor(nil) == 0)
    #expect(thumbhashColor(Data(count: 4)) == 0)
    // Black is a color.
    #expect(thumbhashColor(Data(count: 25)) >> 24 == 0xFF)
  }

  @Test func rowSetsHoldWhatWasPutIn() {
    var set = RowSet()
    let rows: [Int64] = [0, 1, 63, 64, 65, 262_143, 262_144, 5_000_000]
    for row in rows { set.insert(row) }
    set.insert(-1)
    for row in rows { #expect(set.contains(row)) }
    for row in [Int64(-1), 2, 62, 66, 262_145, 5_000_001, 1 << 40] { #expect(!set.contains(row)) }
  }
}
