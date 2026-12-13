import CoreAPI
import CoreModel
import Foundation
import Testing
@testable import CoreDB

/// One row of `table`, with something in every column.
func anyValues(_ table: RemoteTable, _ w: World) -> [(any Bindable)?] {
  table.columns.map { column in
    switch column.kind {
    case .id: w.id("id")
    case .text, .enum: "text"
    case .json: "{}"
    case .int, .day, .time: Int64(1)
    case .real: 1.0
    case .bool: true
    case .bytes: Data([1])
    }
  }
}

struct SyncStateTests {
  private func fill(_ w: World) async throws {
    try await w.db.write { t in for table in RemoteTable.allCases where table != .remoteAsset { try t.upsert(table, anyValues(table, w)) } }
    try await w.asset("asset")
  }

  @Test func aResetKeepsEverythingVisibleUntilTheResyncIsComplete() async throws {
    try await world { w in
      try await w.member("space")
      try await w.asset("kept")
      try await w.asset("gone")
      try await w.asset("theirs", owner: "peer")
      try await w.inSpace("space", "theirs")
      try await w.completeSync()
      try await w.db.write { try $0.beginReset() }
      #expect(try await w.timeline().sorted() == ["gone", "kept", "theirs"])
      try await w.asset("kept")
      try await w.asset("new")
      #expect(try await w.timeline().sorted() == ["gone", "kept", "new", "theirs"])
      // gone, theirs, the membership and the link.
      #expect(try await w.completeSync() == 4)
      #expect(try await w.timeline().sorted() == ["kept", "new"])
      #expect(try await w.count(.sharedSpaceMember) == 0)
    }
  }

  @Test func aSecondResetOnTheWayStartsOver() async throws {
    try await world { w in
      try await w.asset("a")
      try await w.asset("b")
      try await w.db.write { try $0.beginReset() }
      try await w.asset("a")
      try await w.db.write { try $0.beginReset() }
      try await w.asset("b")
      try await w.completeSync()
      #expect(try await w.timeline() == ["b"])
    }
  }

