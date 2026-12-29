import CoreAPI
import CoreModel
import Foundation
import GalleryStrings
import Testing
@testable import FeatureBackup

/// The one true sentence: which case is said, and that nothing is called backed up that is not.
struct SayTests {
  static let now: Int64 = 1_800_000_000_000

  static func totals(
    total: Int = 10, backedUp: Int = 10, waiting: Int = 0, hashing: Int = 0, inCloud: Int = 0, handed: Int = 0,
    confirming: Int = 0, failing: Int = 0, unreadable: Int = 0, trash: Int = 0, kept: Int = 0, noMotion: Int = 0
  ) -> BackupTotals {
    var totals = BackupTotals()
    totals.total = total
    totals.backedUp = backedUp
    totals.waiting = waiting
    totals.hashing = hashing
    totals.inCloud = inCloud
    totals.handed = handed
    totals.confirming = confirming
    if failing > 0 { totals.failing = [.failed: failing] }
    totals.unreadable = unreadable
    totals.inServerTrash = trash
    totals.keptAsDuplicate = kept
    totals.noMotion = noMotion
    return totals
  }

  static func situation(
    _ totals: BackupTotals?, reason: BackupReason? = nil, photos: BackupReason? = nil, videos: BackupReason? = nil,
    running: [RunningUpload] = [], chosen: Bool = true, onlyPicked: Bool = false, checkedAt: Int64? = now - 60_000,
    indexed: Bool = true, goodAt: Int64? = nil, hashing: HashStatus? = HashStatus(phase: .running)
  ) -> Situation {
    let status = BackupStatus(
      sentence: .blocked(.checking), reason: reason, photos: photos ?? reason, videos: videos ?? reason, totals: totals,
      onlyPicked: onlyPicked, running: running, checkedAt: checkedAt, held: []
    )
    let album = DeviceAlbum(id: "r", name: "Recents", kind: .library, count: 10, selection: chosen ? .selected : .none)
    return Situation(
      status: status, albums: [album], index: IndexStatus(access: .full, phase: .upToDate, completedAt: indexed ? 1 : nil),
      hashing: hashing, report: BackgroundReport(goodAt: goodAt), now: now
    )
  }

  static let sending = RunningUpload(
    device: DeviceKey("a"), row: nil, name: "a.HEIC", kind: .automatic, step: .sending, sent: 50, total: 100)

