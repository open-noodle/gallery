import CoreModel
import Foundation
import Testing

/// Appendix B: what each surface offers for every selection, as the Flutter app's own sheets answered.
struct SelectionActionFixtureTests {
  nonisolated(unsafe) static let file = Fixtures.json("actions/appendix-b.json")
  nonisolated(unsafe) static let rows = file["rows"] as! [[String: Any]]
  /// One row of the recording is a JSON object; its selection and surface name it.
  static let surfaces = Set(rows.map { $0["surface"] as! String }).sorted()

  /// The recording's surface: ours, and the space role it stands for.
  static let known: [String: (ActionSurface, SpaceRole?)] = [
    "photos": (.photos, nil), "favorites": (.favorites, nil), "archive": (.archive, nil), "album_owner": (.ownAlbum, nil),
    "album_not_owner": (.otherAlbum, nil), "space_owner": (.space, .owner), "space_editor": (.space, .editor),
    "space_viewer": (.space, .viewer), "space_album_editor": (.spaceAlbum, .editor), "space_album_viewer": (.spaceAlbum, .viewer),
    "partner": (.partner, nil), "device_album": (.deviceAlbum, nil), "trash": (.trash, nil), "locked": (.locked, nil),
  ]
  static let origins: [String: ActionSurface] = [
    "main": .photos, "person": .person, "place": .place, "map": .map, "search": .search,
  ]

  static let archetypes: [String: ActionPhoto] = {
    let all = file["archetypes"] as! [String: [String: Any]]
    return Dictionary(uniqueKeysWithValues: all.keys.sorted().enumerated().map { at, name in
      let a = all[name]!
        #expect(
          Set(a.keys) == ["storage", "owner", "visibility", "trashed", "favorite", "stacked"], "a field this runner does not read"
        )
      let storage = a["storage"] as! String
      let remote = storage == "local" ? nil : RemoteId(high: 7, low: UInt64(at + 1))
      let device = storage == "remote" ? nil : DeviceKey("device-\(name)")
      let ref = AssetRef(row: RowKey(low: Int64(at + 1)), remote: remote, device: device)!
      return (name, ActionPhoto(
        ref, isOwned: a["owner"] as? String == "me",
        visibility: (a["visibility"] as? String).flatMap(ActionPhoto.Visibility.init) ?? .timeline,
        isTrashed: a["trashed"] as! Bool, isFavorite: a["favorite"] as! Bool, stack: a["stacked"] as! Bool ? "stack-\(name)" : nil
      ))
    })
  }()

  static let letters: [PhotoAction: String] = [
    .share: "S", .shareLink: "L", .download: "D", .delete: "X", .favorite: "F", .archive: "A", .tag: "T", .editDateTime: "E",
    .editLocation: "E", .lock: "K", .stack: "G", .removeDeviceCopy: "C", .upload: "U",
  ]

  @Test func theRecordingIsTheOneThisRunnerKnows() {
    #expect(Self.file["format"] as? Int == 1 && Self.file["suite"] as? String == "actions")
    #expect(Set(Self.file.keys) == ["format", "suite", "source", "notes", "surfaces", "archetypes", "rows"])
    #expect(Self.rows.count == 857)
    #expect(Self.surfaces == Self.known.keys.sorted())
    #expect(Set((Self.file["surfaces"] as! [String: Any]).keys) == Set(Self.known.keys))
    // Every action is offered somewhere and withheld somewhere, or a row proves nothing about it.
    let offers = Self.rows.map { Set($0["offers"] as! [String]) }
    for action in PhotoAction.allCases {
      #expect(offers.contains { $0.contains(action.rawValue) } && offers.contains { !$0.contains(action.rawValue) }, "\(action)")
    }
    #expect(offers.reduce(into: Set()) { $0.formUnion($1) } == Set(PhotoAction.allCases.map(\.rawValue)))
  }

  @Test(arguments: surfaces) func replay(_ name: String) throws {
    let (surface, role) = try #require(Self.known[name])
    let rows = Self.rows.filter { $0["surface"] as! String == name }
    #expect(rows.count >= 46)
    for row in rows {
      #expect(Set(row.keys) == ["surface", "env", "selection", "offers", "letters", "picker"])
      let names = row["selection"] as! [String], env = row["env"] as! [String: Any]
      #expect(Set(env.keys).isSubset(of: ["troubleshoot", "origin", "spaces"]), "\(env)")
      let selection = try names.map { try #require(Self.archetypes[$0]) }
      let from = try env["origin"].map { try #require(Self.origins[$0 as! String]) } ?? surface
      let got = offeredActions(selection, on: from, ActionPolicy(
        Policy(role), tagsEnabled: true, trashEnabled: true, troubleshooting: env["troubleshoot"] as? Bool ?? false,
        removableSpaces: env["spaces"] as? Int ?? 0
      ))
      #expect(got.actions.map(\.rawValue) == row["offers"] as! [String], "\(name) \(names) \(env)")
      #expect(Set(got.actions.compactMap { Self.letters[$0] }).sorted().joined() == row["letters"] as! String)
      // The recording's picker is the one with spaces; a partner's sheet has one for albums only.
      #expect(
        (got.picker == .albumsAndSpaces || got.picker == .albumsAndOtherSpaces) == row["picker"] as! Bool, "\(name) \(names)")
      #expect(
        (got.picker == .albumsAndOtherSpaces) == (surface == .space) && (got.picker == .albumsOnly) == (surface == .partner))
    }
  }
}

/// The viewer's menu: every combination of its inputs.
struct ViewerActionFixtureTests {
  nonisolated(unsafe) static let file = Fixtures.json("actions/viewer-eligibility.json")

