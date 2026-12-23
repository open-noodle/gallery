import Foundation
import Testing
@testable import CoreModel

private let text = "0a1b2c3d-4e5f-6071-8293-a4b5c6d7e8f9"

struct IdsTests {
  @Test func idsRoundTrip() throws {
    for t in [text, "00000000-0000-0000-0000-000000000000", "ffffffff-ffff-ffff-ffff-ffffffffffff", "00000000-0000-0001-0000-00000000000f"] {
      #expect(try #require(RemoteId(t)).description == t)
    }
    #expect(RemoteId(text.uppercased()) == RemoteId(text))
    let id = try #require(RemoteId(text))
    #expect(id.high == 0x0a1b_2c3d_4e5f_6071 && id.low == 0x8293_a4b5_c6d7_e8f9)
    #expect(try JSONDecoder().decode([RemoteId].self, from: JSONEncoder().encode([id])) == [id])
  }

  @Test(arguments: [
    "", "1", "1-2-3-4-5", "0a1b2c3d4e5f60718293a4b5c6d7e8f9", "0a1b2c3d-4e5f-6071-8293-a4b5c6d7e8fg",
    "{0a1b2c3d-4e5f-6071-8293-a4b5c6d7e8f9}", " 0a1b2c3d-4e5f-6071-8293-a4b5c6d7e8f9",
  ])
  func anythingElseIsNoId(_ wrong: String) {
    #expect(RemoteId(wrong) == nil)
    #expect(throws: (any Error).self) { try JSONDecoder().decode([RemoteId].self, from: JSONEncoder().encode([wrong])) }
  }

  @Test func aRefIsItsRow() throws {
    let a = try #require(RemoteId(text)), b = RemoteId(high: 1, low: 2)
    let row = RowKey(low: 7)
    let device = try #require(AssetRef(row: row, device: DeviceKey("x/L0/001")))
    let merged = try #require(device.uploaded(as: a))
    #expect(device == merged && merged.isMerged && !device.isMerged)
    #expect(Set([device, merged]).count == 1)
    #expect(merged.uploaded(as: a) == merged)
    #expect(merged.uploaded(as: b) == nil)
    #expect(AssetRef(row: row) == nil)
    #expect(AssetRef(row: RowKey(low: 8), remote: a) != merged)
    let back = try JSONDecoder().decode(AssetRef.self, from: JSONEncoder().encode(merged))
    #expect(back == merged && back.remote == a && back.device == merged.device)
    #expect(throws: (any Error).self) {
      try JSONDecoder().decode(AssetRef.self, from: Data(#"{"row":{"high":0,"low":1}}"#.utf8))
    }
  }
}

struct DeepLinkTests {
  static let id = RemoteId(text)!
  static let other = "11111111-2222-3333-4444-555555555555"
  static let otherId = RemoteId(other)!

  static let routes: [(String, Route?)] = [
    ("memory", .memory()), ("memory?id=\(text)", .memory(id)), ("memory?id=", nil), ("memory?id=abc", nil),
    ("asset?id=\(text)", .asset(id)), ("asset?id=\(text.uppercased())", .asset(id)), ("asset/?id=\(text)", .asset(id)),
    ("ASSET?id=\(text)", .asset(id)), ("asset?x=1&id=\(text)", .asset(id)), ("asset", nil), ("asset?id=", nil),
    ("asset?id=abc", nil), ("asset?id=abc&id=\(text)", .asset(id)), ("asset/\(text)", nil),
    ("album?id=\(text)", .album(id)), ("album", nil), ("space?id=\(text)", .space(id)), ("space?id=1", nil),
    ("people?id=\(text)", .person(id)), ("people?id=abc", nil), ("people?id=", nil), ("activity?albumId=\(text)", .albumActivity(id)),
    ("activity?id=\(text)", nil), ("", nil), ("settings", nil), ("oauth-callback?code=1", nil),
    // The widgets' links (`specs/2026-12-15-native-widgets-design.md`, "Deep links").
    ("backup", .backup), ("cleanup", .cleanup), ("search", .search), ("spaces", .spaces), ("BACKUP?x=1", .backup),
    // The Backup widget's and control's Back up now.
    ("backup?now=1", .backUpNow), ("backup?now=0", .backup),
    // The Cleanup widget's rows: Cleanup on that queue; one this build does not have opens Cleanup.
    ("cleanup?queue=blurry", .cleanupQueue(.blurry)), ("cleanup?queue=space_hogs", .cleanupQueue(.spaceHogs)),
    ("cleanup?queue=duplicates", .cleanupQueue(.duplicates)), ("cleanup?queue=rewind", .cleanup), ("cleanup?queue=later", .cleanup),
    ("cleanup?queue=", .cleanup),
    // The Birthdays widget's background: the People page.
    ("people", .people()),
    ("people?id=\(text)&space=\(other)", .spacePerson(id, space: otherId)), ("people?space=\(other)", nil),
    ("people?id=\(text)&space=bad", nil),
    ("asset?id=\(text)&in=album:\(other)", .asset(id, within: .album(otherId))),
    ("asset?id=\(text)&in=space:\(other)", .asset(id, within: .space(otherId))),
    ("asset?id=\(text)&in=person:\(other)", .asset(id, within: .person(otherId))),
    ("asset?id=\(text)&in=space-person:\(other):\(text)", .asset(id, within: .spacePerson(space: otherId, person: id))),
    // What it is in is not known to this build: the photo alone, as before.
    ("asset?id=\(text)&in=place:Paris", .asset(id)), ("asset?id=\(text)&in=album:bad", .asset(id)), ("asset?id=\(text)&in=", .asset(id)),
    ("asset?in=album:\(other)", nil),
  ]

