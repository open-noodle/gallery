import CoreModel
import Foundation
import Testing

/// Who is offered what with an album, a space and an album of a space, for every role (gallery-android/fixtures/collection_access).
struct CollectionAccessFixtureTests {
  static let suite = Fixtures.suite("collection_access")
  static let functions: Set<String> = ["album", "space", "spaceAlbum"]

  private static let capabilities: [String: Capability] = [
    "sharedSpaces": .sharedSpaces, "spaceAlbums": .spaceAlbums, "spaceAlbumFolders": .spaceAlbumFolders, "spaceAlbumHiding": .spaceAlbumHiding,
    "albumEditors": .albumEditors, "albumPinning": .albumPinning,
  ]
  private static let spaceRoles: [SpaceRole?] = [.owner, .editor, .viewer, nil]
  private static let albumRoles: [AlbumRole?] = [.owner, .editor, .viewer, nil]

  @Test func everyRoleHasAColumn() {
    #expect(Set(Self.spaceRoles) == Set(SpaceRole.allCases.map { $0 } + [nil]) && Set(Self.albumRoles) == Set(AlbumRole.allCases.map { $0 } + [nil]))
  }

  @Test(arguments: suite.cases) func replay(_ c: Fixtures.Case) throws {
    for step in c.steps {
      let input = step.input
      #expect(Set(input.keys).isSubset(of: ["without", "capabilities", "online", "readOnly", "hasPeople", "editors"]))
      let lacks = try (input["without"] as? [String] ?? []).map { try #require(Self.capabilities[$0]) }
      let server = input["capabilities"] as? String == "unknown"
        ? .unknown : Capabilities(Set(Self.capabilities.values).subtracting(lacks), loaded: true)
      let isOnline = input["online"] as? Bool != false, readOnly = input["readOnly"] as? Bool == true
      let space = SpaceContext(server, readOnly: readOnly, isOnline: isOnline), album = AlbumContext(server, readOnly: readOnly, isOnline: isOnline)
      let editors = input["editors"] as? [String: Bool]
      let got: [String: String] = switch step.fn {
      case "album": Self.grid(AlbumOperation.allCases) { operation in Self.albumRoles.map { albumAccess(operation, $0, album) } }
      case "space":
        // Linking an album from the space's own page is this app's: `SpacePolicyTests`.
        Self.grid(SpaceOperation.allCases.filter { $0 != .linkAlbum }) { operation in
          Self.spaceRoles.map { role in
            let may = editors.map {
              MemberManagement(canAddMembers: role == .owner || $0["canAddMembers"]!, canChangeRoles: role == .owner || $0["canChangeRoles"]!)
            }
            return spaceAccess(operation, role, space, management: may, hasPeople: input["hasPeople"] as? Bool != false)
          }
        }
      case "spaceAlbum":
        Self.grid(SpaceAlbumOperation.allCases) { operation in
          Self.spaceRoles.flatMap { role in Self.albumRoles.map { spaceAlbumAccess(operation, role, album: $0, space) } }
        }
      default: [:]
      }
      // A row that is left out is one the apps answer differently where it means nothing; the first case has them all.
      let expected = try #require(step.expected as? [String: String])
      #expect(got.filter { expected[$0.key] != nil } == expected, "\(step.fn) \(jsonText(input))")
      if c.id == Self.suite.cases[0].id { #expect(got.count == expected.count, "a new operation is a new row") }
    }
  }

  /// A letter for each role, in groups of four.
  private static func grid<O: Hashable>(_ operations: [O], _ row: (O) -> [AlbumAccess]) -> [String: String] {
    Dictionary(uniqueKeysWithValues: operations.map { operation in
      let letters = row(operation).map { $0 == .allowed ? "a" : $0 == .offline ? "o" : "-" }
      return ("\(operation)", stride(from: 0, to: letters.count, by: 4).map { letters[$0..<($0 + 4)].joined() }.joined(separator: " "))
    })
  }
}