  static let table: [(String, Situation, Case)] = [
    ("nothing yet", Situation(), .loading),
    ("signed out", situation(nil, reason: .signedOut), .signedOut),
    ("ended", situation(nil, reason: .signedOutByServer), .sessionEnded),
    ("never", situation(totals(), reason: .off, chosen: false), .notSetUp),
    ("off", situation(totals(), reason: .off), .off),
    ("no access", situation(nil, reason: .noPhotoAccess), .noPhotoAccess),
    ("no album", situation(totals(), chosen: false), .nothingChosen),
    ("full", situation(totals(), reason: .deviceFull), .deviceFull),
    ("local network", situation(totals(), reason: .localNetworkNotAllowed), .localNetwork),
    ("new network", situation(totals(), reason: .networkNotApproved), .newNetwork),
    ("away, nothing known", situation(nil, reason: .offline, checkedAt: nil), .away),
    ("away, waiting", situation(totals(backedUp: 8, waiting: 2), reason: .serverUnreachable), .awayWaiting),
    ("away for long", situation(totals(backedUp: 8, waiting: 2), reason: .offline, checkedAt: now - 2 * 86_400_000), .awaySince),
    ("away, all there", situation(totals(), reason: .offline), .awayDone),
    ("other server", situation(totals(), reason: .notThisServer), .wrongServer),
    ("cannot read", situation(totals(), reason: .cannotReadServer), .cannotRead),
    ("checking", situation(nil, reason: .checking), .checking),
    ("not counted", situation(nil), .checking),
    ("looking", situation(totals(), indexed: false), .looking),
    ("index failed", {
      var s = situation(totals())
      s.index = IndexStatus(access: .full, phase: .failed("disk"), completedAt: 1)
      return s
    }(), .indexFailed),
    ("trouble", situation(totals(backedUp: 8, waiting: 2), reason: .serverTrouble), .serverTrouble),
    ("quota", situation(totals(backedUp: 8, waiting: 2), reason: .quotaFull), .quotaFull),
    ("wi-fi", situation(totals(backedUp: 8, waiting: 2), reason: .noWiFi), .wiFi),
    ("videos wait", situation(totals(backedUp: 8, waiting: 2), videos: .noWiFi), .partWiFi),
    ("stale", situation(totals(backedUp: 8, waiting: 2), reason: .noWiFi, goodAt: now - 4 * 86_400_000), .stale),
    ("uploading", situation(totals(backedUp: 8, waiting: 2), running: [sending]), .uploading),
    ("handed", situation(totals(backedUp: 8, waiting: 2, handed: 2)), .handed),
    ("queued", situation(totals(backedUp: 8, waiting: 2)), .queued),
    ("preparing", situation(totals(backedUp: 8, waiting: 2, hashing: 2)), .preparing),
    ("unread", situation(totals(backedUp: 8, waiting: 2, hashing: 2), hashing: HashStatus(phase: .upToDate)), .unread),
    ("in iCloud", situation(totals(backedUp: 8, waiting: 2, inCloud: 2)), .inCloud),
    ("confirming", situation(totals(backedUp: 8, confirming: 2)), .confirming),
    ("failed", situation(totals(backedUp: 8, waiting: 2, failing: 2)), .failed),
    ("unreadable", situation(totals(backedUp: 9, unreadable: 1)), .failed),
    ("no motion", situation(totals(backedUp: 9, noMotion: 1)), .noMotion),
    ("trash", situation(totals(backedUp: 9, trash: 1)), .trashed),
    ("empty", situation(totals(total: 0, backedUp: 0)), .empty),
    ("only picked", situation(totals(), onlyPicked: true), .onlyPicked),
    ("some kept", situation(totals(backedUp: 9, kept: 1)), .some),
    ("all kept", situation(totals(backedUp: 0, kept: 10)), .kept),
    ("done", situation(totals()), .done),
  ]

  @Test(arguments: table)
  func eachCaseIsSaidWhereItApplies(_ name: String, _ s: Situation, _ wanted: Case) {
    #expect(say(s).kind == wanted, "\(name)")
  }

  /// Before backup is on there is one step at a time: the albums, and with one chosen, turning it on.
  @Test func albumsAreChosenBeforeBackupIsTurnedOn() {
    let first = say(Self.situation(Self.totals(), reason: .off, chosen: false))
    #expect(first.kind == .notSetUp && first.remedy == .chooseAlbums)
    let then = say(Self.situation(Self.totals(), reason: .off))
    #expect(then.kind == .off && then.remedy == .turnOn)
  }

  /// Photos in the server's trash were put there by the user: the status is not a warning and has no button of its own; the
  /// one thing to do about them is the card of those still on this device.
  @Test func photosInTheServersTrashAreNoProblem() {
    let said = say(Self.situation(Self.totals(backedUp: 9, trash: 1)))
    #expect(said.kind == .trashed && said.kind.tone == .good && said.remedy == nil)
    #expect(said.safe == 9 && said.count == 1)
    #expect(mark(said) == nil, "no check mark either: they are not backed up")
  }

  @Test func everyCaseIsInTheTable() {
    #expect(Set(Self.table.map(\.2)) == Set(Case.allCases))
  }

