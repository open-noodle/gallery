import Testing
@testable import CoreModel

/// Who may make, change and delete links, share with partners, like and comment (26 to 28): every actor, every operation and
/// every setting that changes the answer, against a table written by hand from the server's rules and Flutter's offers, not from
/// `sharingAccess`.
struct SharingRightsTests {
  enum Actor: String, CaseIterable {
    case albumOwner, albumEditor, albumViewer, partner, spaceOwner, spaceEditor, spaceViewer, linkVisitor, nobody
  }

  static let me = RemoteId(high: 1, low: 1)

  static func facts(_ actor: Actor, readOnly: Bool, online: Bool, activityEnabled: Bool) -> SharingFacts {
    var f = SharingFacts(viewer: me, isOnline: online, isReadOnly: readOnly, isActivityEnabled: activityEnabled)
    switch actor {
    case .albumOwner: f.album = .owner
    case .albumEditor: f.album = .editor
    case .albumViewer: f.album = .viewer
    // Sees the partner's photos, is in no album of theirs and no space.
    case .partner: break
    // A space's members see its albums through the space, and are no album's members by that.
    case .spaceOwner: f.spaceRole = .owner
    case .spaceEditor: f.spaceRole = .editor
    case .spaceViewer: f.spaceRole = .viewer
    case .linkVisitor: f.isLinkVisitor = true
    case .nobody: f.viewer = nil
    }
    return f
  }

  /// What is offered at all, in the order of `columns`. `Y` offered, `.` not.
  ///
  /// - linkPhotos: any account, the server checks each photo (`AssetShare`: owner, album, partner).
  /// - linkAlbum: the album's owner, as Flutter offers it; the server lets editors too (recorded, 009).
  /// - linkSpace: a space's owners and editors (`requireSpaceEditor`).
  /// - edit and delete a link, partners: any account; links listed are one's own.
  /// - like, comment, remove one's own: those the album is shared with (`checkCreateAccess`, album_user only).
  /// - remove another's: the album's owner (`ActivityDelete`).
  static let columns: [SharingOperation] = [
    .linkPhotos, .linkAlbum, .linkSpace, .editLink, .deleteLink, .addPartner, .removePartner, .partnerInTimeline, .like, .comment,
    .removeOwnActivity, .removeOthersActivity,
  ]
  static let table: [Actor: String] = [
    .albumOwner: "YY.YYYYYYYYY",
    .albumEditor: "Y..YYYYYYYY.",
    .albumViewer: "Y..YYYYYYYY.",
    .partner: "Y..YYYYY....",
    .spaceOwner: "Y.YYYYYY....",
    .spaceEditor: "Y.YYYYYY....",
    .spaceViewer: "Y..YYYYY....",
    .linkVisitor: "............",
    .nobody: "............",
  ]

  /// Offered, then: hidden in read-only mode; turned off by the album's owner for likes and comments; disabled offline.
  static func expected(_ actor: Actor, _ op: SharingOperation, readOnly: Bool, online: Bool, activityEnabled: Bool) -> SharingAccess {
    let row = Array(table[actor]!)
    guard row[columns.firstIndex(of: op)!] == "Y", !readOnly else { return .hidden }
    if (op == .like || op == .comment) && !activityEnabled { return .disabled(.turnedOff) }
    return online ? .allowed : .disabled(.offline)
  }

  @Test func everyActorOperationAndSettingAsTheTableSays() {
    #expect(Set(Self.columns) == Set(SharingOperation.allCases), "a new operation needs its column")
    var grid: [String] = []
    for actor in Actor.allCases {
      for op in SharingOperation.allCases {
        for readOnly in [false, true] {
          for online in [true, false] {
            for enabled in [true, false] {
              let got = sharingAccess(op, Self.facts(actor, readOnly: readOnly, online: online, activityEnabled: enabled))
              let want = Self.expected(actor, op, readOnly: readOnly, online: online, activityEnabled: enabled)
              #expect(got == want, "\(actor) \(op) readOnly \(readOnly) online \(online) enabled \(enabled)")
              grid.append("\(got)")
            }
          }
        }
      }
    }
    #expect(grid.count == Actor.allCases.count * SharingOperation.allCases.count * 8)
    // Not vacuous: each answer occurs.
    #expect(Set(grid) == ["hidden", "allowed", "disabled(CoreModel.SharingBlock.offline)", "disabled(CoreModel.SharingBlock.turnedOff)"])
  }

