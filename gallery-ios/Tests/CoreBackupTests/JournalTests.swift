@testable import CoreAPI
@testable import CoreBackup
@testable import CoreHTTP
import CoreModel
import Foundation
import Testing

/// What cannot be derived, on disk.
@Suite(.timeLimit(.minutes(1)))
struct JournalTests {
  private let anna = AccountKey(userId: .number(1), local: "a"), ben = AccountKey(userId: .number(2), local: "b")
  private let key = DeviceKey("photo"), bytes = Data(repeating: 1, count: 20), other = Data(repeating: 2, count: 20)

  private func version(_ n: Int64 = 1) -> DeviceVersion {
    DeviceVersion(adjustedAt: n, createdAt: 5, width: 4, height: nil, resourceName: "ü \"x\"")
  }

  private func journal(_ body: (Journal) async throws -> Void) async throws {
    let folder = Folder()
    let journal = try await Journal.open(path: folder.url.appendingPathComponent("j").path, durable: true) { _ in }
    try await body(journal)
    await journal.close()
  }

  private func accepted(_ sha1: Data, _ relation: Relation = .same, at: Int64 = 1) -> Accepted {
    Accepted(sha1: sha1, id: .number(9), relation: relation, isTrashed: false, acceptedAt: at, syncedAt: nil, absentAt: nil)
  }

  private func fail(_ journal: Journal, _ n: Int64 = 1, _ error: UploadError = .failed, now: Int64 = 100) async throws {
    try await journal.failed(anna, key, version(n), sha1: bytes, phase: .failed, error, "why", now: now) { tries, changes in
      Int64(tries * 10 + changes)
    }
  }

  /// The Backup widget's "Backed up 4 min ago": the newest upload the server accepted, of this account.
  @Test func theLastUploadIsTheNewestAcceptedOfTheAccount() async throws {
    try await journal { journal async throws in
      #expect(try await journal.lastAccepted(anna) == nil)
      try await journal.accept(anna, accepted(bytes, at: 9), [], [])
      try await journal.accept(anna, accepted(other, at: 5), [], [])
      try await journal.accept(ben, accepted(bytes, at: 20), [], [])
      #expect(try await journal.lastAccepted(anna) == 9)
      #expect(try await journal.lastAccepted(ben) == 20)
    }
  }

