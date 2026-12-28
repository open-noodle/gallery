import CoreModel
import Foundation
import Testing

/// Who is offered what with the albums of a space, every space role and somebody outside it against every role in the album
/// and every control. Written here from the server, never from the code under test: `shared-space.service.ts` (`linkAlbum`: space
/// editor and `AlbumUpdate`; `unlinkAlbum`: space editor or the album's owner, rbac-6; `updateAlbumLink`, `setAlbumFolder` and the
/// folder calls: space editor; `getLinkedAlbums`, `getAlbumFolders`, `updateAlbumTimelineForMember`: any member) and `access-grants.ts` (`AlbumAssetCreate`,
/// `AlbumAssetDelete`: space editors of any space it is linked to, besides the album's own owner and editors). A link of the album
/// scoped to the space: `shared-link.service.ts` `create` with `spaceId`, `requireSpaceEditor`, whatever the album role (#1387).
struct SpaceAlbumPolicyTests {
  /// Space owner, editor, viewer, not a member; in each, album owner, editor, viewer, none. `a` offered, `-` not.
  private static let table: [SpaceAlbumOperation: String] = [
    .view: "aaaa aaaa aaaa ----",
    .link: "aaaa aaaa ---- ----",
    .createAlbum: "aaaa aaaa ---- ----",
    .unlink: "aaaa aaaa a--- ----",
    .showInSpace: "aaaa aaaa ---- ----",
    .showInMyTimeline: "aaaa aaaa aaaa ----",
    .manageFolders: "aaaa aaaa ---- ----",
    .moveAlbum: "aaaa aaaa ---- ----",
    .addPhotos: "aaaa aaaa aa-- ----",
    .removePhotos: "aaaa aaaa aa-- ----",
    .shareLink: "aaaa aaaa ---- ----",
  ]

  /// Without folders on the server, these are not offered to anyone.
  private static let needsFolders: Set<SpaceAlbumOperation> = [.manageFolders, .moveAlbum]

  private static let spaceRoles: [SpaceRole?] = [.owner, .editor, .viewer, nil]
  private static let albumRoles: [AlbumRole?] = [.owner, .editor, .viewer, nil]

  private func context(spaces: Bool = true, albums: Bool = true, folders: Bool = true, hiding: Bool = true, online: Bool = true, readOnly: Bool = false) -> SpaceContext {
    var all: Set<Capability> = []
    if spaces { all.insert(.sharedSpaces) }
    if albums { all.insert(.spaceAlbums) }
    if folders { all.insert(.spaceAlbumFolders) }
    if hiding { all.insert(.spaceAlbumHiding) }
    return SpaceContext(Capabilities(all, loaded: true), readOnly: readOnly, isOnline: online)
  }

  @Test func everyRoleInTheSpaceAndTheAlbumAgainstEveryControl() {
    #expect(Set(Self.table.keys) == Set(SpaceAlbumOperation.allCases), "a new control is a new row")
    #expect(Set(Self.spaceRoles.compactMap { $0 }) == Set(SpaceRole.allCases), "a new role is a new column")
    #expect(Set(Self.albumRoles.compactMap { $0 }) == Set(AlbumRole.allCases))
    for (operation, row) in Self.table {
      let cells = Array(row.replacingOccurrences(of: " ", with: ""))
      for (s, space) in Self.spaceRoles.enumerated() {
        for (a, album) in Self.albumRoles.enumerated() {
          let offered = cells[s * 4 + a] == "a"
          for online in [true, false] {
            for readOnly in [true, false] {
              for folders in [true, false] {
                let expected: AlbumAccess = if !offered || readOnly || !folders && Self.needsFolders.contains(operation) {
                  .hidden
                } else if operation == .view || online {
                  .allowed
                } else {
                  .offline
                }
                let got = spaceAlbumAccess(operation, space, album: album, context(folders: folders, online: online, readOnly: readOnly))
                #expect(got == expected, "\(operation) as \(String(describing: space)) / album \(String(describing: album)), online \(online), read-only \(readOnly), folders \(folders)")
              }
            }
          }
        }
      }
    }
  }

  @Test func anOlderServerHidesItAllAndNeverFails() {
    for operation in SpaceAlbumOperation.allCases {
      for role in Self.spaceRoles {
        #expect(spaceAlbumAccess(operation, role, album: .owner, context(albums: false)) == .hidden, "no albums in spaces: \(operation)")
        #expect(spaceAlbumAccess(operation, role, album: .owner, context(spaces: false)) == .hidden, "stock Immich: \(operation)")
      }
    }
    #expect(!context(albums: false, folders: true).hasAlbumFolders, "folders mean nothing without albums in spaces")
    #expect(!SpaceContext(.unknown).hasAlbumFolders, "not loaded is not there")
    for operation in SpaceAlbumOperation.allCases {
      let got = spaceAlbumAccess(operation, .owner, album: .owner, context(hiding: false))
      #expect((got == .hidden) == (operation == .showInMyTimeline), "a server that cannot hide one album loses only that: \(operation)")
    }
    #expect(!context(albums: false, hiding: true).hasAlbumHiding)
  }

  @Test func onlyAlbumsTheViewerOwnsOrEditsCanBeLinked() {
    #expect(mayLinkAlbum(.owner) && mayLinkAlbum(.editor))
    #expect(!mayLinkAlbum(.viewer) && !mayLinkAlbum(nil))
  }

  /// `space_album_folder_errors_test.dart`, with the server's words verbatim.
  @Test func theServersRefusalsOfAFolderAreNamed() throws {
    let depth = "Folder nesting is limited to 10 levels (this would be 11)", cap = "A space is limited to 500 folders"
    let taken = "A folder with that name already exists here"
    func envelope(_ message: String) throws -> String {
      String(decoding: try JSONSerialization.data(withJSONObject: ["message": message, "error": "Bad Request", "statusCode": 400]), as: UTF8.self)
    }
    #expect(SpaceFolderProblem(message: try envelope(depth)) == .tooDeep)
    #expect(SpaceFolderProblem(message: try envelope(cap)) == .tooMany)
    #expect(SpaceFolderProblem(message: try envelope(taken)) == .nameTaken)
    #expect(SpaceFolderProblem(message: depth) == .tooDeep, "depth is not taken for the limit of folders: both say 'is limited to'")
    #expect(SpaceFolderProblem(message: taken) == .nameTaken, "plain text too")
    for other in ["42", #""just a string""#, "[1, 2, 3]", #"{"error":"Bad Request"}"#, #"{"message":42}"#, #"{"message":[]}"#, "", "Folder not found",
                  try envelope("Internal server error")] {
      #expect(SpaceFolderProblem(message: other) == nil, "\(other)")
    }
    #expect(SpaceFolderProblem(message: nil) == nil)
    #expect([SpaceFolderProblem.tooDeep, .tooMany, .nameTaken].map(\.key)
      == ["space_album_folder_depth_exceeded", "space_album_folder_limit_reached", "space_album_folder_name_taken"])
  }

  @Test func aFolderNameIsTrimmedAndAsLongAsTheServerTakes() {
    #expect(spaceFolderName("  Trips ") == "Trips")
    #expect(spaceFolderName(" \n ") == nil, "blank is nothing to do")
    #expect(spaceFolderName(String(repeating: "a", count: 128)) != nil)
    #expect(spaceFolderName(String(repeating: "a", count: 129)) == nil)
    #expect(spaceFolderName(String(repeating: "😀", count: 65)) == nil, "counted as JavaScript counts, in UTF-16 units")
    #expect(spaceFolderName(String(repeating: "😀", count: 64)) != nil)
  }
}
