import CoreModel
import Foundation
import Testing

/// What a server lacks, folders and their names. Who is offered what with the albums of a space is the cases of
/// `gallery-android/fixtures/collection_access` (`CollectionAccessFixtureTests`).
struct SpaceAlbumPolicyTests {
  private static let spaceRoles: [SpaceRole?] = [.owner, .editor, .viewer, nil]

  private func context(spaces: Bool = true, albums: Bool = true, folders: Bool = true, hiding: Bool = true) -> SpaceContext {
    var all: Set<Capability> = []
    if spaces { all.insert(.sharedSpaces) }
    if albums { all.insert(.spaceAlbums) }
    if folders { all.insert(.spaceAlbumFolders) }
    if hiding { all.insert(.spaceAlbumHiding) }
    return SpaceContext(Capabilities(all, loaded: true))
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