  @Test func aTryAndWhatBecomesOfIt() async throws {
    try await journal { journal async throws in
      #expect(try await journal.attempts(anna, [key]) == [nil])
      try await journal.sending(anna, key, version(), sha1: bytes, .video, request: "r")
      var attempt = try #require(try await journal.attempts(anna).first)
      #expect(
        attempt.phase == .video && attempt.version == version() && attempt.sha1 == bytes && attempt.tries == 0
          && attempt.error == nil)
      try await journal.sending(anna, key, version(), sha1: bytes, .sending, request: "s")
      try await fail(journal)
      attempt = try #require(try await journal.attempts(anna).first)
      #expect(
        attempt.phase == .failed && attempt.tries == 1 && attempt.changes == 0 && attempt.failedAt == 100 && attempt.nextAt == 110
      )
      #expect(attempt.error == .failed && attempt.detail == "why")
      try await fail(journal)
      #expect(try await journal.attempts(anna).first?.tries == 2)
      try await journal.sending(anna, key, version(), sha1: bytes, .sending, request: "t")
      #expect(try await journal.attempts(anna).first?.tries == 2, "of the same version")
    }
  }

  @Test func anotherVersionStartsOverExceptForHowOftenItChanged() async throws {
    try await journal { journal async throws in
      try await fail(journal, 1, .changed)
      try await fail(journal, 2, .changed)
      var attempt = try #require(try await journal.attempts(anna).first)
      #expect(attempt.tries == 1 && attempt.changes == 2)
      try await journal.sending(anna, key, version(3), sha1: bytes, .sending, request: "r")
      attempt = try #require(try await journal.attempts(anna).first)
      #expect(attempt.tries == 0 && attempt.changes == 2 && attempt.version == version(3))
    }
  }

  @Test func whatWasOnItsWayWhenTheProcessEndedHasToBeAskedAbout() async throws {
    for phase in [AttemptPhase.reading, .video, .sending] {
      try await journal { journal async throws in
        try await journal.sending(anna, key, version(), sha1: bytes, phase, request: "r")
        try await journal.recover(anna, now: 1_000)
        var attempt = try #require(try await journal.attempts(anna).first)
        #expect(attempt.phase == .checking && attempt.tries == 1 && attempt.isDue(1_000))
        for _ in 0..<2 {
          try await journal.sending(anna, key, version(), sha1: bytes, phase, request: "r")
          try await journal.recover(anna, now: 1_000)
        }
        attempt = try #require(try await journal.attempts(anna).first)
        #expect(!attempt.isDue(1_000) && attempt.nextAt == 6_000, "it may be why")
        try await journal.recover(anna, now: 9_000)
        #expect(try await journal.attempts(anna).first?.tries == 3, "once each")
      }
    }
  }

  @Test func oneThatWasWithdrawnIsAskedAboutAndNothingIsHeldAgainstIt() async throws {
    try await journal { journal async throws in
      try await journal.sending(anna, key, version(), sha1: bytes, .sending, request: "r")
      try await journal.withdrawn(anna, key)
      let attempt = try #require(try await journal.attempts(anna).first)
      #expect(attempt.phase == .checking && attempt.tries == 0 && attempt.error == nil && attempt.isDue(0))
      try await fail(journal)
      try await journal.withdrawn(anna, key)
      #expect(try await journal.attempts(anna).first?.phase == .failed, "only what is on its way")
      try await journal.sending(anna, key, version(), sha1: bytes, .reading, request: "")
      try await journal.withdrawn(anna, key)
      #expect(try await journal.attempts(anna).first?.tries == 1, "what went before is not forgotten")
      let other = DeviceKey("other")
      try await journal.sending(anna, other, version(), sha1: nil, .reading, request: "")
      try await journal.withdrawn(anna, other)
      #expect(try await journal.attempts(anna, [other]) == [nil], "nothing went out, and nothing is known of it")
    }
  }

  @Test func triesOfLongAgoAreForgottenUnlessTheyAreUnderWayOrStillToCome() async throws {
    try await journal { journal async throws in
      try await fail(journal, now: 100)
      try await journal.prune(anna, before: 105)
      #expect(try await journal.attempts(anna).count == 1, "its time is still to come")
      try await journal.prune(anna, before: 1_000)
      #expect(try await journal.attempts(anna).isEmpty)
      try await journal.sending(anna, key, version(), sha1: bytes, .sending, request: "r")
      try await journal.prune(anna, before: 1_000)
      try await journal.forget(anna, [key])
      #expect(try await journal.attempts(anna).count == 1)
      try await journal.withdrawn(anna, key)
      try await journal.forget(anna, [key])
      #expect(try await journal.attempts(anna).isEmpty)
    }
  }

  @Test func acceptingEndsTheTryAndWritesDownWhatIsLeftToDoOrNoneOfIt() async throws {
    try await journal { journal async throws in
      try await journal.sending(anna, key, version(), sha1: bytes, .sending, request: "r")
      _ = try await journal.request(anna, [(key, "a", .image)])
      let asked = try await journal.accept(anna, accepted(bytes), [key], [.stack(previous: other), .remember(key)])
      #expect(asked.map(\.device) == [key])
      #expect(try await journal.attempts(anna).isEmpty)
      #expect(try await journal.manual(anna).isEmpty)
      #expect(try await journal.followups(anna).map(\.what) == [.stack(previous: other), .remember(key)])
      #expect(try await journal.accepted(anna, [bytes, other]).map { $0?.relation } == [.same, nil])
      // The same again is the same.
      try await journal.accept(anna, accepted(bytes), [key], [.remember(key)])
      #expect(try await journal.followups(anna).count == 2)
      #expect(try await journal.accepted(anna).count == 1)
    }
  }

  @Test func whatIsLeftToDoIsDoneOrTriedLater() async throws {
    try await journal { journal async throws in
      try await journal.accept(anna, accepted(bytes), [], [.remember(key), .stack(previous: other)])
      let rows = try await journal.followups(anna)
      try await journal.followupFailed(rows[0].row, now: 10, nextAt: 20)
      try await journal.followupDone(rows[1].row)
      let left = try #require(try await journal.followups(anna).first)
      #expect(
        left.tries == 1 && left.failedAt == 10 && left.nextAt == 20 && left.what == .remember(key) && left.remote == .number(9))
    }
  }

  @Test func acceptedBytesAreSettledLookedAtAndMissed() async throws {
    try await journal { journal async throws in
      try await journal.accept(anna, accepted(bytes, .unknown), [], [])
      try await journal.resolve(anna, bytes, .other, isTrashed: true)
      try await journal.absent(anna, [bytes], at: 7)
      var one = try #require(try await journal.accepted(anna).first)
      #expect(one.relation == .other && one.isTrashed && one.absentAt == 7 && one.fact == .trashedDuplicate)
      try await journal.absent(anna, [bytes], at: nil)
      one = try #require(try await journal.accepted(anna).first)
      #expect(one.absentAt == nil)
      try await journal.settled(anna, [bytes])
      #expect(try await journal.accepted(anna).isEmpty)
    }
  }

  @Test func requestsAreKeptInTheirOrderAndOneForTheSamePhotoIsOne() async throws {
    try await journal { journal async throws in
      let second = DeviceKey("second")
      try await fail(journal, now: 1_000_000)
      let made = try await journal.request(anna, [(key, "a", .image), (second, "b", .video)])
      #expect(made.map(\.name) == ["a", "b"] && made[1].type == .video)
      #expect(try await journal.attempts(anna).first?.isDue(1) == true, "asking for it ends its pause")
      try await journal.manualFailed(anna, key, .rejected, "no")
      #expect(try await journal.manual(anna).map(\.upload.state) == [.failed(.rejected, message: "no"), .waiting])
      #expect(try await !journal.isRequested(anna, key))
      #expect(try await journal.isRequested(anna, second))
      _ = try await journal.request(anna, [(key, "a", .image)])
      #expect(try await journal.manual(anna).map(\.device) == [key, second])
      #expect(try await journal.isRequested(anna, key))
      #expect(try await journal.cancelManual(anna, [made[0].id, 999]) == [key])
      #expect(try await journal.cancelManual(ben, [made[1].id]).isEmpty, "not somebody else's")
      #expect(try await journal.manual(anna).map(\.device) == [second])
    }
  }

  @Test func nothingOfOneAccountIsAnothers() async throws {
    try await journal { journal async throws in
      try await fail(journal)
      try await journal.accept(anna, accepted(bytes), [], [.remember(key)])
      _ = try await journal.request(anna, [(key, "a", .image)])
      try await journal.choose(anna, BackupSettings(isOn: true, rules: NetworkRules(photosOnCellular: true)))
      // The same user at another server of this device is another account.
      for account in [ben, AccountKey(userId: anna.userId, local: "elsewhere")] {
        #expect(try await journal.attempts(account).isEmpty)
        #expect(try await journal.accepted(account).isEmpty)
        #expect(try await journal.manual(account).isEmpty)
        #expect(try await !journal.isRequested(account, key))
        #expect(try await journal.followups(account).isEmpty)
        #expect(try await journal.settings(account) == BackupSettings())
      }
      try await journal.retryFailed(ben)
      #expect(try await journal.attempts(anna).first?.tries == 1)
      try await journal.retryFailed(anna)
      #expect(try await journal.attempts(anna).first?.tries == 0)
    }
  }

  @Test func choicesAreKeptAndTold() async throws {
    try await journal { journal async throws in
      let before = journal.version.value
      let chosen = BackupSettings(isOn: true, rules: NetworkRules(photosOnCellular: false, videosOnCellular: true))
      try await journal.choose(anna, chosen)
      #expect(try await journal.settings(anna) == chosen)
      #expect(try await journal.version.value > before)
    }
  }

  @Test func theEndOfASessionTurnsBackupOffUnlessTheServerEndedIt() async throws {
    try await journal { journal async throws in
      let hook = endBackup(journal)
      let chosen = BackupSettings(isOn: true, rules: NetworkRules(photosOnCellular: true))
      try await journal.choose(anna, chosen)
      try await hook.onEnd(anna, .expired)
      #expect(try await journal.settings(anna) == chosen)
      try await hook.onEnd(anna, .signedOut)
      #expect(try await journal.settings(anna) == BackupSettings(isOn: false, rules: NetworkRules(photosOnCellular: true)))
    }
  }

  @Test func itNamesTheDeviceOnceAndForEver() async throws {
    let folder = Folder(), path = folder.url.appendingPathComponent("j").path
    var journal = try await Journal.open(path: path)
    let id = try await journal.deviceId()
    #expect(try await journal.deviceId() == id)
    #expect(try await UUID(uuidString: id) != nil)
    await journal.close()
    journal = try await Journal.open(path: path)
    #expect(try await journal.deviceId() == id)
    await journal.close()
  }

  @Test func aJournalOfALaterVersionIsNotTouched() async throws {
    let folder = Folder(), path = folder.url.appendingPathComponent("j").path
    let journal = try await Journal.open(path: path)
    let id = try await journal.deviceId()
    await journal.close()
    let sql = try JournalSql(path: path)
    try sql.script("PRAGMA user_version = 7")
    await #expect(throws: NewerJournal(found: 7)) { _ = try await Journal.open(path: path) }
    #expect(try sql.single("SELECT device_id FROM install") { $0.text(0) } == id)
  }

  @Test func whatCannotBeWrittenSaysSoAndLeavesWhatWasThere() async throws {
    try await journal { journal async throws in
      try await fail(journal)
      let before = journal.version.value
      try await journal.limit(full: true)
      await #expect(throws: JournalError.self) { try await journal.accept(anna, accepted(bytes), [key], []) }
      await #expect(throws: JournalError.self) {
        try await journal.sending(anna, key, version(), sha1: bytes, .sending, request: "")
      }
      #expect(try await journal.attempts(anna).first?.phase == .failed)
      #expect(try await journal.version.value == before)
      try await journal.limit(full: false)
      try await journal.accept(anna, accepted(bytes), [key], [])
      #expect(try await journal.attempts(anna).isEmpty)
    }
  }

  @Test func whatFailsHalfWayIsNotThere() async throws {
    try await journal { journal async throws in
      // Nineteen bytes are no checksum.
      await #expect(throws: JournalError.self) {
        try await journal.accept(anna, accepted(bytes), [key], [.stack(previous: other)])
        try await journal.failed(anna, key, version(), sha1: Data(count: 19), phase: .failed, .failed, nil, now: 0) { _, _ in 0 }
      }
      #expect(try await journal.attempts(anna).isEmpty)
      #expect(try await journal.accepted(anna).count == 1)
    }
  }

  @Test func aCancelledTaskWritesDownWhatHappened() async throws {
    try await journal { journal async throws in
      let task = Task {
        while !Task.isCancelled { try? await Task.sleep(for: .milliseconds(1)) }
        try await journal.accept(anna, accepted(bytes), [], [])
      }
      task.cancel()
      try await task.value
      #expect(try await journal.accepted(anna).count == 1)
    }
  }

  @Test func everyWriteIsToldBeforeAndAfter() async throws {
    let folder = Folder(), steps = Events()
    let journal = try await Journal.open(path: folder.url.appendingPathComponent("j").path, durable: false) { steps.add($0) }
    try await journal.choose(anna, BackupSettings())
    try await fail(journal)
    #expect(steps.all == ["journal choose: before", "journal choose: after", "journal failed: before", "journal failed: after"])
    _ = try await journal.accepted(anna)
    #expect(steps.all.count == 4, "reading is no step")
    await journal.close()
  }

  @Test func theSchemaAsItShips() async throws {
    let folder = Folder(), path = folder.url.appendingPathComponent("j").path
    let journal = try await Journal.open(path: path)
    await journal.close()
    let sql = try JournalSql(path: path)
    #expect(
      try sql.query("SELECT name FROM sqlite_schema WHERE type = 'table' AND name NOT LIKE 'sqlite%' ORDER BY name") {
        $0.text(0)
      } == [
      "accepted", "account", "attempt", "collection", "followup", "handed", "install", "kept_off", "manual", "run",
      "without_motion",
    ])
    #expect(try sql.long("PRAGMA user_version") == 6 && sql.long("PRAGMA integrity_check") == 0)
    #expect(try sql.single("PRAGMA journal_mode") { $0.text(0) } == "wal")
  }

  /// What was there before 9b stays.
  @Test func aJournalOfAnEarlierVersionIsBroughtUpToDate() async throws {
    let folder = Folder(), path = folder.url.appendingPathComponent("j").path
    var sql: JournalSql? = try JournalSql(path: path)
    try sql?.script(journalSchemas[0] + """
      PRAGMA user_version = 1;
      INSERT INTO install VALUES (1, 'this one');
      INSERT INTO account (user_id, local, is_on, videos_on_cellular) VALUES ('\(anna.userId)', '\(anna.local)', 1, 1);
      INSERT INTO attempt VALUES (1, 'key', '{}', x'0102030405060708090a0b0c0d0e0f1011121314', 'r', 'checking', 2, 1, 5, 6, 'failed', 'x');
      INSERT INTO followup (account, sha1, remote_id, kind, device, target, tries)
        VALUES (1, x'0102030405060708090a0b0c0d0e0f1011121314', '\(RemoteId.number(7))', 'stack', '', x'01', 3);
      """)
    sql = nil
    let journal = try await Journal.open(path: path)
    #expect(try await journal.deviceId() == "this one")
    #expect(try await journal.settings(anna) == BackupSettings(isOn: true, rules: NetworkRules(videosOnCellular: true)))
    #expect(try await journal.attempts(anna).map(\.tries) == [2])
    #expect(try await journal.health(anna) == (nil, nil))
    // 32 made the table again: what was to do stays, and album sync starts off.
    #expect(try await journal.followups(anna).map { [$0.what, $0.tries] as [AnyHashable] } == [[Followup.stack(previous: Data([1])), 3]])
    #expect(try await journal.settings(anna).syncAlbums == false)
    try await journal.accept(anna, accepted(bytes), [key], [.albums(key)])
    #expect(try await journal.followups(anna).count == 1, "off: no album follow-up")
    await journal.close()
    #expect(try JournalSql(path: path).long("PRAGMA user_version") == 6)
  }

  @Test func whatIsKeptOffStaysSoAcrossARestartUntilItIsAllowedAgain() async throws {
    let folder = Folder(), path = folder.url.appendingPathComponent("j").path
    var journal = try await Journal.open(path: path)
    try await fail(journal)
    try await journal.keepOff(anna, [key, DeviceKey("other")], now: 1)
    try await journal.keepOff(anna, [key], now: 2)
    #expect(try await journal.attempts(anna).isEmpty, "what was tried of it is over")
    #expect(try await journal.keptOff(ben).isEmpty)
    await journal.close()
    journal = try await Journal.open(path: path)
    #expect(Set(try await journal.keptOff(anna)) == [key, DeviceKey("other")])
    try await journal.allowAgain(anna, [key])
    #expect(try await journal.keptOff(anna) == [DeviceKey("other")])
    await journal.close()
  }

  @Test func runsAreKeptWithWhyTheyEndedAndOnlyTheLast() async throws {
    try await journal { journal async throws in
      let one = try await journal.runBegan(anna, .refresh, conditions: "wifi", now: 1)
      try await journal.runEnded(one, RunEnd(.blocked, "noWiFi"), RunResult(stop: .done, uploaded: 1, failed: 2, handed: 3), now: 9)
      let two = try await journal.runBegan(anna, .processing, conditions: "", now: 10)
      var runs = try await journal.runs(anna, limit: 5)
      #expect(runs.map(\.kind) == [.processing, .refresh] && runs[0].end == nil)
      #expect(runs[1].end == RunEnd(.blocked, "noWiFi") && runs[1].endedAt == 9 && runs[1].conditions == "wifi")
      #expect((runs[1].uploaded, runs[1].failed, runs[1].handed) == (1, 2, 3))
      try await journal.runsDied(before: two)
      #expect(try await journal.runs(anna, limit: 1)[0].end == nil, "not one of this process")
      try await journal.runsDied(before: .max)
      #expect(try await journal.runs(anna, limit: 1)[0].end?.why == .died)
      for n in 0..<120 { _ = try await journal.runBegan(anna, .woken, conditions: "", now: Int64(n)) }
      runs = try await journal.runs(anna, limit: 1000)
      #expect(runs.count == 101 && runs[0].beganAt == 119)
    }
  }

  @Test func sinceWhenBackupIsOnIsKnownUntilItIsTurnedOff() async throws {
    try await journal { journal async throws in
      try await journal.choose(anna, BackupSettings(isOn: true), now: 5)
      try await journal.choose(anna, BackupSettings(isOn: true, rules: NetworkRules(photosOnCellular: true)), now: 7)
      #expect(try await journal.health(anna) == (nil, 5))
      try await journal.good(anna, at: 8)
      #expect(try await journal.health(anna) == (8, 5))
      try await journal.choose(anna, BackupSettings(isOn: false), now: 9)
      #expect(try await journal.health(anna).onSince == nil)
      try await journal.choose(anna, BackupSettings(isOn: true), now: 10)
      #expect(try await journal.health(anna) == (8, 10))
    }
  }
}
