@testable import CoreAPI
@testable import CoreDB
import CoreModel
@testable import CoreSync
import Foundation
import Testing

/// What the server deleted for good is remembered only of the user's own uploads whose bytes this device has (owner,
/// 2026-12-03): the offer to delete them here too depends on it.
struct DeletedOnServerSyncTests {
  /// A photo of this device with the bytes of the server's asset `name`.
  private func devicePhoto(_ rig: Rig, _ name: String) async throws {
    let checksum = try #require(Data(base64Encoded: sha1(name)))
    try await rig.db.write { t in
      try t.execute(
        """
        INSERT INTO device_asset (id, name, extension, type, playback_style, is_shared, created_at, resource_name, is_favorite,
          other_parts, state, checksum, group_day, color)
        VALUES (?1, ?2, '.jpg', 'image', 'image', 0, 0, 'IMG.JPG', 0, 0, 'hashed', ?3, 0, 0)
        """, "device-\(name)", "\(name).jpg", checksum
      )
    }
  }

  private func gone(_ rig: Rig) async throws -> [String] {
    try await rig.db.read { sql in
      try sql.query("SELECT r.checksum FROM remote_asset_gone r ORDER BY r.checksum") { $0.blobOrNil(0)?.base64EncodedString() ?? "" }
    }
  }

  @Test func onlyTheUsersOwnDeletionOfAnUploadThisDeviceHasIsRemembered() async throws {
    try await rig { server, rig in
      let library: J = ["libraryId": id("library")]
      server.script([
        line("PartnerV1", ["sharedById": id("peer"), "sharedWithId": id("viewer"), "inTimeline": true], "PartnerV1|1")
          + assetLine("mine", 1) + assetLine("noCopy", 2) + line("AssetV2", asset("inLibrary", "viewer", library), "AssetV2|3")
          + assetLine("partners", 1, "PartnerAssetV2", owner: "peer") + assetLine("swept", 4) + complete(),
        line("AssetDeleteV1", ["assetId": id("mine")], "AssetDeleteV1|5")
          + line("AssetDeleteV1", ["assetId": id("noCopy")], "AssetDeleteV1|6")
          + line("AssetDeleteV1", ["assetId": id("inLibrary")], "AssetDeleteV1|7")
          + line("PartnerAssetDeleteV1", ["assetId": id("partners")], "PartnerAssetDeleteV1|2") + complete(),
        // A reset that no longer brings "swept": it goes from the database, and that is no deletion.
        resetLine + complete(),
      ])
      try await rig.sync()
      #expect(try await rig.names() == ["inLibrary", "mine", "noCopy", "partners", "swept"])
      for name in ["mine", "inLibrary", "partners", "swept"] { try await devicePhoto(rig, name) }
      try await rig.sync()
      #expect(try await rig.names() == ["swept"])
      #expect(try await gone(rig) == [sha1("mine")])
      try await rig.sync()
      #expect(try await rig.names().isEmpty)
      #expect(try await gone(rig) == [sha1("mine")])
    }
  }
}
