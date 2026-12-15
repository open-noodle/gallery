import CoreModel
@testable import CoreSync
import Foundation
import Testing

/// Android 4.4, rule 3: every type that can come has a reader, and every reader takes what servers older and newer than it send.
struct SyncEntityTests {
  static let schemas = Repo.json("open-api/immich-openapi-specs.json")["components"]?["schemas"] ?? .null
  static let control: Set<SyncEntity> = [.SyncAckV1, .SyncResetV1, .SyncCompleteV1]

  /// Asked only of servers before Immich 3 (and 2.6 for faces), which Immich 4 no longer lists (`requestTypes`).
  static let ofOlderServers: Set<String> = ["AssetsV1", "PartnerAssetsV1", "AlbumsV1", "AlbumAssetsV1", "AssetFacesV1"]

  private func list(_ name: String) -> Set<String> { Set(Self.schemas[name]?["enum"]?.items.compactMap(\.string) ?? []) }

  @Test func everyEntityTypeOfTheServerIsOneOfOurs() {
    #expect(list("SyncEntityType") == Set(SyncEntity.allCases.map(\.rawValue)))
  }

  @Test func everyRequestTypeOfTheServerIsOneOfOurs() {
    #expect(list("SyncRequestType") == Set(SyncRequest.allCases.map(\.rawValue)).subtracting(Self.ofOlderServers))
  }

  @Test func everyEntityTypeComesWithSomeRequestAndEveryRequestBringsWhatItIsNamedAfter() {
    #expect(Set(SyncEntity.allCases).subtracting(Self.control) == Set(SyncRequest.allCases.flatMap(\.brings)))
    for request in SyncRequest.allCases {
      // AssetsV2 brings AssetV2: one letter less, the same version.
      let name = request.rawValue
      #expect(request.brings.contains { $0.rawValue.hasSuffix(name.suffix(2)) || $0.rawValue.hasPrefix(name.dropLast(3)) }, "\(name)")
    }
  }

