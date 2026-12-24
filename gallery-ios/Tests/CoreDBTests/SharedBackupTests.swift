import CoreAPI
import CoreModel
import Foundation
import Synchronization
import Testing
@testable import CoreDB

/// Leaving out what others already share (#1455): photos of partners and spaces that show in the user's timeline, and only while the
/// user has no copy of their own. The rules follow the matrix of mb-dev's server-side version (PR 1536), for the native apps'
/// setting. Android's SharedBackupTest, case by case, and Live Photos.
struct SharedBackupTests {
  /// How somebody else's photo reaches the user, or does not.
  enum Way: String, CaseIterable {
    case partner, partnerNotInTimeline, partnerTheOtherWay, nobody, space, spaceHidden, spaceOfOthers, spaceAlbum, spaceAlbumOffThePage,
      spaceAlbumHidden, spaceAlbumHiddenByAnother, spaceAlbumInHiddenSpace, spaceLibrary, spaceLibraryHidden, oneSpaceOfTwoHidden,
      hiddenSpaceOfAPartner

    var shows: Bool {
      switch self {
      case .partner, .space, .spaceAlbum, .spaceAlbumOffThePage, .spaceAlbumHiddenByAnother, .spaceLibrary, .oneSpaceOfTwoHidden,
        .hiddenSpaceOfAPartner:
        true
      case .partnerNotInTimeline, .partnerTheOtherWay, .nobody, .spaceHidden, .spaceOfOthers, .spaceAlbumHidden, .spaceAlbumInHiddenSpace,
        .spaceLibraryHidden:
        false
      }
    }

    fileprivate func make(_ w: World) async throws {
      func album(shown: Bool = true, onThePage: Bool = true) async throws {
        try await w.member("space", shown: shown)
        try await w.linkAlbum("space", "album", shown: onThePage)
        try await w.inAlbum("album", "theirs")
      }
      switch self {
      case .partner: try await w.partner("other")
      case .partnerNotInTimeline: try await w.partner("other", inTimeline: false)
      // The viewer shares with them, they do not share back.
      case .partnerTheOtherWay: try await w.upsert(.partner, w.id("viewer"), w.id("other"), true)
      case .nobody: break
      case .space, .spaceHidden:
        try await w.member("space", shown: self == .space)
        try await w.inSpace("space", "theirs")
      case .spaceOfOthers:
        try await w.member("space", user: "somebody")
        try await w.inSpace("space", "theirs")
      case .spaceAlbum: try await album()
      case .spaceAlbumOffThePage: try await album(onThePage: false)
      case .spaceAlbumHidden:
        try await album()
        try await w.hide("space", "album")
      case .spaceAlbumHiddenByAnother:
        try await album()
        try await w.hide("space", "album", user: "other")
      case .spaceAlbumInHiddenSpace: try await album(shown: false)
      case .spaceLibrary, .spaceLibraryHidden:
        try await w.member("space", shown: self == .spaceLibrary)
        try await w.linkLibrary("space", "library")
      case .oneSpaceOfTwoHidden:
        try await w.member("space", shown: false)
        try await w.inSpace("space", "theirs")
        try await w.member("second")
        try await w.inSpace("second", "theirs")
      case .hiddenSpaceOfAPartner:
        try await w.partner("other")
        try await w.member("space", shown: false)
        try await w.inSpace("space", "theirs")
      }
    }
  }

  private enum State: String, CaseIterable {
    case timeline, archive, locked, hidden, trashed
    var visibility: String { self == .trashed ? "timeline" : rawValue }
  }

  private enum Own: String, CaseIterable {
    case none, timeline, archive, locked, trashed
    var visibility: String { self == .trashed ? "timeline" : rawValue }
    var copy: ServerCopy {
      switch self {
      case .none: .none
      case .timeline, .archive: .untrashed
      case .locked: .locked
      case .trashed: .trashed
      }
    }
  }

  private let key = DeviceKey("photo")

  private func made(
    _ way: Way, _ state: State = .timeline, _ own: Own = .none, _ body: (World, DatabaseBackupFacts) async throws -> Void
  ) async throws {
    try await world { w in
      try await w.completeSync()
      try await w.album("camera", .selected)
      try await w.photo("photo", in: "camera", checksum: "same")
      try await w.asset(
        "theirs", owner: "other", checksum: "same", visibility: state.visibility, deleted: state == .trashed,
        library: way.rawValue.contains("Library") ? "library" : nil)
      try await way.make(w)
      if own != .none { try await w.asset("mine", checksum: "same", visibility: own.visibility, deleted: own == .trashed) }
      try await body(w, DatabaseBackupFacts(w.db))
    }
  }

  private func skip(_ w: World, _ on: Bool = true) async throws { try await DatabaseBackupFacts(w.db).skipShared(w.session.account, on) }

  private func candidates(_ w: World) async throws -> [String] {
    guard case .page(let items, _) = try await w.db.read({ try $0.backupWork(w.session, limit: 100, hashedOnly: false) }) else { throw Silence() }
    return items.map(\.device.localIdentifier)
  }

