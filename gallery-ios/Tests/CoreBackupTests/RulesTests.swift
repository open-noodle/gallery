@testable import CoreBackup
import CoreAPI
import CoreModel
import Foundation
import Testing

/// What decides, as pure functions: both tables of what backed up means, the reasons, the sentence, backoff, network rules.
struct RulesTests {
  // The table

  @Test func theTable() {
    func standing(
      _ copy: ServerCopy = .none, _ journal: JournalFact = .none, video: Bool = false, supported: Bool = true,
      hash: PhotoHash = .hashed
    ) -> PhotoStanding {
      PhotoFacts(copy: copy, lacksVideo: video, journal: journal, isSupported: supported, hash: hash).standing
    }
    #expect(standing(.untrashed) == .backedUp)
    #expect(standing(.locked) == .backedUpNotCheckable)
    #expect(standing(.trashed) == .inServerTrash)
    #expect(standing(.untrashed, video: true) == .waiting, "its video is sent and attached by itself")
    #expect(standing(.locked, video: true) == .waiting)
    #expect(standing(.none, .accepted) == .confirming)
    #expect(standing(.none, .keptDuplicate) == .keptAsDuplicate)
    #expect(standing(.none, .trashedDuplicate) == .inServerTrash, "what the server keeps instead stands for it")
    #expect(standing() == .waiting)
    #expect(standing(hash: .pending) == .waiting)
    #expect(standing(hash: .unreadable) == .unreadable)
    #expect(standing(supported: false) == .notSupported)
    #expect(standing(supported: false, hash: .unreadable) == .notSupported)
    func off(_ copy: ServerCopy = .none, _ journal: JournalFact = .none, video: Bool = false) -> PhotoStanding {
      PhotoFacts(copy: copy, lacksVideo: video, journal: journal, isKeptOff: true).standing
    }
    #expect(off(.trashed) == .keptOff && off(.none, .trashedDuplicate) == .keptOff, "kept off instead of in the trash")
    #expect(off() == .keptOff, "deleted for good: not uploaded again")
    #expect(off(.untrashed) == .backedUp && off(.locked) == .backedUpNotCheckable && off(.untrashed, video: true) == .waiting)
    #expect(off(.none, .accepted) == .confirming && off(.none, .keptDuplicate) == .keptAsDuplicate)
  }

  @Test func whatOthersShareIsLeftOutOnlyWhileTheServerHasNothingOfTheUsersOwn() {
    for copy in ServerCopy.allCases {
      for journal in JournalFact.allCases {
        for supported in [false, true] {
          for hash in PhotoHash.allCases {
            for keptOff in [false, true] {
              for motion in [MotionFact.none, .unreadable, .left] {
                var facts = PhotoFacts(
                  copy: copy, journal: journal, isSupported: supported, hash: hash, isKeptOff: keptOff, motion: motion)
                let before = facts.standing
                facts.isShared = true
                let isLeftOut = copy == .none && journal == .none && supported
                #expect(facts.standing == (isLeftOut ? .shared : before), "\(facts)")
              }
            }
          }
        }
      }
    }
  }

  @Test func inEveryCombinationOnlyWhatTheServerHasIsBackedUpAndOnlyWhatItHasInNoFormIsUploaded() {
    for copy in ServerCopy.allCases {
      for journal in JournalFact.allCases {
        for video in [false, true] {
          for supported in [false, true] {
            for hash in PhotoHash.allCases {
              let standing = PhotoFacts(copy: copy, lacksVideo: video, journal: journal, isSupported: supported, hash: hash)
                .standing
              let isBackedUp = standing == .backedUp || standing == .backedUpNotCheckable
              #expect(isBackedUp == ((copy == .untrashed || copy == .locked) && !video))
              let isRepaired = (copy == .untrashed || copy == .locked) && video
              #expect((standing == .waiting) == (copy == .none && journal == .none && supported && hash != .unreadable || isRepaired))
            }
          }
        }
      }
    }
  }