  @Test func eachOperationIsAllowedToSomebodyAndHiddenFromSomebody() {
    for op in SharingOperation.allCases {
      let answers = Actor.allCases.map { sharingAccess(op, Self.facts($0, readOnly: false, online: true, activityEnabled: true)) }
      #expect(answers.contains(.allowed) && answers.contains(.hidden), "\(op)")
    }
  }

  // MARK: Links

  static let day: Int64 = 86_400_000, hour: Int64 = 3_600_000, minute: Int64 = 60_000, now: Int64 = 1_800_000_000_000

  @Test func howLongALinkIsGoodFor() {
    func of(_ left: Int64) -> Expiry { .of(Self.now + left, now: Self.now) }
    #expect(Expiry.of(nil, now: Self.now) == .never)
    #expect(of(0) == .expired && of(-Self.day) == .expired)
    #expect(of(1) == .seconds(1) && of(59_999) == .seconds(59))
    #expect(of(Self.minute) == .minutes(1) && of(Self.hour - 1) == .minutes(59))
    #expect(of(Self.hour) == .hours(1) && of(Self.day - 1) == .hours(23))
    #expect(of(Self.day) == .days(1))
    #expect(of(Self.day + 12 * Self.hour + 59 * Self.minute) == .days(1), "not more than half a day more")
    #expect(of(Self.day + 13 * Self.hour) == .days(2))
    #expect(of(365 * Self.day) == .days(365))
  }

