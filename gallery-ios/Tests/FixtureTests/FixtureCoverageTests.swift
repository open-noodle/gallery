import Foundation
import Testing

/// Every fixture is run by a Swift test, waits for a named slice or is declined with a reason. A new file, case, function
/// or tag fails here until someone decides which.
struct FixtureCoverageTests {
  /// Run here, all their cases: the functions and tags the runners know.
  struct Runner {
    let file: String
    let test: String
    let functions: Set<String>
    let tags: Set<String>
  }

  static let runners = [
    Runner(
      file: "collection_sort/collection_sort.json", test: "CollectionSortFixtureTests",
      functions: [
        "filterAndSortSpaceAlbums", "filterAndSortSpaces", "spaceAlbumSortMode", "spaceSortMode", "spaceAlbumSortModes",
      ], tags: []
    ),
    Runner(
      file: "editor/editor.json", test: "EditorFixtureTests",
      functions: ["adjustPixels", "look", "autoAdjust", "tones", "straightenZoom", "findStraighten", "guide"], tags: ["fork"]
    ),
    Runner(
      file: "portrait/portrait.json", test: "PortraitFixtureTests",
      functions: ["drawPortrait", "findAim", "depthAt", "unstraightened", "aperture"], tags: ["fork"]
    ),
    Runner(
      file: "markup/markup.json", test: "MarkupFixtureTests",
      functions: ["toFrame", "toPhoto", "photoMatrix", "unitOf", "cornersFor", "boxOf", "markAt", "neaten", "loupeOf", "magnify"],
      tags: ["fork"]
    ),
    Runner(
      file: "lenses/lenses.json", test: "LensesFixtureTests", functions: ["boxOf", "belowOf", "bendsOf", "markAt", "chance", "bend"], tags: ["fork"]
    ),
    Runner(file: "stickers/stickers.json", test: "StickersFixtureTests", functions: ["isSticker", "withTone"], tags: ["fork"]),
    Runner(file: "edit_place/edit_place.json", test: "EditPlaceFixtureTests", functions: ["editPlace"], tags: ["fork"]),
    Runner(file: "edit_steps/edit_steps.json", test: "EditStepsFixtureTests", functions: ["editStep"], tags: ["fork"]),
    Runner(
      file: "collage/collage.json", test: "CollageFixtureTests",
      functions: ["getFrames", "getLines", "titleBox", "cropFor", "dragView", "arrange", "suggestLayout"], tags: ["fork"]
    ),
    Runner(file: "album_sort/album_sort.json", test: "AlbumSortFixtureTests", functions: ["sortAlbums"], tags: ["native-differs"]),
    Runner(file: "details_page/details_page.json", test: "DetailsPageFixtureTests", functions: ["page", "rest", "rise"], tags: []),
    Runner(file: "actions/appendix-b.json", test: "SelectionActionFixtureTests", functions: [], tags: []),
    Runner(file: "actions/viewer-eligibility.json", test: "ViewerActionFixtureTests", functions: [], tags: []),
  ]

  /// Not run in Swift yet: the slice that will, and the tags it will have to handle. When it does, its line moves to
  /// `elsewhere` with the test that runs it.
  struct Pending {
    let slice: String
    let tags: Set<String>
  }

  static let pending: [String: Pending] = [
    // Written by the Android app's slices; the iOS search and backup cover the same ground with their own tests until
    // their runners are written.
    "backup/flutter_queries.json": Pending(slice: "Android fixtures in Swift (backup queries)", tags: []),
    "search_fuzzy/search_fuzzy.json": Pending(slice: "Android fixtures in Swift (search)", tags: []),
    "search_layout/search_layout.json": Pending(slice: "Android fixtures in Swift (search)", tags: []),
    "search_scope/search_scope.json": Pending(slice: "Android fixtures in Swift (search)", tags: []),
    "search_typing/search_typing.json": Pending(slice: "Android fixtures in Swift (search)", tags: []),
  ]