  /// Nothing pending, failing or for the user to settle is ever called backed up, nor gets a check mark.
  @Test func nothingIsSaidToBeBackedUpThatIsNot() {
    var checked = 0
    let reasons: [BackupReason?] = [nil] + BackupReason.allCases
    for reason in reasons {
      for waiting in [0, 1] {
        for (confirming, failing, trash, unreadable, handed, noMotion) in [
          (0, 0, 0, 0, 0, 0), (1, 0, 0, 0, 0, 0), (0, 1, 0, 0, 0, 0), (0, 0, 1, 0, 0, 0), (0, 0, 0, 1, 0, 0), (0, 0, 0, 0, 1, 0),
          (0, 0, 0, 0, 0, 1),
        ] {
          let w = max(waiting, failing, handed)
          let totals = Self.totals(
            backedUp: 10 - w - confirming - trash - unreadable - noMotion, waiting: w, handed: handed, confirming: confirming,
            failing: failing, unreadable: unreadable, trash: trash, noMotion: noMotion)
          for running in [[], [Self.sending]] {
            let said = say(Self.situation(totals, reason: reason, running: running))
            let isClean = totals.pending + totals.troubled + trash + totals.noMotion == 0
            if said.kind.isSuccess, said.kind != .onlyPicked { #expect(isClean, "\(reason as Any) \(totals) \(said.kind)") }
            if mark(said) == .done { #expect(isClean, "\(reason as Any) \(totals)") }
            checked += 1
          }
        }
      }
    }
    #expect(checked > 230)
  }

  @Test func progressNeverPassesWhatIsThere() {
    let said = say(Self.situation(Self.totals(backedUp: 8, waiting: 2), running: [Self.sending]))
    #expect(said.progress == 0.85)
    #expect(say(Self.situation(Self.totals(total: 0, backedUp: 0))).progress == nil)
  }

  @Test func theRemedyFitsTheCase() {
    #expect(say(Self.situation(Self.totals(), reason: .off)).remedy == .turnOn)
    #expect(say(Self.situation(Self.totals(backedUp: 8, waiting: 2, failing: 2))).remedy == .seeFailed)
    #expect(say(Self.situation(Self.totals(backedUp: 8, waiting: 2), reason: .noWiFi)).remedy == .options)
    #expect(say(Self.situation(Self.totals(backedUp: 8, waiting: 2))).remedy == .backUpNow)
    #expect(say(Self.situation(Self.totals())).remedy == nil)
  }

  // Problems

  @Test func problemsSayWhatTheDeviceDoesBesideTheSentence() {
    let fine = Self.situation(Self.totals())
    #expect(problemsOf(fine, SystemFacts()).isEmpty)
    #expect(problemsOf(fine, SystemFacts(backgroundRefresh: false, lowPower: true, notices: .denied)) == [
      .backgroundRefresh, .lowPower, .notices,
    ])
    #expect(problemsOf(Self.situation(nil, reason: .signedOut), SystemFacts(lowPower: true)) == [.signedOut])
    #expect(problemsOf(Self.situation(nil, reason: .noPhotoAccess), SystemFacts()) == [.noPhotos])
    #expect(problemsOf(Self.situation(Self.totals(), onlyPicked: true), SystemFacts()) == [.onlyPicked])
    #expect(problemsOf(Self.situation(Self.totals(backedUp: 8, waiting: 2), reason: .quotaFull), SystemFacts()) == [.quota])
    let since = Self.situation(Self.totals(backedUp: 8, waiting: 2), reason: .serverUnreachable, checkedAt: Self.now - 2 * 86_400_000)
    #expect(problemsOf(since, SystemFacts()) == [.server])
    #expect(problemsOf(Self.situation(Self.totals(), reason: .off), SystemFacts(lowPower: true)).isEmpty, "off: it is not in the way")
  }

  // Words

  static let locales = ["en", "de", "fr", "it", "nl", "pl", "es", "ru", "zh-Hans", "zh-Hant"]