  @Test func theChoicesOfWhenItExpires() {
    #expect(ExpiryPreset.allCases.map { $0.expiresAt(now: Self.now).map { $0 - Self.now } } == [
      nil, 30 * Self.minute, Self.hour, 6 * Self.hour, Self.day, 7 * Self.day, 30 * Self.day, 90 * Self.day, 365 * Self.day,
    ])
    #expect(expiryChosen(Self.now - 1, now: Self.now) == Self.now, "never in the past")
    #expect(expiryChosen(Self.now + 1, now: Self.now) == Self.now + 1)
  }

  @Test func howLongAgo() {
    func of(_ since: Int64) -> Ago { .of(Self.now - since, now: Self.now) }
    #expect(of(-Self.hour) == .now && of(Self.minute - 1) == .now)
    #expect(of(Self.minute) == .minutes(1) && of(Self.hour - 1) == .minutes(59))
    #expect(of(Self.hour) == .hours(1) && of(Self.day) == .days(1) && of(7 * Self.day - 1) == .days(6))
    #expect(of(7 * Self.day) == .date)
  }

  @Test func itsAddressIsTheExternalDomainsWhereThereIsOne() {
    func address(_ slug: String?, _ server: String, _ domain: String?) -> String {
      linkAddress(key: "k", slug: slug, server: server, externalDomain: domain)
    }
    #expect(address(nil, "https://photos.test", nil) == "https://photos.test/share/k")
    #expect(address("", "https://photos.test/", " ") == "https://photos.test/share/k")
    #expect(address(nil, "https://photos.test", "https://links.test/") == "https://links.test/share/k")
    #expect(address("summer", "https://photos.test", "") == "https://photos.test/s/summer")
    #expect(SharedLink(id: Self.me, key: "k", options: LinkOptions(slug: "s")).address(server: "https://x", externalDomain: nil) == "https://x/s/s")
    #expect(address("a\u{202E}b", "https://x", nil) == "https://x/s/ab", "nothing turns the direction of what follows")
  }

  @Test func itHasExpiredWhenItsTimeHasCome() {
    let link = SharedLink(id: Self.me, key: "k", options: LinkOptions(expiresAt: 1000))
    #expect([999, 1000, 1001].map { link.isExpired(now: $0) } == [false, true, true])
    #expect(!SharedLink(id: Self.me, key: "k").isExpired(now: .max))
  }

  @Test func thereIsNoDownloadWithoutMetadata() {
    #expect(LinkOptions(allowDownload: true, showMetadata: false).mayDownload == false)
    #expect(LinkOptions(allowDownload: true, showMetadata: true).mayDownload)
    #expect(LinkOptions(description: " a ", slug: " s ").trimmed == LinkOptions(description: "a", slug: "s"))
  }

  static func id(_ n: UInt64) -> RemoteId { RemoteId(high: 7, low: n) }

  @Test func aLinkIsOfWhatIsOnTheServerAndCountsOthersPhotosLastWhereItCoversThem() {
    let photos: [(id: RemoteId?, owner: RemoteId?)] = [(Self.id(1), Self.id(99)), (Self.id(2), Self.me), (nil, nil)]
    let plain = LinkDraft.of(photos, viewer: Self.me)
    #expect(plain.assets == [Self.id(1), Self.id(2)] && plain.contributed == 0 && plain.space == nil)
    let spaced = LinkDraft.of(photos, viewer: Self.me, space: Self.id(50))
    #expect(spaced.assets == [Self.id(2), Self.id(1)] && spaced.contributed == 1 && spaced.space == Self.id(50))
    #expect(LinkDraft.of([(Self.id(2), Self.me)], viewer: Self.me, space: Self.id(50)).contributed == 0)
  }

  /// `shared_link_edit_consent_test.dart`, and servers that know no such links.
  @Test func whatIsSaidBeforeALinkOfASpaceIsMade() {
    func warning(space: Bool = true, contributed: Int = 0, album: Bool = false, knows: Bool = true, photos: Int = 3) -> LinkWarning? {
      let draft = LinkDraft(
        assets: album ? [] : (0..<photos).map { Self.id(UInt64($0)) }, album: album ? Self.id(80) : nil, space: space ? Self.id(50) : nil,
        contributed: contributed)
      return LinkWarning.of(draft, knowsSpaceLinks: knows)
    }
    #expect(warning(contributed: 3) == .contributed(3))
    #expect(warning() == nil, "all one's own")
    #expect(warning(album: true) == .contributedToAlbum)
    #expect(warning(space: false, contributed: 3) == nil, "outside a space")
    #expect(warning(space: false, album: true) == nil)
    #expect(warning(contributed: 2, knows: false) == .othersLeftOut(2))
    #expect(warning(contributed: 3, knows: false) == .nothingOwned)
    #expect(warning(knows: false) == nil)
    #expect(warning(album: true, knows: false) == nil)
  }

  @Test func theSlugIsTakenOnlyInTheServersWords() {
    #expect(isSlugTaken(.validation("Failed to save shared link")))
    #expect(!isSlugTaken(.validation("Shared link not found")) && !isSlugTaken(nil) && !isSlugTaken(.unreachable))
  }

  @Test func serverTimesBothWays() {
    #expect(serverMillis("2031-02-03T04:05:06Z") == 1_927_857_906_000)
    #expect(serverMillis("2031-02-03T04:05:06.000Z") == 1_927_857_906_000)
    #expect(serverMillis("2031-02-03T05:05:06+01:00") == 1_927_857_906_000)
    #expect(serverMillis("2026-12-01T19:28:38.615875+00:00") == serverMillis("2026-12-01T19:28:38.615Z"))
    #expect(serverMillis("1500-03-01") == -14_826_672_000_000, "Gregorian before 1582")
    #expect(serverMillis("no") == nil && serverMillis("2031-02-30") == nil)
    #expect(serverText(millis: 1_927_857_906_000) == "2031-02-03T04:05:06Z")
    #expect(serverText(millis: 1_927_857_906_007) == "2031-02-03T04:05:06.007Z")
    for at: Int64 in [0, 951_782_400_000, 1_927_857_906_123, 253_402_300_799_999] { #expect(serverMillis(serverText(millis: at)) == at) }
  }

  @Test func whatAServerSaysCannotTurnTheText() {
    #expect(serverLine("a\u{202E}b\u{2066}c\u{0007}d\ne") == "abcde")
    #expect(serverLine("a\nb\u{200F}", lines: true) == "a\nb")
    #expect(serverLine(nil) == "")
  }
}