  @Test func replayEveryCombination() throws {
    let file = Self.file
    #expect(file["format"] as? Int == 1 && file["suite"] as? String == "viewer-eligibility")
    #expect(Set(file.keys) == ["format", "suite", "source", "notes", "buttons", "alwaysShown", "inputs", "assets", "masks"])
    #expect(file["buttons"] as? [String] == ViewerAction.allCases.map(\.rawValue))
    let masks = file["masks"] as! [Int]
    let inputs = file["inputs"] as! [[String: Any]]
    #expect(inputs.map { $0["name"] as! String } == [
      "asset", "isOwner", "isArchived", "isInLockedView", "isStacked", "album", "advancedTroubleshooting", "isCasting",
      "timelineOrigin", "selectedCount",
    ])
    let values = inputs.map { $0["values"] as! [Any] }
    #expect(masks.count == values.reduce(1) { $0 * $1.count } && masks.count == 17_920)

    var wrong = 0, always = Set(ViewerAction.allCases), ever: Set<ViewerAction> = []
    for (at, mask) in masks.enumerated() {
      var rest = at
      var digits: [Any] = []
      for list in values.reversed() {
        digits.append(list[rest % list.count])
        rest /= list.count
      }
      let context = try Self.context(digits.reversed())
      let shown = context.offered
      always.formIntersection(shown)
      ever.formUnion(shown)
      let got = shown.reduce(0) { $0 | 1 << ViewerAction.allCases.firstIndex(of: $1)! }
      if got != mask {
        wrong += 1
        if wrong < 4 { Issue.record("\(context) gives \(got ^ mask) differently") }
      }
    }
    #expect(wrong == 0)
    #expect(Set(always.map(\.rawValue)) == Set(file["alwaysShown"] as! [String]))
    #expect(ever.count == ViewerAction.allCases.count)
  }

  static func context(_ v: [Any]) throws -> ViewerActionContext {
    let photos: [String: ViewerActionContext.Photo] = [
      "remote_only": .remoteOnly, "remote_with_device_copy": .remoteWithDeviceCopy,
      "device_with_server_copy": .deviceWithServerCopy, "device_only": .deviceOnly,
    ]
    let albums: [String: ViewerActionContext.Album?] = [
      "none": nil, "plain": .init(isShared: false, isActivityEnabled: false),
      "shared_without_activity": .init(isShared: true, isActivityEnabled: false),
      "activity_not_shared": .init(isShared: false, isActivityEnabled: true),
      "shared_with_activity": .init(isShared: true, isActivityEnabled: true),
    ]
    let origins: [String: ViewerActionContext.Origin] = [
      "main": .main, "deepLink": .deepLink, "trash": .trash, "lockedFolder": .locked, "archive": .archive,
      "localAlbum": .deviceAlbum, "remoteAlbum": .other,
    ]
    var c = ViewerActionContext(try #require(photos[v[0] as! String]))
    c.isOwner = v[1] as! Bool
    c.isArchived = v[2] as! Bool
    c.isInLockedView = v[3] as! Bool
    c.isStacked = v[4] as! Bool
    c.album = try #require(albums[v[5] as! String])
    c.troubleshooting = v[6] as! Bool
    c.isCasting = v[7] as! Bool
    c.origin = try #require(origins[v[8] as! String])
    c.selectedCount = v[9] as! Int
    return c
  }
}

/// iOS cases the shared recording has no rows for (gallery-ios/fixtures/actions.json): 16.9 and 16.10, and what a deliberate
/// breakage showed the shared rows do not decide.
struct IOSActionFixtureTests {
  nonisolated(unsafe) static let file = Fixtures.json("actions.json", in: Fixtures.iosRoot)

  @Test func replay() throws {
    #expect(Set(Self.file.keys) == ["format", "suite", "notes", "cases"])
    let cases = Self.file["cases"] as! [[String: Any]]
    #expect(cases.count == 41)
    for c in cases {
      #expect(Set(c.keys) == ["id", "surface", "role", "env", "selection", "offers", "delete", "picker"], "\(c["id"]!)")
      let id = c["id"] as! String, env = c["env"] as! [String: Any]
      let surface = try #require(ActionSurface.allCases.first { "\($0)" == c["surface"] as! String })
      let selection = try (c["selection"] as! [String]).map { try #require(SelectionActionFixtureTests.archetypes[$0]) }
      #expect(Set(env.keys) == ["trash", "tags", "spaces", "readOnly"])
      let trash = env["trash"] as! Bool
      let policy = Policy((c["role"] as? String).flatMap { SpaceRole(wire: $0) }, readOnly: env["readOnly"] as! Bool)
      let got = offeredActions(selection, on: surface, ActionPolicy(
        policy, tagsEnabled: env["tags"] as! Bool, trashEnabled: trash, removableSpaces: env["spaces"] as! Int
      ))
      #expect(got.actions.map(\.rawValue) == c["offers"] as! [String], "\(id)")
      #expect("\(got.picker)" == c["picker"] as! String, "\(id)")
      let kind = DeletePlan(selection, trashEnabled: trash).map { "\($0.kind)" }
      #expect(kind == c["delete"] as? String, "\(id)")
    }
  }

  @Test func theTrashEntryNeedsATrash() {
    #expect(showsTrash(Capabilities([.trash], loaded: true)))
    #expect(!showsTrash(Capabilities(Set(Capability.allCases).subtracting([.trash]), loaded: true)))
    #expect(!showsTrash(.unknown))
  }
}