  /// Every case and problem has its words in each of the nine locales, with nothing left as a placeholder.
  @Test(arguments: locales)
  func everyCaseHasWords(_ tag: String) {
    let tr = StringCatalog.shared.strings(AppLocale(tag))
    for (_, s, kind) in Self.table where kind != .loading {
      let said = say(s)
      let all = [tr.sentence(said, Self.now), tr.detail(said, Self.now, carriesOn: true) ?? ""]
      for text in all { #expect(!text.contains("{") && !text.contains("?") || text.contains("?") == false, "\(tag) \(kind)") }
      #expect(!all[0].isEmpty, "\(tag) \(kind)")
    }
    for problem in Problem.allCases {
      let words = tr.words(problem, Self.situation(Self.totals()))
      #expect(!words.title.isEmpty && !words.text.contains("{"), "\(tag) \(problem)")
    }
    for reason: PhotoReason in [.next, .video, .hashing, .inCloud, .noSpace, .unreadable, .changed(retryAt: 0), .cloud(retryAt: 0),
                                .tooLarge(retryAt: 0), .noRoom, .rejected(message: "No", retryAt: 0), .failed(retryAt: 0)] {
      #expect(!tr.short(reason).isEmpty, "\(tag) \(reason)")
    }
  }

  /// The words that are iOS's own are translated, not English, in the nine.
  @Test(arguments: locales.dropFirst())
  func iOSWordsAreTranslated(_ tag: String) {
    let tr = StringCatalog.shared.strings(AppLocale(tag)), en = StringCatalog.shared.strings(.english)
    for key in [S.backup_say_device_never, S.backup_detail_handed, S.backup_problem_refresh, S.backup_why_in_cloud] {
      #expect(tr(key) != en(key), "\(tag)")
    }
    #expect(tr.count(S.backup_say_wifi, 3) != en.count(S.backup_say_wifi, 3))
  }

  @Test func theSentenceCountsAndNamesTheMoment() {
    let tr = StringCatalog.shared.strings(.english)
    #expect(tr.sentence(say(Self.situation(Self.totals(backedUp: 8, waiting: 2), reason: .noWiFi)), Self.now)
      == "2 photos are waiting for Wi-Fi")
    #expect(tr.sentence(say(Self.situation(Self.totals())), Self.now) == "All 10 photos are backed up")
    let stale = say(Self.situation(Self.totals(backedUp: 8, waiting: 2), reason: .noWiFi, goodAt: Self.now - 4 * 86_400_000))
    #expect(tr.sentence(stale, Self.now) == "Backup has not finished for 4 days")
    #expect(tr.detail(stale, Self.now, carriesOn: true) == "2 photos are waiting for Wi-Fi")
  }

  // Groups

  @Test func everyPhotoThatIsNotBackedUpIsInOneGroup() {
    func photo(_ standing: PhotoStanding, _ reason: PhotoReason?) -> StandingPhoto {
      StandingPhoto(device: DeviceKey("a"), row: RowKey(low: 1), name: "a", createdAt: 0, sha1: nil, standing: standing, reason: reason)
    }
    #expect(BackupGroup.of(photo(.backedUp, nil)) == nil)
    #expect(BackupGroup.of(photo(.waiting, .next)) == .waiting)
    #expect(BackupGroup.of(photo(.waiting, .inCloud)) == .inCloud)
    #expect(BackupGroup.of(photo(.waiting, .failed(retryAt: 1))) == .failed)
    #expect(BackupGroup.of(photo(.unreadable, nil)) == .failed)
    #expect(BackupGroup.of(photo(.confirming, nil)) == .confirming)
    #expect(BackupGroup.of(photo(.keptAsDuplicate, nil)) == .kept)
    #expect(BackupGroup.of(photo(.inServerTrash, nil)) == .trash)
    #expect(BackupGroup.of(photo(.waiting, .video)) == .waiting, "a Live Photo's video is on its way, nothing to decide")
    #expect(BackupGroup.of(photo(.notSupported, nil)) == .unsupported)
    #expect(BackupGroup.of(photo(.shared, nil)) == .shared)
    var totals = Self.totals(backedUp: 4, waiting: 5, inCloud: 2, failing: 1)
    totals.shared = 3
    #expect(BackupGroup.allCases.map { count($0, totals) } == [1, 2, 2, 0, 0, 0, 0, 3, 0])
  }
}