  @Test func everyRemoteTableIsSweptAndEveryOneIsWiped() async throws {
    try await world { w in
      try await fill(w)
      for table in RemoteTable.allCases { #expect(try await w.count(table) == 1, "\(table)") }
      try await w.db.write { try $0.beginReset() }
      for table in RemoteTable.allCases { #expect(try await w.db.read { try $0.staleRows(table) } == 1, "\(table)") }
      try await fill(w)
      for table in RemoteTable.allCases { #expect(try await w.db.read { try $0.staleRows(table) } == 0, "\(table)") }
      try await w.db.write { try $0.beginReset() }
      #expect(try await w.completeSync() == RemoteTable.allCases.count)
      for table in RemoteTable.allCases { #expect(try await w.count(table) == 0, "\(table)") }
      try await fill(w)
      try await w.db.write { try $0.wipeRemote() }
      for table in RemoteTable.allCases { #expect(try await w.count(table) == 0, "\(table)") }
    }
  }

  @Test func aSyncWithoutAResetRemovesNothing() async throws {
    try await world { w in
      try await w.asset("a")
      try await w.completeSync()
      #expect(try await w.completeSync() == 0)
      #expect(try await w.timeline() == ["a"])
    }
  }

  @Test func aResetAndAWipeTouchNoDeviceTable() async throws {
    try await world { w in
      try await w.album("Trip", .selected)
      try await w.photo("photo", in: "Trip")
      try await w.db.write { try $0.linkAlbum(w.session.account, "Trip", to: w.id("album")) }
      try await w.db.write { try $0.setChangeToken(Data([1])) }
      let version = w.db.version
      try await w.db.write {
        try $0.beginReset()
        try $0.wipeRemote()
      }
      #expect(w.db.changes(since: version).tables?.contains { $0.hasPrefix("device") } == false)
      #expect(try await w.long("SELECT count(*) FROM device_asset, device_album, device_album_asset, device_album_choice, device_album_link") == 1)
    }
  }

  @Test func anotherAccountsRowsGoBeforeItsFirstStream() async throws {
    try await world { w in
      try await w.asset("mine")
      try await w.completeSync()
      let other = Session(account: AccountKey(userId: w.id("someone else"), local: "here"), generation: 2)
      try await w.db.write { try $0.startSession(other) }
      #expect(try await w.count(.remoteAsset) == 0)
      #expect(try await w.db.read { try $0.isComplete(other) } == false)
    }
  }

  @Test func theSameAccountSignedInAgainKeepsItsRowsAndTheyAreStale() async throws {
    try await world { w in
      try await w.asset("kept")
      try await w.asset("deleted while signed out")
      try await w.completeSync()
      let again = Session(account: w.session.account, generation: 2)
      try await w.db.write { try $0.startSession(again) }
      #expect(try await w.timeline().count == 2)
      #expect(try await w.db.read { try $0.isComplete(w.session) } == false)
      #expect(try await w.db.read { try $0.isComplete(again) } == false)
      try await w.asset("kept")
      _ = try await w.db.write { try $0.completeSync(again, now: 0) }
      #expect(try await w.timeline() == ["kept"])
      #expect(try await w.db.read { try $0.isComplete(again) })
    }
  }

  @Test func theSameSessionStartingAgainAsAfterARestartChangesNothing() async throws {
    try await world { w in
      try await w.asset("a")
      try await w.completeSync()
      let version = w.db.version
      try await w.db.write { try $0.startSession(w.session) }
      #expect(w.db.version == version)
      #expect(try await w.db.read { try $0.isComplete(w.session) })
    }
  }

  @Test func completeIsPerSessionAndAResetTakesItBack() async throws {
    try await world { w in
      func complete(_ session: Session? = nil) async throws -> Bool { try await w.db.read { try $0.isComplete(session ?? w.session) } }
      #expect(try await complete() == false)
      #expect(try await w.db.read { try $0.completedAt(w.session) } == nil)
      try await w.completeSync()
      #expect(try await complete())
      #expect(try await w.db.read { try $0.completedAt(w.session) } == 5)
      #expect(try await complete(Session(account: w.session.account, generation: 2)) == false)
      #expect(try await complete(Session(account: AccountKey(userId: w.session.account.userId, local: "x"), generation: 1)) == false)
      try await w.db.write { try $0.beginReset() }
      #expect(try await complete() == false)
      #expect(try await w.db.read { try $0.completedAt(w.session) } == nil)
      try await w.completeSync()
      try await w.db.write { try $0.wipeRemote() }
      #expect(try await complete() == false)
    }
  }

  @Test func aLateCompletionOfAnEndedSessionIsRefused() async throws {
    try await world { w in
      try await w.db.write { try $0.startSession(Session(account: w.session.account, generation: 2)) }
      await #expect(throws: WrongSessionError.self) { try await w.completeSync() }
    }
  }

  @Test func acksAreKeptWithTheirBatchUntilTheServerHasThem() async throws {
    try await world { w in
      #expect(try await w.db.read { try $0.hasReceived() } == false)
      try await w.db.write { try $0.noteAck(type: "AssetV1", ack: "AssetV1|1") }
      try await w.db.write { try $0.noteAck(type: "AlbumV1", ack: "AlbumV1|2") }
      try await w.db.write { try $0.noteAck(type: "AssetV1", ack: "AssetV1|3") }
      #expect(try await w.db.read { try $0.unsentAcks() } == ["AlbumV1": "AlbumV1|2", "AssetV1": "AssetV1|3"])
      try await w.db.write {
        try $0.ackSent(type: "AlbumV1", ack: "AlbumV1|2")
        // A newer one has been written since this was sent.
        try $0.ackSent(type: "AssetV1", ack: "AssetV1|1")
      }
      #expect(try await w.db.read { try $0.unsentAcks() } == ["AssetV1": "AssetV1|3"])
      #expect(try await w.db.read { try $0.hasReceived() })
      try await w.db.write { try $0.beginReset() }
      #expect(try await w.db.read { try $0.unsentAcks() } == [:])
      #expect(try await w.db.read { try $0.hasReceived() } == false)
    }
  }

  @Test func anAlbumLinkSurvivesAResetWaitsForACompleteSyncAndGoesOnlyWithItsAlbum() async throws {
    try await world { w in
      // Nil while the album is not known to exist: no complete sync of this session, or the album is gone.
      func linked() async throws -> RemoteId? {
        try await w.db.read { sql in
          guard try sql.isComplete(w.session) else { return nil }
          return try sql.single("""
            SELECT l.remote_album_id FROM device_album_link l
            JOIN account a ON a.id = l.account JOIN remote_album r ON r.id = l.remote_album_id
            WHERE a.user_id = ?1 AND a.local = ?2 AND l.album_id = ?3
            """, w.session.account.userId, w.session.account.local, "Trip") { $0.id(0) }
        }
      }
      try await w.db.write { try $0.linkAlbum(w.session.account, "Trip", to: w.id("album")) }
      // Created here, not in the stream that is completing: not proof that it is gone.
      try await w.completeSync()
      #expect(try await linked() == nil)
      try await w.remoteAlbum("album")
      try await w.completeSync()
      #expect(try await linked() == w.id("album"))
      try await w.db.write { try $0.beginReset() }
      #expect(try await linked() == nil)
      try await w.remoteAlbum("album")
      try await w.completeSync()
      #expect(try await linked() == w.id("album"))
      try await w.db.write { try $0.beginReset() }
      try await w.completeSync()
      try await w.remoteAlbum("album")
      try await w.completeSync()
      #expect(try await linked() == nil)
    }
  }

  // A whole stream of which a part could not be read (Android's HeldTest, fe8edb9ff89)

  private let details = HeldBack(types: ["PartnerAssetV2": false], keep: [.remoteAsset])
  private let own = HeldBack(types: ["AssetV2": true], keep: [.remoteAsset])

  @Test func inAResyncWhatWasHeldMayHaveBroughtStaysVisibleAndTheRestGoes() async throws {
    try await world { w in
      try await w.asset("stale")
      try await w.member("space")
      try await w.completeSync()
      try await w.db.write { try $0.beginReset() }
      #expect(try await w.db.write { try $0.sweep(limit: 100, keep: [.remoteAsset]) } == 1)
      try await w.completeSync(held: details)
      #expect(try await w.timeline() == ["stale"])
      #expect(try await w.count(.sharedSpaceMember) == 0)
      #expect(try await w.long("SELECT resetting FROM sync_state") == 1)
      #expect(try await w.db.read { try $0.completedAt(w.session) } == 5)
      try await w.completeSync()
      #expect(try await w.timeline() == [])
      #expect(try await w.long("SELECT resetting FROM sync_state") == 0)
    }
  }

  @Test func aResyncThatBroughtEverythingBackIsFinishedWhateverIsHeld() async throws {
    try await world { w in
      try await w.asset("a")
      try await w.completeSync()
      try await w.db.write { try $0.beginReset() }
      try await w.asset("a")
      try await w.completeSync(held: details)
      #expect(try await w.long("SELECT resetting FROM sync_state") == 0)
    }
  }

  @Test func thePlanWaitsOnlyForWhatDecidesAboutTheViewersPhotos() async throws {
    try await world { w in
      func complete() async throws -> Bool { try await w.db.read { try $0.isComplete(w.session) } }
      try await w.completeSync(held: own)
      #expect(try await complete() == false)
      #expect(try await w.db.read { try $0.completedAt(w.session) } == 5)
      try await w.completeSync(held: details)
      #expect(try await complete())
      #expect(try await w.db.read { try $0.heldTypes() } == ["PartnerAssetV2": false])
      try await w.completeSync(held: HeldBack(types: own.types.merging(details.types) { a, _ in a }, keep: own.keep))
      #expect(try await complete() == false)
      try await w.completeSync()
      #expect(try await complete())
      try await w.completeSync(held: own)
      try await w.db.write { try $0.wipeRemote() }
      #expect(try await w.db.read { try $0.heldTypes() } == [:])
    }
  }

  @Test func anAlbumThatMayBeInWhatIsHeldKeepsItsLink() async throws {
    try await world { w in
      func links() async throws -> Int64 { try await w.long("SELECT count(*) FROM device_album_link") }
      try await w.db.write { try $0.linkAlbum(w.session.account, "Trip", to: w.id("album")) }
      try await w.remoteAlbum("album")
      try await w.completeSync()
      try await w.db.write { try $0.delete(.remoteAlbum, w.id("album")) }
      try await w.completeSync(held: HeldBack(types: ["AlbumV2": false], keep: [.remoteAlbum]))
      #expect(try await links() == 1)
      try await w.completeSync(held: details)
      #expect(try await links() == 0)
    }
  }

  @Test func deletionsMayBeMissedOnlyWhereNoEndOfASyncWasAcknowledgedForAMonth() async throws {
    try await world { w in
      func missed(_ days: Int64) async throws -> Bool { try await w.db.read { try $0.mayHaveMissedDeletions(now: days * 86_400_000) } }
      #expect(try await missed(100) == false)
      try await w.completeSync(held: details)
      #expect(try await missed(29) == false)
      #expect(try await missed(31))
      try await w.db.write { try $0.noteAck(type: "SyncCompleteV1", ack: "x") }
      #expect(try await missed(31) == false)
      try await w.db.write { try $0.beginReset() }
      #expect(try await missed(31) == false)
    }
  }

  // Server documents

  @Test func documentsBelongToAnAccountTheNewestWinsAndTheyOutliveTheRemoteTables() async throws {
    try await world { w in
      let other = AccountKey(userId: w.session.account.userId, local: "other")
      func read(_ key: String, _ account: AccountKey? = nil) async throws -> String? {
        try await w.db.read { try $0.serverDocument(key, of: account ?? w.session.account) }
      }
      #expect(try await read("config") == nil)
      try await w.db.write {
        try $0.setServerDocument("config", of: w.session.account, to: "1", now: 1)
        try $0.setServerDocument("config", of: w.session.account, to: "2", now: 1)
        try $0.setServerDocument("features", of: w.session.account, to: "3", now: 1)
        try $0.setServerDocument("config", of: other, to: "4", now: 1)
        try $0.wipeRemote()
      }
      #expect(try await read("config") == "2")
      try await w.db.write { try $0.clearServerDocuments(of: w.session.account) }
      #expect(try await read("config") == nil)
      #expect(try await read("features") == nil)
      #expect(try await read("config", other) == "4")
    }
  }

  @Test func preferencesAreTheUsersOwn() async throws {
    try await world { w in
      #expect(try await w.db.read { try $0.preferences(of: w.id("viewer")) } == nil)
      try await w.upsert(.userMetadata, w.id("peer"), "preferences", "peer")
      try await w.upsert(.userMetadata, w.id("viewer"), "onboarding", "onboarding")
      try await w.upsert(.userMetadata, w.id("viewer"), "preferences", "me")
      #expect(try await w.db.read { try $0.preferences(of: w.id("viewer")) } == "me")
    }
  }
}

extension Sql {
  /// Acks the server has not been told of yet.
  fileprivate func unsentAcks() throws -> [String: String] {
    Dictionary(uniqueKeysWithValues: try query("SELECT type, ack FROM sync_ack WHERE sent = 0") { ($0.text(0), $0.text(1)) })
  }
}

extension Sql {
  /// Rows a reset marked and no sync has brought again.
  fileprivate func staleRows(_ table: RemoteTable) throws -> Int64 {
    try long("SELECT count(*) FROM \(table.table) WHERE mark < \(CoreDB.mark)")
  }
}