  @Test func whatTheJournalSaysOfAnAnswer() {
    func fact(_ relation: Relation, _ trashed: Bool) -> JournalFact {
      Accepted(
        sha1: Data(), id: .init(high: 0, low: 0), relation: relation, isTrashed: trashed, acceptedAt: 0, syncedAt: nil,
        absentAt: nil
      ).fact
    }
    #expect(fact(.same, false) == .accepted && fact(.unknown, false) == .accepted)
    #expect(fact(.same, true) == .accepted && fact(.unknown, true) == .accepted, "what sync says of it comes first anyway")
    #expect(fact(.other, false) == .keptDuplicate && fact(.other, true) == .trashedDuplicate)
  }

  @Test func whyOneWaits() {
    let version = DeviceVersion(adjustedAt: nil, createdAt: 0, width: nil, height: nil, resourceName: "")
    func reason(
      _ error: UploadError? = nil, hash: PhotoHash = .hashed, inCloud: Bool = false, room: Bool = false, space: Bool = false,
      video: Bool = false
    ) -> PhotoReason {
      let item = BackupItem(
        row: RowKey(low: 1), device: DeviceKey("d"), task: .upload, name: "", sha1: nil, pairedSha1: nil, previousSha1: nil,
        version: version,
        isLivePhoto: false, inCloud: inCloud, type: .image, isInherited: false
      )
      let attempt = error.map {
        Attempt(
          device: DeviceKey("d"), version: version, sha1: nil, phase: .failed, tries: 1, changes: 0, failedAt: 0, nextAt: 9,
          error: $0, detail: "said")
      }
      return photoReason(
        SelectedPhoto(item: item, copy: video ? .untrashed : .none, lacksVideo: video, isSupported: true, hash: hash), attempt,
        hasNoRoom: room,
        hasNoSpace: space
      )
    }
    #expect(reason() == .next)
    #expect(reason(hash: .pending) == .hashing)
    #expect(reason(hash: .unreadable) == .unreadable)
    #expect(reason(hash: .pending, inCloud: true) == .inCloud && reason(inCloud: true) == .inCloud)
    #expect(reason(hash: .pending, inCloud: true, space: true) == .noSpace)
    #expect(reason(room: true) == .noRoom)
    #expect(reason(.changed) == .changed(retryAt: 9) && reason(.gone) == .changed(retryAt: 9))
    #expect(reason(.unreadable) == .unreadable && reason(.cloud) == .cloud(retryAt: 9))
    #expect(reason(.tooLarge) == .tooLarge(retryAt: 9) && reason(.failed) == .failed(retryAt: 9))
    #expect(reason(.rejected) == .rejected(message: "said", retryAt: 9))
    #expect(reason(video: true) == .video && reason(inCloud: true, space: true, video: true) == .video)
    #expect(reason(.rejected, video: true) == .rejected(message: "said", retryAt: 9) && reason(room: true, video: true) == .noRoom)
  }

