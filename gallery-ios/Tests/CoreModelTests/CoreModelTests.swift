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

  static let routes: [(String, Route?)] = [
    ("memory", .memory()), ("memory?id=\(text)", .memory(id)), ("memory?id=", nil), ("memory?id=abc", nil),
    ("asset?id=\(text)", .asset(id)), ("asset?id=\(text.uppercased())", .asset(id)), ("asset/?id=\(text)", .asset(id)),
    ("ASSET?id=\(text)", .asset(id)), ("asset?x=1&id=\(text)", .asset(id)), ("asset", nil), ("asset?id=", nil),
    ("asset?id=abc", nil), ("asset?id=abc&id=\(text)", .asset(id)), ("asset/\(text)", nil),
    ("album?id=\(text)", .album(id)), ("album", nil), ("space?id=\(text)", .space(id)), ("space?id=1", nil),
    ("people?id=\(text)", .person(id)), ("people", nil), ("activity?albumId=\(text)", .albumActivity(id)),
    ("activity?id=\(text)", nil), ("", nil), ("settings", nil), ("oauth-callback?code=1", nil),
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

  @Test func whoMayEditAndManageASpace() {
    let table: [(SpaceRole?, Bool, Bool)] = [(nil, false, false), (.viewer, false, false), (.editor, true, false), (.owner, true, true)]
    #expect(table.count == SpaceRole.allCases.count + 1)
    for (role, edit, manage) in table {
      #expect(Policy(role).canEditSpace == edit && Policy(role).canManageSpace == manage)
      #expect(!Policy(role, readOnly: true).canEditSpace && !Policy(role, readOnly: true).canManageSpace)
    }
    #expect(Policy(nil) == .denied)
  }
}
