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

/// Actions the Flutter app does not have, and selections its recording has no row for (gallery-android/fixtures/native_actions).
struct NativeActionFixtureTests {
  static let suite = Fixtures.suite("native_actions")
  static let functions: Set<String> = ["selection", "spaceCover", "personPicture", "editor"]

  /// The surfaces the recording does not know.
  private static let surfaces: [String: (ActionSurface, SpaceRole?)] = [
    "videos": (.videos, nil), "recently_added": (.recentlyAdded, nil), "recently_taken": (.recentlyTaken, nil),
    "space_unknown_role": (.space, SpaceRole(wire: "curator")), "space_album_unknown_role": (.spaceAlbum, nil),
  ]

  @Test(arguments: suite.cases) func replay(_ c: Fixtures.Case) throws {
    for step in c.steps {
      let input = try #require(Self.suite.filled(step.input) as? [String: Any])
      #expect(try jsonText(Self.run(step.fn, input)) == jsonText(step.expected), "\(step.fn) \(jsonText(step.input))")
    }
  }

  static func run(_ fn: String, _ input: [String: Any]) throws -> Any {
    switch fn {
    case "selection": return try selection(input)
    case "spaceCover":
      // Of a photo the server has: `SpacePageModel.coverOffer`.
      let context = SpaceContext(Capabilities([.sharedSpaces], loaded: true), readOnly: isReadOnly(input), isOnline: isOnline(input))
      return Dictionary(uniqueKeysWithValues: ["owner", "editor", "viewer", "unknown"].map { role in
        (role, input["photo"] as? String == "server" ? text(spaceAccess(.setCover, SpaceRole(wire: role), context)) : "hidden")
      })
    case "personPicture":
      // Of a photo the server has (`PersonModel.pictureItem`), and not over one a link opened (`Features.open`).
      let isTheirs = input["photo"] as? String == "server" && input["opened"] as? String != "link", id = RemoteId(high: 1, low: 1)
      let own = Person(PersonRef(id), name: "Anna"), spaced = Person(PersonRef(id, space: id), name: "Anna")
      let pages: [String: (Person, SpaceRole?)] = [
        "own": (own, nil), "spaceOwner": (spaced, .owner), "spaceEditor": (spaced, .editor), "spaceViewer": (spaced, .viewer), "spaceNotReadYet": (spaced, nil),
      ]
      return pages.mapValues { person, role in
        isTheirs ? text(editAccess(.personPicture, EditFacts(
          person: person, spaceRole: role, isOnline: isOnline(input), isReadOnly: isReadOnly(input), hasSpaces: input["server"] as? String != "stock"
        ))) : "hidden"
      }
    case "editor": return try editor(input)
    default: preconditionFailure("no function \(fn)")
    }
  }

  private static func isOnline(_ input: [String: Any]) -> Bool { input["online"] as? Bool != false }
  private static func isReadOnly(_ input: [String: Any]) -> Bool { input["readOnly"] as? Bool == true }
  private static func text(_ access: AlbumAccess) -> String { "\(access)" }
  private static func text(_ access: EditAccess) -> String {
    switch access {
    case .hidden: "hidden"
    case .disabled(.offline): "offline"
    case .allowed: "allowed"
    }
  }

  private static func selection(_ input: [String: Any]) throws -> [String: Any] {
    let name = input["surface"] as! String, trash = input["trash"] as! Bool
    let (surface, role) = try #require(surfaces[name] ?? SelectionActionFixtureTests.known[name])
    let photos = try (input["selection"] as! [String]).map { try #require(SelectionActionFixtureTests.archetypes[$0]) }
    let got = offeredActions(photos, on: surface, ActionPolicy(
      Policy(role, readOnly: isReadOnly(input)), tagsEnabled: input["tags"] as! Bool, trashEnabled: trash, removableSpaces: input["spaces"] as! Int
    ))
    let pickers: [AddToPicker: String] = [
      .none: "none", .albumsOnly: "albums_only", .albumsAndSpaces: "albums_and_spaces", .albumsAndOtherSpaces: "albums_and_other_spaces",
    ]
    let plan = got.actions.contains(.delete) ? DeletePlan(photos, trashEnabled: trash) : nil
    let delete = plan.map { $0.remote.isEmpty ? "device" : $0.kind == .trash ? "trash" : "forever" }
    return ["offers": got.actions.map(\.rawValue), "delete": delete.map { $0 as Any } ?? NSNull(), "picker": pickers[got.picker]!]
  }

  /// The tools for each of those who look. The server answers for photos of others, where it has the call.
  private static func editor(_ input: [String: Any]) throws -> [String: Any] {
    let has = input["server"] as! [String: Bool]
    let support = EditorSupport(edits: has["transform"]!, trim: has["trim"]!, adjust: has["adjust"]!, asksWhoMayEdit: has["othersPhotos"]!)
    let kinds: [String: (EditorFacts.Kind, Double?)] = [
      "image": (.image, nil), "video": (.video, 12), "shortVideo": (.video, 1.5), "motion": (.motion, nil), "animated": (.animated, nil),
      "panorama": (.unsupported, nil),
    ]
    let (kind, seconds) = try #require(kinds[input["photo"] as! String])
    let answers: [String: Bool?] = ["owner": nil, "spaceOwner": true, "spaceEditor": true, "spaceViewer": false, "partner": false, "notAnswered": nil]
    return answers.reduce(into: [:]) { out, answer in
      let (who, said) = answer
      var facts = EditorFacts(
        kind: kind, isOwner: who == "owner", serverSaysEditable: support.asksWhoMayEdit ? said : nil, durationSeconds: seconds)
      switch input["state"] as? String {
      case "trashed": facts.isTrashed = true
      case "locked": facts.isLocked = true
      case "deviceOnly": facts.isOnServer = false
      case "readOnly": facts.isReadOnly = true
      case let state: precondition(state == nil, "no state \(state!)")
      }
      let tools = editorTools(facts, support)
      out[who] = EditorTool.allCases.filter { tools[$0] == .available }.map(\.rawValue)
    }
  }
}