  @Test func whatAnIdHasToDoWithTheBytes() {
    let session = Session(account: AccountKey(userId: .number(1), local: ""), generation: 1)
    let bytes = Data([1]), others = Data([2])
    func relation(_ owner: RemoteId?, _ has: Data?, trashed: Bool = false) -> (Relation, Bool) {
      Settler.relation(session, bytes, owner, has, trashed)
    }
    #expect(relation(.number(1), bytes) == (.same, false) && relation(.number(1), bytes, trashed: true) == (.same, true))
    #expect(relation(.number(1), others) == (.other, false) && relation(.number(1), others, trashed: true) == (.other, true))
    // Somebody else's, whatever it has, and what nobody can look at, says nothing.
    for (owner, has) in [(RemoteId.number(2), bytes), (.number(2), others)] { #expect(relation(owner, has) == (.unknown, false)) }
    #expect(relation(nil, bytes) == (.unknown, false) && relation(.number(1), nil, trashed: true) == (.unknown, true))
  }

  // Reasons

  private static let everything: [(BackupReason, @Sendable (inout GateFacts) -> Void)] = [
    (.signedOut, { $0.signedIn = .no }), (.signedOutByServer, { $0.signedIn = .endedByServer }), (.off, { $0.isOn = false }),
    (.noPhotoAccess, { $0.access = .denied }), (.deviceFull, { $0.isJournalWritable = false }),
    (.localNetworkNotAllowed, { $0.link = ServerLink(address: "", localNetworkDenied: true) }),
    (.networkNotApproved, { $0.link = ServerLink(address: "", unverifiedNetwork: UnverifiedNetwork("x")) }),
    (.offline, { $0.network.isConnected = false }), (.notThisServer, { $0.link = ServerLink(address: "", notThisServer: true) }),
    (.serverUnreachable, { $0.link = ServerLink(address: "", state: .unreachable) }), (.cannotReadServer, { $0.isHeld = true }),
    (.checking, { $0.isChecking = true }), (.serverTrouble, { $0.hasServerTrouble = true }),
    (.quotaFull, { $0.isQuotaFull = true }),
    (.noWiFi, { $0.network.isCellular = true }),
  ]

  @Test func everyReasonIsCovered() { #expect(Set(Self.everything.map(\.0)) == Set(BackupReason.allCases) ) }

  @Test func nothingIsInTheWayWhenNothingIs() {
    for kind in UploadKind.allCases { #expect(GateFacts().reason(kind) == nil) }
  }

  @Test func everyReasonForEachKindOfUpload() {
    let onlyAutomatic: Set<BackupReason> = [.off, .cannotReadServer, .checking, .noWiFi]
    for (reason, change) in Self.everything {
      var facts = GateFacts()
      change(&facts)
      for type in [DeviceAssetType.image, .video] {
        #expect(facts.reason(.automatic, type) == reason)
        #expect(facts.reason(.manual, type) == (onlyAutomatic.contains(reason) ? nil : reason), "\(reason)")
      }
    }
  }

  @Test func ofAnyTwoTheOneThatHasToBePutRightFirst() {
    for (i, first) in Self.everything.enumerated() {
      for second in Self.everything.dropFirst(i + 1) {
        var facts = GateFacts()
        second.1(&facts)
        first.1(&facts)
        // Two of the link: the one set last replaced the other.
        if facts.link != nil,
          [.localNetworkNotAllowed, .networkNotApproved, .notThisServer, .serverUnreachable].contains(second.0)
        {
          continue
        }
        if first.0 == .signedOut, second.0 == .signedOutByServer { continue }
        #expect(facts.reason(.automatic, .image) == first.0, "\(first.0) before \(second.0)")
      }
    }
  }

  @Test func limitedAccessUploadsWhatItSees() {
    var facts = GateFacts()
    facts.access = .limited
    #expect(facts.reason(.automatic) == nil)
    for access in [PhotoAccess.notAsked, .denied, .restricted] {
      facts.access = access
      #expect(facts.reason(.automatic) == .noPhotoAccess)
    }
  }

  @Test func cellularIsAllowedForPhotosAndForVideosApart() {
    for (photos, videos) in [(false, false), (true, false), (false, true), (true, true)] {
      var facts = GateFacts()
      facts.network = DeviceNetwork(isCellular: true)
      facts.rules = NetworkRules(photosOnCellular: photos, videosOnCellular: videos)
      #expect(facts.reason(.automatic, .image) == (photos ? nil : .noWiFi))
      #expect(facts.reason(.automatic, .video) == (videos ? nil : .noWiFi))
      #expect(facts.reason(.automatic) == (photos || videos ? nil : .noWiFi))
      #expect(facts.reason(.manual) == nil)
    }
  }

  /// Wi-Fi means not cellular, not expensive and not constrained.
  @Test(arguments: [
    DeviceNetwork(isCellular: true), DeviceNetwork(isExpensive: true), DeviceNetwork(isConstrained: true),
    DeviceNetwork(isCellular: true, isExpensive: true, isConstrained: true),
  ])
  func aNetworkThatCostsIsNoWiFi(_ network: DeviceNetwork) {
    #expect(!network.isFree && !NetworkRules().allow(.image, on: network) && !NetworkRules().allow(.video, on: network))
    let all = NetworkRules(photosOnCellular: true, videosOnCellular: true)
    #expect(all.allow(.image, on: network) && all.allow(.video, on: network))
  }

  // Backoff

  @Test func thePauseGrowsFromFiveSecondsToADay() {
    #expect([1, 2, 3, 4].map { Backoff.wait($0) } == [5_000, 20_000, 80_000, 320_000])
    #expect(Backoff.wait(0) == 5_000 && Backoff.wait(-5) == 5_000)
    for tries in [9, 20, 1000, Int.max] { #expect(Backoff.wait(tries) == Backoff.longest) }
    #expect(
      Backoff.wait(1, from: Backoff.rejected) == Backoff.rejected && Backoff.wait(2, from: Backoff.rejected) == Backoff.longest)
  }

  @Test func aClockThatWasChangedStallsNothing() {
    #expect(!Backoff.isDue(1_000, failedAt: 1_000, nextAt: 6_000) && Backoff.isDue(6_000, failedAt: 1_000, nextAt: 6_000))
    #expect(Backoff.isDue(500, failedAt: 1_000, nextAt: 6_000), "set back to before the failure")
    #expect(Backoff.isDue(1_000, failedAt: 1_000, nextAt: 1_000 + Backoff.longest + 1), "it was far ahead then")
    #expect(!Backoff.isDue(1_000, failedAt: 1_000, nextAt: 1_000 + Backoff.longest))
  }

  // The sentence

  private func totals(_ change: (inout BackupTotals) -> Void) -> BackupTotals {
    var totals = BackupTotals()
    change(&totals)
    return totals
  }

  private func sentence(
    _ totals: BackupTotals?, reason: BackupReason? = nil, photos: BackupReason? = nil, videos: BackupReason? = nil,
    uploading: Bool = false,
    picked: Bool = false, selection: Bool = true
  ) -> BackupSentence {
    backupSentence(
      reason: reason, photos: photos, videos: videos, totals: totals, isUploading: uploading, onlyPicked: picked,
      hasSelection: selection
    )
  }

  @Test func oneTrueSentence() {
    let done = totals { ($0.total, $0.backedUp) = (9, 9) }
    #expect(sentence(done) == .backedUp(9, onlyPicked: false))
    #expect(sentence(done, picked: true) == .backedUp(9, onlyPicked: true))
    #expect(sentence(done, reason: .offline) == .backedUp(9, onlyPicked: false), "nothing is left, whatever is in the way")
    #expect(sentence(done, selection: false) == .noAlbumSelected)
    #expect(sentence(nil) == .blocked(.checking) && sentence(nil, reason: .offline) == .blocked(.offline))
    for reason in [BackupReason.off, .signedOut, .signedOutByServer, .noPhotoAccess, .cannotReadServer] {
      #expect(sentence(done, reason: reason) == .blocked(reason), "what is believed may be old")
    }
    let waiting = totals { ($0.total, $0.waiting) = (9, 3) }
    #expect(sentence(waiting) == .waiting(left: 3, reason: nil))
    #expect(sentence(waiting, uploading: true) == .uploading(left: 3))
    #expect(sentence(waiting, reason: .noWiFi) == .waiting(left: 3, reason: .noWiFi))
    #expect(sentence(waiting, videos: .noWiFi) == .waiting(left: 3, reason: .noWiFi))
    #expect(sentence(totals { ($0.waiting, $0.failing) = (2, [.rejected: 1, .tooLarge: 1]) }) == .failed(2))
    #expect(sentence(totals { ($0.waiting, $0.failing) = (3, [.rejected: 1]) }) == .waiting(left: 3, reason: nil))
    #expect(sentence(totals { ($0.backedUp, $0.confirming) = (8, 1) }) == .confirming(1))
    #expect(sentence(totals { ($0.backedUp, $0.unreadable) = (8, 1) }) == .attention(1))
    #expect(sentence(totals { ($0.backedUp, $0.inServerTrash) = (8, 1) }) == .attention(1))
  }

  @Test func itNeverSaysBackedUpOfWhatIsNot() {
    let keys: [WritableKeyPath<BackupTotals, Int>] = [\.inServerTrash, \.confirming, \.waiting, \.unreadable]
    for key in keys {
      var totals = BackupTotals()
      totals.backedUp = 100
      totals[keyPath: key] = 1
      if case .backedUp = sentence(totals) { Issue.record("\(key)") }
    }
  }
}