  /// Run by a test of another module: its file or folder, the test, and the tags that test handles.
  static let elsewhere: [String: (test: String, tags: Set<String>)] = [
    "sync/canonical-schema.json": ("CanonicalExportTests", []),
    "sync/backfill_and_sync_ack": ("SyncFixtureTests", []),
    "sync/deletes": ("SyncFixtureTests", []),
    "sync/every_entity_type": ("SyncFixtureTests", ["fork"]),
    "sync/favorites_viewer_a": ("SyncFixtureTests", ["fork"]),
    "sync/favorites_viewer_b": ("SyncFixtureTests", ["fork"]),
    "sync/fresh_sync_basics": ("SyncFixtureTests", []),
    "sync/incomplete_stream": ("SyncFixtureTests", ["native-differs"]),
    "sync/memory_links_before_memories": ("SyncFixtureTests", ["native-differs"]),
    "sync/prune_reachability": ("SyncFixtureTests", ["fork"]),
    "sync/request_types_gallery_declared": ("SyncFixtureTests", ["request-types"]),
    "sync/request_types_gallery_rc_lying_version": ("SyncFixtureTests", ["request-types"]),
    "sync/request_types_gallery_undeclared": ("SyncFixtureTests", ["request-types"]),
    "sync/request_types_stock_3_4_2": ("SyncFixtureTests", ["request-types"]),
    "sync/request_types_stock_declared_empty": ("SyncFixtureTests", ["request-types"]),
    "sync/reset_stream_incomplete": ("SyncFixtureTests", ["flutter-only", "native-differs"]),
    "sync/reset_then_resync": ("SyncFixtureTests", []),
    "sync/resume_replay_idempotent": ("SyncFixtureTests", []),
    "sync/stacks": ("SyncFixtureTests", []),
    "sync/stock_server_subset": ("SyncFixtureTests", []),
    "sync/unknown_entity_type": ("SyncFixtureTests", ["native-undefined"]),
    "sync/updates_change_every_field": ("SyncFixtureTests", ["fork"]),
  ]

  /// Not run in Swift, by decision: the file and why.
  static let declined: [String: String] = [
    "scroll_drain/scroll_drain.json":
      "Flutter's frame-by-frame scroll request; View in timeline jumps to the photo's index instead (MainView.showInTimeline)",
  ]

  /// Prose, not cases.
  static let prose: Set<String> = ["README.md", "sync/README.md"]

  /// The runner, pending entry or module test a file belongs to: itself, or the folder of a sync scenario.
  static func unit(of file: String) -> String {
    let parts = file.split(separator: "/")
    return parts.count == 3 ? parts.prefix(2).joined(separator: "/") : file
  }

  /// Tags anywhere in a file: of the file, its cases or its sync calls.
  static func tags(_ value: Any) -> Set<String> {
    if let object = value as? [String: Any] {
      return object.reduce(into: Set(object["tags"] as? [String] ?? [])) { $0.formUnion(tags($1.value)) }
    }
    return (value as? [Any])?.reduce(into: []) { $0.formUnion(tags($1)) } ?? []
  }

  static func functions(_ json: [String: Any]) -> Set<String> {
    Set(
      (json["cases"] as? [[String: Any]] ?? []).flatMap {
        ($0["steps"] as? [[String: Any]] ?? []).compactMap { $0["fn"] as? String }
      })
  }

  @Test func everyFileIsRunOrWaitsForASlice() {
    let found = Set(Fixtures.files().filter { !Self.prose.contains($0) }.map(Self.unit))
    let run = Set(Self.runners.map(\.file)), waiting = Set(Self.pending.keys), other = Set(Self.elsewhere.keys)
    let declined = Set(Self.declined.keys)
    #expect(found == run.union(waiting).union(other).union(declined))
    let all = [run, waiting, other, declined]
    #expect(all.map(\.count).reduce(0, +) == all.reduce(Set()) { $0.union($1) }.count, "both run and pending")
  }

  @Test func everyFunctionIsOneTheRunnerHas() {
    for runner in Self.runners {
      #expect(Self.functions(Fixtures.json(runner.file)) == runner.functions, "\(runner.file)")
    }
  }