  private func counts(_ w: World) async throws -> BackupCounts {
    guard case .known(let counts) = try await w.db.read({ try $0.backupSummary(w.session) }) else { throw Silence() }
    return counts
  }

  private func shared(_ w: World) async throws -> [String] {
    try await DatabaseBackupFacts(w.db).selected(w.session, after: nil, limit: 100).filter { $0.isShared && $0.isSupported }.map(\.item.device.localIdentifier)
  }

  /// Every state and own copy, with the setting on and off.
  @Test(arguments: Way.allCases) func onlyWhatShowsInTheTimelineAndIsNobodysCopyButTheirsIsLeftOut(_ way: Way) async throws {
    for state in State.allCases {
      for own in Own.allCases {
        try await made(way, state, own) { w, facts in
          for on in [false, true] {
            let name: Comment = "\(way), \(state), own \(own), \(on)"
            try await skip(w, on)
            let isShared = on && way.shows && state == .timeline && own == .none
            let isWork = own == .none && !isShared
            #expect(try await candidates(w) == (isWork ? ["photo"] : []), name)
            #expect(try await facts.isWork(w.session, key) == isWork, name)
            let photo = try #require(try await facts.selected(w.session, keys: [key]).first ?? nil)
            #expect(photo.isShared == isShared && photo.copy == own.copy, name)
            #expect(try await shared(w) == (isShared ? ["photo"] : []), name)
            let marked = try #require(try await facts.counts(w.session, sha1s: [sha1("same")], keys: [key]))
            var expected = BackupCounts()
            expected.total = isShared ? 0 : 1
            expected.backedUp = [.untrashed, .locked].contains(own.copy) ? 1 : 0
            expected.inServerTrash = own == .trashed ? 1 : 0
            expected.waiting = isWork ? 1 : 0
            expected.shared = isShared ? 1 : 0
            #expect(marked.counts == expected, name)
            let same = try #require(marked.bySha1.first)
            #expect([same.all, same.inCloud, same.shared] == [expected.waiting, 0, expected.shared], name)
            #expect(marked.byKey == [isWork], name)
          }
        }
      }
    }
  }

  /// The rule is written once for the whole timeline and once for one photo.
  @Test(arguments: Way.allCases) func whatIsLeftOutIsWhatTheTimelineShowsOfOthers(_ way: Way) async throws {
    for state in State.allCases {
      try await made(way, state) { w, _ in
        try await skip(w)
        let shows = try await w.timeline().contains("theirs"), leftOut = try await shared(w)
        #expect(leftOut == (shows ? ["photo"] : []), "\(way), \(state)")
      }
    }
  }

  @Test func aStackCountsThroughItsCover() async throws {
    try await world { w in
      try await w.completeSync()
      try await skip(w)
      try await w.partner("other")
      try await w.album("camera", .selected)
      for name in ["cover", "under", "flat"] { try await w.photo(name, in: "camera", checksum: name) }
      try await w.asset("their cover", owner: "other", checksum: "cover", stack: "stack")
      try await w.asset("their under", owner: "other", checksum: "under", stack: "stack")
      try await w.stack("stack", cover: "their cover", owner: "other")
      try await w.asset("their flat", owner: "other", checksum: "flat", stack: "coverless")
      try await w.stack("coverless", cover: "not here", owner: "other")
      #expect(try await shared(w).sorted() == ["cover", "flat"])
      #expect(try await candidates(w) == ["under"])
    }
  }

  /// Its video would be nowhere: the shared photo alone is no copy of a Live Photo.
  @Test func aLivePhotoIsSharedOnlyWithItsVideo() async throws {
    try await world { w in
      try await w.completeSync()
      try await skip(w)
      try await w.partner("other")
      try await w.album("camera", .selected)
      for name in ["whole", "still"] { try await w.photo(name, in: "camera", checksum: name, style: .livePhoto, paired: "\(name)'s video") }
      try await w.photo("no Live Photo here", in: "camera", checksum: "plain")
      try await w.asset("their whole", owner: "other", checksum: "whole", livePhoto: "their video")
      try await w.asset("their still", owner: "other", checksum: "still")
      try await w.asset("their plain", owner: "other", checksum: "plain")
      #expect(try await shared(w).sorted() == ["no Live Photo here", "whole"])
      #expect(try await candidates(w) == ["still"])
      let found = try await counts(w)
      let numbers: [Int] = [found.total, found.waiting, found.needsVideo, found.shared]
      #expect(numbers == [1, 1, 0, 2])
      // The user's own photo without its video is still owed it, whoever else has both.
      try await w.asset("mine", checksum: "whole")
      #expect(try await candidates(w).sorted() == ["still", "whole"])
      #expect(try await counts(w).needsVideo == 1)
      #expect(try await shared(w) == ["no Live Photo here"])
    }
  }