  /// Nothing a request may bring is without a reader and a place: the readers compile only with all of them, and each has a line
  /// in the recordings (`SyncHeldTests`).
  @Test func everyTypeThatCanBeAskedForBringsOnlyTypesOfOurs() {
    for declared in [Set(SyncRequest.allCases.map(\.rawValue)), []] {
      for version in [(2, 5), (3, 4), (5, 2), (5, 12), (6, 0)] {
        let facts = SyncServerFacts(major: version.0, minor: version.1, patch: 0, featureLevel: 3, declared: declared)
        for type in requestTypes(facts) { #expect(!type.brings.isEmpty, "\(type)") }
      }
    }
  }

  /// Which the Flutter app leaves alone, with their DTOs as the server's `SyncItem` has them (gallery 1379,
  /// specs/2026-12-04-space-people-sync-design.md).
  static let nativeOnly: [SyncEntity: String] = [
    .SharedSpacePersonV1: "SyncSharedSpacePersonV1", .SharedSpacePersonBackfillV1: "SyncSharedSpacePersonV1",
    .SharedSpacePersonDeleteV1: "SyncSharedSpacePersonDeleteV1",
    .SharedSpaceAssetFaceCreateV1: "SyncAssetFaceV3", .SharedSpaceAssetFaceUpdateV1: "SyncAssetFaceV3",
    .SharedSpaceAssetFaceBackfillV1: "SyncAssetFaceV3",
    .SharedSpacePersonFaceV1: "SyncSharedSpacePersonFaceV1", .SharedSpacePersonFaceBackfillV1: "SyncSharedSpacePersonFaceV1",
    .SharedSpacePersonFaceDeleteV1: "SyncSharedSpacePersonFaceDeleteV1",
    .SharedSpacePersonAliasV1: "SyncSharedSpacePersonAliasV1", .SharedSpacePersonAliasDeleteV1: "SyncSharedSpacePersonAliasDeleteV1",
    .FaceIdentityFavoriteV1: "SyncFaceIdentityFavoriteV1", .FaceIdentityFavoriteDeleteV1: "SyncFaceIdentityFavoriteV1",
    .PersonIdentityV1: "SyncPersonIdentityV1", .PersonIdentityDeleteV1: "SyncPersonIdentityV1",
  ]

  /// The DTO of every type, as the Flutter app maps them, and those it leaves alone.
  static let dtos: [SyncEntity: String] = flutter.merging(nativeOnly) { flutter, _ in flutter }

  static let flutter: [SyncEntity: String] = {
    var found: [SyncEntity: String] = [:]
    for file in ["sync_api.repository.dart", "gallery_sync_stream.repository.dart"] {
      let url = Repo.root.appendingPathComponent("mobile/lib/infrastructure/repositories/\(file)")
      let text = (try? String(contentsOf: url, encoding: .utf8)) ?? ""
      for match in text.matches(of: /SyncEntityType\.(\w+): (Sync\w+)\.fromJson/) {
        let name = match.output.1.prefix(1).uppercased() + match.output.1.dropFirst()
        if let entity = SyncEntity(rawValue: name) { found[entity] = String(match.output.2) }
      }
    }
    return found
  }()

  @Test func everyTypeHasADtoInTheFlutterAppOrIsNativeOnly() {
    let all = Set(SyncEntity.allCases).subtracting(Self.control)
    #expect(Set(Self.flutter.keys) == all.subtracting(Self.nativeOnly.keys))
    #expect(Set(Self.dtos.keys) == all)
    for dto in Set(Self.nativeOnly.values) { #expect(!Self.properties(dto).isEmpty, "\(dto) is in the server's spec") }
  }

  private static func properties(_ dto: String) -> [String: J] { schemas[dto]?["properties"]?.fields ?? [:] }
  private static func required(_ dto: String) -> Set<String> { Set(schemas[dto]?["required"]?.items.compactMap(\.string) ?? []) }
  /// OpenAPI 3.0's `nullable: true`, or 3.1's `type: [T, "null"]` and `anyOf: [S, {type: "null"}]`.
  private static func nullable(_ dto: String) -> Set<String> {
    Set(properties(dto).filter { _, schema in
      schema["nullable"] == true || schema["type"]?.items.contains("null") == true
        || schema["anyOf"]?.items.contains { $0["type"] == "null" } == true
    }.keys)
  }

  /// Stored by neither app (fixtures/sync/README.md), each with what would miss it.
  private static let dropped: [String: Set<String>] = [
    "SyncAuthUserV1": ["deletedAt", "oauthId", "storageLabel"], "SyncAuthUserV2": ["deletedAt", "oauthId", "storageLabel"],
    "SyncUserV1": ["deletedAt"], "SyncAssetExifV1": ["modifyDate", "fps", "profileDescription"],
    "SyncSharedSpaceLibraryV1": ["updatedAt"], "SyncMemoryV2": ["updatedAt"], "SyncAssetOcrDeleteV1": ["id", "deletedAt"],
    // A person's id is theirs alone; the space is said so that a client may find them without it.
    "SyncSharedSpacePersonDeleteV1": ["spaceId"],
  ]

  private static func object(_ json: J) -> JSONObject { JSONObject(parsing: json.json) ?? .empty }

  @Test func everyFieldTheServerSendsIsReadOrIsListedAsDropped() throws {
    for (entity, dto) in Self.dtos {
      var asked: Set<String> = []
      _ = try entity.read(Payload(Self.object(.object(Self.sample(dto)))) { asked.insert($0) })
      let dropped = Self.dropped[dto] ?? []
      #expect(Set(Self.properties(dto).keys).subtracting(dropped).subtracting(asked).isEmpty, "\(entity) leaves out")
      #expect(dropped.isDisjoint(with: asked), "\(entity) reads after all")
    }
  }

  private static let ids: Set<String> = [
    "id", "assetId", "albumId", "userId", "spaceId", "personId", "memoryId", "stackId", "libraryId", "folderId", "editId",
    "assetFaceId", "ownerId", "sharedById", "sharedWithId", "createdById", "primaryAssetId", "identityId",
  ]

  /// A value for every field, valid for its schema. A pending reset names the one type that may be reset so far.
  static func sample(_ dto: String) -> [String: J] {
    if dto == "SyncPendingResetV1" { return ["type": "AssetOcrV1"] }
    return Dictionary(uniqueKeysWithValues: properties(dto).map { ($0, sample($0, $1)) })
  }

  private static func sample(_ name: String, _ schema: J) -> J {
    let ref = schema["$ref"] ?? schema["allOf"]?.items.first?["$ref"] ?? schema["anyOf"]?.items.first?["$ref"]
    if let named = ref?.string?.split(separator: "/").last, let value = schemas[String(named)]?["enum"]?.items.first { return value }
    // OpenAPI 3.1 names a nullable type as `[T, "null"]`.
    let type = schema["type"]?.items.first { $0 != "null" } ?? schema["type"]
    switch type {
    case "boolean": return true
    case "integer", "number": return 7
    case "object": return ["iCloudId": "x"]
    default:
      if schema["format"] == "date-time" { return "2026-01-02T03:04:05.006Z" }
      if name == "id" || name.hasSuffix("Id") { return id(name) }
      return name == "key" ? "mobile-app" : "text"
    }
  }

  /// Everything a field may become that is not what this version expects.
  private static let surprises: [J] = [
    nil, "a value of a later version", 3, -1, 1e300, -1e300, 0.5, true, [], [:], "", "99999999999999999999", "nan", "1e999",
  ]

  @Test func aFieldThatIsMissingOrStrangeStopsNothingUnlessItIsTheId() async throws {
    let folder = Folder()
    let rig = try await Rig(folder.url, "http://localhost:1/api")
    let viewer = Viewer(id: rig.session.account.userId, now: 0, zone: .gmt)
    var changes: [Change] = []
    for (entity, dto) in Self.dtos {
      let sample = Self.sample(dto)
      for name in sample.keys {
        for value in [J?.none] + Self.surprises.map(Optional.some) {
          var data = sample
          data[name] = value
          do {
            changes.append(try entity.read(Payload(Self.object(.object(data)))))
          } catch {
            // A reset says which type it resets as its key: one that is not known cannot be done (`pendingReset`).
            let isKey = Self.ids.contains(name) || (entity == .SyncPendingResetV1 && name == "type")
            #expect(isKey && error is Undecodable, "\(entity) without its \(name) (\(String(describing: value)))")
          }
        }
      }
    }
    #expect(changes.count > 4_000, "\(changes.count) variants")
    // One by one, and each has to be something the database takes.
    for change in changes { try await rig.db.write { try $0.write([change], viewer) } }
    await rig.close()
  }

  @Test func aLineWithoutItsIdIsUnreadable() {
    for (entity, dto) in Self.dtos {
      for name in Self.required(dto) where Self.ids.contains(name) && Self.dropped[dto]?.contains(name) != true && !Self.nullable(dto).contains(name) {
        // An album whose owner is not named here has one among its users.
        if entity == .AlbumV1, name == "ownerId" { continue }
        var data = Self.sample(dto)
        data[name] = nil
        #expect(throws: Undecodable.self, "\(entity) without \(name)") { try entity.read(Payload(Self.object(.object(data)))) }
      }
    }
  }

  @Test func aNewerServersFieldsAreIgnored() throws {
    for (entity, dto) in Self.dtos {
      var data = Self.sample(dto)
      data["invented"] = [:]
      _ = try entity.read(Payload(Self.object(.object(data))))
    }
  }

  // MARK: Times

  @Test func timesInEveryFormServersHaveSent() {
    let expected: [(String, Int64?)] = [
      ("2026-03-14T23:30:15.482Z", 1_773_531_015_482), ("1970-01-01T00:00:00.000Z", 0), ("1969-12-31T23:59:59.999Z", -1),
      ("2024-02-29T12:00:00.000Z", 1_709_208_000_000), ("2024-02-30T12:00:00.000Z", nil), ("2023-02-29T12:00:00.000Z", nil),
      ("1900-02-29", nil), ("2000-02-29", 951_782_400_000), ("2026-03-14T23:30:15Z", 1_773_531_015_000),
      ("2026-03-14T23:30:15.4Z", 1_773_531_015_400), ("2026-03-14T23:30:15.482123Z", 1_773_531_015_482),
      ("2026-03-15T01:30:15.482+02:00", 1_773_531_015_482), ("2026-03-14T18:00:15.482-05:30", 1_773_531_015_482),
      ("2026-03-14T23:30:15.482", 1_773_531_015_482), ("1990-05-06", 641_952_000_000),
      ("-004712-03-04T00:00:00.000Z", epochDay(-4712, 3, 4) * 86_400_000), ("+012345-01-01T00:00:00.000Z", epochDay(12_345, 1, 1) * 86_400_000),
      ("0000-01-01", epochDay(0, 1, 1) * 86_400_000), ("yesterday", nil), ("", nil), ("2026", nil), ("2026-13-01", nil),
      ("2026-00-01", nil), ("2026-01-00", nil), ("2026-01-01T24:00:00Z", nil), ("2026-01-01T12:60:00Z", nil), ("2026-01-01T", nil),
      ("2026-01-01T12:00:00.Z", nil), ("2026-01-01T12:00:00Zx", nil), ("2026-01-01 12:00", nil), ("+999999999-01-01", nil), ("2026-01-01T12:00:00+25:00", nil),
    ]
    for (text, millis) in expected { #expect(parseTime(text) == millis, "\(text)") }
  }

  /// Foundation's own calendar agrees from 1583 on; before, only the count of days can be checked.
  @Test func theCalendarIsGregorianForEveryDay() throws {
    var calendar = Calendar(identifier: .gregorian)
    calendar.timeZone = .gmt
    for year in stride(from: 1583, to: 2400, by: 1) {
      for month in 1...12 {
        for day in [1, 2, 15, 28] {
          let date = try #require(calendar.date(from: DateComponents(year: year, month: month, day: day)))
          #expect(epochDay(Int64(year), Int64(month), Int64(day)) * 86_400 == Int64(date.timeIntervalSince1970))
        }
      }
    }
    // No day is left out at the change of 1582, and every year has its length.
    #expect(epochDay(1582, 10, 15) - epochDay(1582, 10, 4) == 11)
    for year in Int64(-5000)...3000 {
      let isLeap = year % 4 == 0 && (year % 100 != 0 || year % 400 == 0)
      #expect(epochDay(year + 1, 1, 1) - epochDay(year, 1, 1) == (isLeap ? 366 : 365), "\(year)")
    }
  }

  @Test func durationsOfTheFirstAssetPayload() {
    let expected: [(String, Int64?)] = [
      ("0:00:12.345000", 12_345), ("00:00:00.000", 0), ("1:02:03", 3_723_000), ("25:00:00.5", 90_000_500), ("12", nil), ("a:b:c", nil),
      ("", nil), ("9223372036854775807:0:0", nil), ("0:0:nan", nil),
    ]
    for (text, millis) in expected { #expect(parseDuration(text) == millis, "\(text)") }
  }
}
