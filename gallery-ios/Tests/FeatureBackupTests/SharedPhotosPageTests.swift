@testable import CoreAPI
import CoreModel
import Foundation
import GalleryStrings
import Testing
@testable import FeatureBackup

/// What others share with the user, who chose to leave such photos out: said to be shared and never to be backed up. Android's
/// SayTest and ScreensTest have the same cases.
@MainActor struct SharedPhotosPageTests {
  private let tests = BackupModelTests()
  private var model: BackupModel { tests.model }

  private func shared(_ count: Int, backedUp: Int = 10) -> BackupTotals {
    var totals = SayTests.totals(total: backedUp, backedUp: backedUp)
    totals.shared = count
    return totals
  }

  @Test func theyAreNotSaidToBeBackedUpAndAreSaidToBeShared() {
    let tr = StringCatalog.shared.strings(.english)
    let some = say(SayTests.situation(shared(2)))
    #expect(some.kind == .some && some.progress == 1)
    #expect(tr.sentence(some, SayTests.now) == "10 photos are backed up")
    #expect(tr.detail(some, SayTests.now, carriesOn: false) == "2 are shared with you and are not backed up.")
    // None is the user's own.
    let none = say(SayTests.situation(shared(1, backedUp: 0)))
    #expect(none.kind == .empty)
    #expect(tr.detail(none, SayTests.now, carriesOn: false) == "One is shared with you and is not backed up.")
    // Never "all": the server cannot be asked, and not all of them are there.
    #expect(say(SayTests.situation(shared(1), reason: .offline)).kind == .away)
    let picked = say(SayTests.situation(shared(1), onlyPicked: true))
    #expect(tr.sentence(picked, SayTests.now) == tr.count(S.backup_say_some_picked, 10))
  }

  @Test(arguments: SayTests.locales.dropFirst())
  func theWordsAreTranslated(_ tag: String) {
    let tr = StringCatalog.shared.strings(AppLocale(tag)), en = StringCatalog.shared.strings(.english)
    for key in [S.backup_skip_shared, S.backup_skip_shared_sub, S.backup_group_shared, S.backup_group_shared_sub, S.backup_lead_shared,
                S.backup_closed_skips_shared, S.backup_after_all] {
      #expect(tr(key) != en(key) && !tr(key).isEmpty, "\(tag) \(key)")
    }
    for count in [1, 2, 5] {
      let said = tr.count(S.backup_detail_shared, count)
      #expect(said != en.count(S.backup_detail_shared, count) && !said.contains("{"), "\(tag) \(count)")
    }
  }

  /// They are no part of what should be on the server.
  @Test func theCheckDoesNotCountThemAsMissing() {
    let found = VerifyScreen.safe([.backedUp: 8, .backedUpNotCheckable: 2, .notSupported: 4, .shared: 3])
    #expect(found == (10, 10))
    #expect(VerifyScreen.safe([.backedUp: 8, .shared: 3, .missing: 1]) == (8, 9))
  }

  @Test func oneCanBeBackedUpAllTheSame() async throws {
    tests.backup.answers.withLock {
      $0.notBackedUp = [BackupModelTests.standing("a", .shared), BackupModelTests.standing("b", .waiting)]
    }
    let photos = try await model.photos(.shared, after: nil).0
    #expect(photos.map(\.name) == ["a"])
    await model.upload(photos)
    #expect(tests.calls.all == ["upload a"])
  }

  @Test func oneThatWasAskedForGoesNextUnlessTheServerIsAway() {
    let tr = StringCatalog.shared.strings(.english)
    #expect(tr.asked(isAway: false) == ["Goes next"])
    #expect(tr.asked(isAway: true) == ["Your server cannot be reached", "Gallery keeps trying by itself."])
  }

  /// Runs the model as its screen does, until `body` is done.
  private func following(_ body: () async throws -> Void) async throws {
    let model = model
    let task = Task { await model.follow() }
    defer { task.cancel() }
    try await until { model.skipsShared != nil }
    try await body()
  }

  private func until(_ isTrue: () -> Bool) async throws {
    for _ in 0..<500 where !isTrue() { try await Task.sleep(for: .milliseconds(10)) }
    #expect(isTrue())
  }

  @Test func theSwitchShowsWhatIsChosenAndGoesBackWhenItCouldNotBe() async throws {
    #expect(model.skipsShared == nil, "not known yet: the switch cannot be used")
    try await following {
      #expect(model.skipsShared == false)
      await model.skipShared(true)
      #expect(model.skipsShared == true && tests.backup.skips.value)
      tests.backup.answers.withLock { $0.skipShared = .offline }
      await model.skipShared(false)
      #expect(model.skipsShared == true && model.hasFailed)
      #expect(tests.calls.all.filter { $0.hasPrefix("skip") } == ["skipShared true", "skipShared false"])
    }
  }
}