  /// Nothing else has to happen: the plan is derived.
  @Test func aPhotoIsWorkAgainOnceItIsNotSharedAnyMore() async throws {
    let ends: [(Way, (World) async throws -> Void)] = [
      (.partner, { w in try await w.db.write { try $0.delete(.partner, w.id("other"), w.id("viewer")) } }),
      (.partner, { try await $0.partner("other", inTimeline: false) }), (.partner, { try await $0.deleteAsset("theirs") }),
      (.partner, { try await $0.asset("theirs", owner: "other", checksum: "same", deleted: true) }),
      (.partner, { try await $0.asset("theirs", owner: "other", checksum: "same", visibility: "archive") }),
      (.partner, { try await skip($0, false) }),
      (.space, { w in try await w.db.write { try $0.delete(.sharedSpaceMember, w.id("space"), w.id("viewer")) } }),
      (.space, { try await $0.member("space", shown: false) }),
      (.space, { w in try await w.db.write { try $0.delete(.sharedSpaceAsset, w.id("space"), w.id("theirs")) } }),
      (.spaceAlbum, { try await $0.hide("space", "album") }),
      (.spaceAlbum, { w in try await w.db.write { try $0.delete(.sharedSpaceAlbumLink, w.id("space"), w.id("album")) } }),
      (.spaceLibrary, { w in try await w.db.write { try $0.delete(.sharedSpaceLibrary, w.id("space"), w.id("library")) } }),
    ]
    for (i, (way, end)) in ends.enumerated() {
      try await made(way) { w, _ in
        try await skip(w)
        #expect(try await candidates(w) == [], "\(way) \(i)")
        try await end(w)
        #expect(try await candidates(w) == ["photo"], "\(way) \(i)")
        #expect(try await counts(w).shared == 0, "\(way) \(i)")
      }
    }
  }

  @Test func theSettingIsOffBelongsToOneAccountAndIsNotLostWithAReset() async throws {
    try await world { w in
      let account = w.session.account, other = AccountKey(userId: account.userId, local: "elsewhere")
      func on(_ account: AccountKey) async throws -> Bool { try await w.db.read { try $0.skipsShared(account) } }
      #expect(try await !on(account))
      try await skip(w)
      #expect(try await on(account))
      #expect(try await !on(other))
      try await w.db.write { try $0.beginReset() }
      #expect(try await on(account))
      try await skip(w, false)
      #expect(try await !on(account))
      // Signed out for good, it goes with the album choices.
      try await skip(w)
      try await w.db.write { try $0.wipeAll() }
      #expect(try await !on(account))
    }
  }

  /// Whoever plans hears of it: of the setting, and of whatever begins or ends the sharing.
  @Test func theSettingAndTheSharingAreChanges() async throws {
    let changes: [(World) async throws -> Void] = [
      { try await skip($0) }, { try await $0.partner("another") }, { try await $0.member("space") }, { try await $0.inSpace("space", "theirs") },
      { try await $0.inAlbum("album", "theirs") }, { try await $0.linkAlbum("space", "album") }, { try await $0.hide("space", "album") },
      { try await $0.linkLibrary("space", "library") }, { try await $0.stack("stack", cover: "theirs", owner: "other") },
    ]
    for (i, change) in changes.enumerated() {
      try await made(.nobody) { w, facts in
        let heard = Mutex(0)
        let watching = Task { for try await _ in facts.changes() { heard.withLock { $0 += 1 } } }
        defer { watching.cancel() }
        func hears(_ count: Int) async throws {
          let end = ContinuousClock.now + .seconds(5)
          while heard.withLock({ $0 }) < count, ContinuousClock.now < end { try await Task.sleep(for: .milliseconds(1)) }
          #expect(heard.withLock { $0 } >= count, "change \(i)")
        }
        try await hears(1)
        try await change(w)
        try await hears(2)
      }
    }
  }

  /// Only what waits: neither a type the server does not take nor a photo that has no bytes yet is called shared.
  @Test func unsupportedUnreadableAndUnhashedPhotosStayWhatTheyAre() async throws {
    try await world { w in
      try await w.completeSync()
      try await skip(w)
      try await w.partner("other")
      try await w.album("camera", .selected)
      try await w.asset("theirs", owner: "other", checksum: "scan")
      try await w.photo("scan", in: "camera", checksum: "scan", extension: ".djvu")
      try await w.photo("unhashed", in: "camera", checksum: .some(nil))
      let broken = try await w.photo("broken", in: "camera", checksum: .some(nil))
      try await w.db.write {
        try $0.execute("UPDATE device_asset SET state = 'unreadable' WHERE row_key = ?1", broken)
        try $0.setServerMediaTypes([".jpg"], of: w.session.account)
      }
      let found = try await counts(w)
      let numbers: [Int] = [found.total, found.waiting, found.hashing, found.unreadable, found.unsupported, found.shared]
      #expect(numbers == [2, 1, 1, 1, 1, 0])
      #expect(try await shared(w) == [])
    }
  }
}