  @Test func everyCaseOfARunFileIsReached() {
    // The runners take every case of their file, so a case counts unless it has no steps to run or shares its id.
    for runner in Self.runners where !runner.functions.isEmpty {
      let cases = Fixtures.suite(String(runner.file.split(separator: "/")[0])).cases
      #expect(
        !cases.isEmpty && cases.allSatisfy { !$0.steps.isEmpty } && Set(cases.map(\.id)).count == cases.count, "\(runner.file)")
    }
  }

  @Test func everyTagIsHandled() {
    for file in Fixtures.files() where file.hasSuffix(".json") && Self.declined[Self.unit(of: file)] == nil {
      let tags = Self.tags(Fixtures.json(file)), unit = Self.unit(of: file)
      let handled = Self.runners.first { $0.file == unit }?.tags ?? Self.pending[unit]?.tags ?? Self.elsewhere[unit]?.tags
      #expect(tags == handled, "\(file)")
    }
  }

  @Test func everyFormatIsOne() {
    for file in Fixtures.files() where file.hasSuffix(".json") { #expect(Fixtures.json(file)["format"] as? Int == 1, "\(file)") }
  }

  @Test func theTestsNamedExist() throws {
    var sources = ""
    let tests = Fixtures.repo.appendingPathComponent("gallery-ios/Tests")
    for file in Fixtures.files(in: tests) where file.hasSuffix(".swift") {
      sources += try String(contentsOf: tests.appendingPathComponent(file), encoding: .utf8)
    }
    for name in Self.runners.map(\.test) + Self.elsewhere.values.map(\.test) {
      #expect(sources.contains("struct \(name)"), "\(name)")
    }
  }

  @Test func iOSFixturesAreRunToo() throws {
    // Pictures are decoded by DecodeTests, which names each of them; recordings of servers are replayed whole by their contract tests.
    let files = Fixtures.files(in: Fixtures.iosRoot), pictures = files.filter { $0.hasPrefix("images/") }
    let contracts = ["albums_contract/": "AlbumContractTests", "spaces_contract/": "SpaceContractTests",
      "sharing_contract/": "SharingContractTests", "space_albums_contract/": "SpaceAlbumContractTests",
    ]
    #expect(files.filter { file in !file.hasPrefix("images/") && !contracts.keys.contains { file.hasPrefix($0) } } == ["README.md", "actions.json"])
    let tests = Fixtures.repo.appendingPathComponent("gallery-ios/Tests")
    let source = try String(contentsOf: tests.appendingPathComponent("GalleryImagesTests/DecodeTests.swift"), encoding: .utf8)
    #expect(!pictures.isEmpty)
    for picture in pictures {
      let name = picture.dropFirst("images/".count)
      #expect(source.contains("\"\(name)\""), "\(picture)")
    }
    let replayed = try [
      "CoreSyncTests/AlbumsTests.swift", "CoreSyncTests/SpacesTests.swift", "CoreRESTTests/SharingContractTests.swift", "CoreSyncTests/SpaceAlbumsTests.swift",
    ].map {
      try String(contentsOf: tests.appendingPathComponent($0), encoding: .utf8)
    }.joined()
    for (folder, test) in contracts {
      #expect(files.contains { $0.hasPrefix(folder) }, "\(folder)")
      #expect(replayed.contains("struct \(test)") && replayed.contains("fixtures/\(folder)"), "\(test)")
    }
    #expect(files.filter { $0.hasPrefix("sharing_contract/") }.count == 3 * 42)
    #expect(files.filter { $0.hasPrefix("space_albums_contract/") }.count == 3 * 18)
  }

  @Test func tagsAreFoundWhereverTheyAre() {
    let file: [String: Any] = ["tags": ["a"], "cases": [["tags": ["b"]]], "syncs": [["expected": ["x": [["tags": ["c"]]]]]]]
    #expect(Self.tags(file) == ["a", "b", "c"])
    #expect(
      Self.unit(of: "sync/deletes/sync-1-stream-1.ndjson") == "sync/deletes"
        && Self.unit(of: "sync/README.md") == "sync/README.md")
  }
}