  @Test(arguments: ["immich", "noodle-gallery", "IMMICH", "noodle-gallery-preview"])
  func everyLinkOpensTheSameThingOrAsksForASessionFirst(_ scheme: String) {
    for (link, route) in Self.routes {
      let uri = "\(scheme)://\(link)"
      let open: DeepLink = route.map { .open($0) } ?? .unsupported
      let asks: DeepLink = route.map { .needsSession($0) } ?? .unsupported
      #expect(DeepLinkParser.parse(uri, signedIn: true) == open, "\(uri)")
      #expect(DeepLinkParser.parse(uri, signedIn: false) == asks, "\(uri)")
    }
  }

  @Test(arguments: [
    "https://asset?id=\(text)", "app.immich:///oauth-callback", "content://asset?id=\(text)", "immich:asset?id=\(text)",
    "immich:///asset?id=\(text)", "immich://asset?id=\(text)|", "immich://%zz", "not a link", "",
  ])
  func otherSchemesAndBrokenLinksAreUnsupported(_ link: String) {
    #expect(DeepLinkParser.parse(link, signedIn: true) == .unsupported)
  }

  @Test func aRouteSurvivesBeingSaved() throws {
    for route in Self.routes.compactMap(\.1) + [.connect, .asset(Self.id, album: Self.id), .headerSettings(origin: "https://a:1")] {
      #expect(try JSONDecoder().decode(Route.self, from: JSONEncoder().encode(route)) == route)
    }
  }

  /// A photo's route saved before it could be within a collection reads as it was.
  @Test func aPhotoSavedByAnEarlierVersionStillReads() throws {
    let saved = #"{"asset":{"_0":"\#(text)","album":"\#(Self.other)"}}"#
    #expect(try JSONDecoder().decode(Route.self, from: Data(saved.utf8)) == .asset(Self.id, album: Self.otherId))
  }

  @Test func aCollectionIsNamedByItsWidgetIdentity() {
    let all: [PhotoCollection] = [.album(Self.id), .space(Self.id), .person(Self.id), .spacePerson(space: Self.otherId, person: Self.id)]
    for one in all { #expect(PhotoCollection(identity: one.identity) == one) }
    #expect(all.map(\.identity) == ["album:\(text)", "space:\(text)", "person:\(text)", "space-person:\(Self.other):\(text)"])
    for unknown in ["all", "album:", "album:x", "place:Paris", "space-person:\(text)", "Album:\(text)", ""] {
      #expect(PhotoCollection(identity: unknown) == nil, "\(unknown)")
    }
  }
}

struct PolicyTests {
  @Test func aCapabilityNobodyDeclaredIsAbsent() {
    for c in Capability.allCases { #expect(!Capabilities.unknown.contains(c)) }
    let some = Capabilities([.trash], loaded: true)
    #expect(Capability.allCases.filter { some.contains($0) } == [.trash])
    #expect(!Capabilities.unknown.loaded && Capabilities(loaded: true).loaded)
  }

  @Test func rolesFromTheWireAndNoneForANewerServer() {
    #expect(["viewer", "editor", "owner"].map { SpaceRole(wire: $0) } == [.viewer, .editor, .owner])
    for unknown in [nil, "", "Owner", "moderator"] { #expect(SpaceRole(wire: unknown) == nil) }
  }

  @Test func whoMayEditASpace() {
    let table: [(SpaceRole?, Bool)] = [(nil, false), (.viewer, false), (.editor, true), (.owner, true)]
    #expect(table.count == SpaceRole.allCases.count + 1)
    for (role, edit) in table {
      #expect(Policy(role).canEditSpace == edit)
      #expect(!Policy(role, readOnly: true).canEditSpace)
    }
    #expect(Policy(nil) == .denied)
  }
}
