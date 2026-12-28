import CoreAPI
import CoreModel
import Foundation
import GalleryStrings
import Synchronization
import Testing
import UITimeline
@testable import FeatureSharing

/// What the pages of 26 to 28 do with the server and without it: nothing claims success before the server, a refusal leaves
/// everything as it was and keeps what was typed, nothing is asked offline, read-only mode offers nothing.
@MainActor struct SharingModelTests {
  /// Every server of sharing in one, answering as told. `held` makes calls wait until `release`.
  final class Server: SharedLinksServer, PartnersServer, SyncedPartners, ActivitiesServer {
    struct State {
      var links: [SharedLink] = []
      var refuse: AppError?
      var calls: [String] = []
      var synced = Partners()
      var users: [SharingUser] = []
      var activities: [Activity] = []
      var made = 0
    }
    let state = Mutex(State())
    let held: Bool
    let gate: AsyncStream<Void>
    let open: AsyncStream<Void>.Continuation

    init(held: Bool = false) {
      self.held = held
      (gate, open) = AsyncStream<Void>.makeStream()
    }

    func release() { open.yield() }
    var calls: [String] { state.withLock { $0.calls } }
    func refuse(_ e: AppError?) { state.withLock { $0.refuse = e } }

    private func call(_ name: String) async throws {
      state.withLock { $0.calls.append(name) }
      if held { for await _ in gate { break } }
      if let e = state.withLock({ $0.refuse }) { throw e }
    }

    func links() async throws -> [SharedLink] {
      try await call("links")
      return state.withLock { $0.links }
    }
    func create(_ draft: LinkDraft) async throws -> SharedLink {
      try await call("create \(draft.assets.count) \(draft.space != nil)")
      return state.withLock {
        $0.made += 1
        return SharedLink(id: RemoteId(high: 77, low: UInt64($0.made)), key: "key\($0.made)", options: draft.options)
      }
    }
    func edit(_ link: SharedLink, from: LinkOptions, to: LinkOptions) async throws -> SharedLink {
      try await call("edit \(from.description)>\(to.description)")
      var l = link
      l.options = to
      return l
    }
    func delete(_ link: RemoteId) async throws { try await call("delete") }
    func users() async throws -> [SharingUser] {
      try await call("users")
      return state.withLock { $0.users }
    }
    func add(_ user: RemoteId) async throws { try await call("add") }
    func remove(_ user: RemoteId) async throws { try await call("remove") }
    func show(_ user: RemoteId, inTimeline: Bool) async throws { try await call("show \(inTimeline)") }
    func partners(of viewer: RemoteId) async throws -> Partners { state.withLock { $0.synced } }
    func activities(of album: RemoteId, asset: RemoteId?) async throws -> [Activity] {
      try await call("activities \(asset == nil ? "album" : "photo")")
      return state.withLock { s in s.activities.filter { asset == nil || $0.asset == asset } }
    }
    func comment(_ album: RemoteId, asset: RemoteId?, text: String) async throws -> Activity? {
      try await call("comment \(text)")
      return state.withLock {
        $0.made += 1
        return Activity(id: RemoteId(high: 88, low: UInt64($0.made)), album: album, asset: asset, kind: .comment, text: text, user: SharingModelTests.me)
      }
    }
    func like(_ album: RemoteId, asset: RemoteId?) async throws -> Activity? {
      try await call("like")
      return state.withLock {
        $0.made += 1
        return Activity(id: RemoteId(high: 88, low: UInt64($0.made)), album: album, asset: asset, kind: .like, user: SharingModelTests.me)
      }
    }
    func removeActivity(_ id: RemoteId) async throws { try await call("remove activity") }
  }

  nonisolated static let me = SharingUser(id: RemoteId(high: 1, low: 1), name: "Me")
  nonisolated static let ben = SharingUser(id: RemoteId(high: 2, low: 2), name: "Ben")
  nonisolated static let eve = SharingUser(id: RemoteId(high: 3, low: 3), name: "eve")
  static let album = RemoteId(high: 9, low: 9)
  static let photo = RemoteId(high: 10, low: 10)

  final class Flags {
    var offline = false
    var readOnly = false
    var knows = true
    var copied: [String] = []
    var refreshed = 0
    var changed = 0
    var domain: String?
  }

  func book(_ server: Server, _ f: Flags = Flags()) -> SharingBook {
    var s = SharingServices(
      links: server, partners: server, synced: server, activities: server, strings: StringCatalog.shared.strings(.english))
    s.user = { Self.me.id }
    s.isOffline = { f.offline }
    s.isReadOnly = { f.readOnly }
    s.knowsSpaceLinks = { f.knows }
    s.serverAddress = { "https://photos.test" }
    s.externalDomain = { f.domain }
    s.refreshFacts = {
      f.refreshed += 1
      f.domain = "https://links.test"
    }
    s.copy = { f.copied.append($0) }
    s.now = { 1_800_000_000_000 }
    let b = SharingBook(s)
    b.hooks.partnersChanged = { f.changed += 1 }
    return b
  }

  func settle(_ done: () -> Bool) async {
    for _ in 0..<400 where !done() { await Task.yield() }
  }

  static func row(_ n: UInt64, owner: RemoteId?) -> ViewerRow {
    var r = ViewerRow(ref: AssetRef(row: RowKey(low: Int64(n)), remote: RemoteId(high: 5, low: n))!, createdAt: 0)
    r.owner = owner
    return r
  }

  // MARK: Links

  @Test func aLinkIsInTheListOnlyOnceTheServerMadeItAndItsAddressIsTheNewDomainsAndCopied() async {
    let server = Server(held: true), f = Flags()
    let b = book(server, f)
    let model = try! #require(SharingEntries.link(b, rows: [Self.row(1, owner: Self.me.id)]))
    model.change(LinkOptions(description: " Summer ", slug: " s "))
    let task = Task { await model.create() }
    await settle { server.calls.count == 1 }
    // A tap too many makes one link.
    await model.create()
    #expect(model.isBusy && model.made == nil && b.links.value == nil, "nothing before the server")
    server.release()
    await task.value
    #expect(server.calls == ["create 1 false"])
    #expect(b.links.value?.map(\.key) == ["key1"])
    #expect(b.links.value?.first?.options.description == "Summer" && b.links.value?.first?.options.slug == "s")
    #expect(f.refreshed == 1, "the domain of links may be new")
    #expect(model.made == "https://links.test/s/s" && f.copied == ["https://links.test/s/s"])
  }

  @Test func aRefusalSaysSoAndKeepsWhatWasTypedAndATakenAddressIsMarkedAtItsField() async {
    let server = Server(), f = Flags()
    server.refuse(.validation("Failed to save shared link"))
    let b = book(server, f)
    let model = NewLinkModel(b, draft: LinkDraft(assets: [Self.photo]))
    model.change(LinkOptions(password: "secret", slug: "taken"))
    await model.create()
    #expect(model.slugTaken && model.options.password == "secret" && model.made == nil && b.links.value == nil && f.copied.isEmpty)
    model.change(LinkOptions(password: "secret", slug: "other"))
    #expect(!model.slugTaken, "until it is changed")
  }

  @Test func withoutTheServerNothingIsMadeOrRead() async {
    let server = Server(), f = Flags()
    f.offline = true
    let b = book(server, f)
    let model = NewLinkModel(b, draft: LinkDraft(assets: [Self.photo]))
    #expect(model.access == .disabled(.offline) && !model.canCreate)
    await model.create()
    b.refreshLinks()
    #expect(server.calls.isEmpty && b.links.isMissing && b.links.error.map { "\($0)" } == "offline")
  }

  /// Below the pages too: whatever asks the book offline, nothing is sent and nothing kept to send later.
  @Test func theBookSendsNothingWithoutTheServer() async {
    let server = Server(), f = Flags()
    f.offline = true
    let b = book(server, f)
    let place = ActivityPlace(album: Self.album, member: .owner, isActivityEnabled: true)
    let link = SharedLink(id: Self.photo, key: "k")
    #expect(await b.create(LinkDraft(assets: [Self.photo])).error.map { "\($0)" } == "offline")
    #expect(await b.edit(link, from: LinkOptions(), to: LinkOptions(description: "x")).error.map { "\($0)" } == "offline")
    #expect(await b.delete(Self.photo).map { "\($0)" } == "offline")
    #expect(await b.addPartner(Self.ben) != nil)
    #expect(await b.removePartner(Self.ben.id) != nil)
    #expect(await b.show(Self.eve.id, inTimeline: true) != nil)
    #expect(await b.comment(place, "x") != nil)
    #expect(await b.like(place) != nil)
    #expect(await b.remove(Activity(id: Self.photo, album: Self.album, kind: .like)) != nil)
    f.offline = false
    #expect(server.calls.isEmpty && f.changed == 0)
  }

  @Test func whatWasReadStaysWithoutTheServer() async {
    let server = Server(), f = Flags()
    server.state.withLock { $0.links = [SharedLink(id: Self.photo, key: "k")] }
    let b = book(server, f)
    b.refreshLinks()
    await settle { b.links.value != nil }
    f.offline = true
    b.refreshLinks()
    #expect(b.links.isStale && b.links.value?.count == 1 && b.links.readAt == 1_800_000_000_000)
  }

  @Test func inReadOnlyModeNothingIsOffered() {
    let server = Server(), f = Flags()
    f.readOnly = true
    let b = book(server, f)
    #expect(SharingEntries.link(b, rows: [Self.row(1, owner: Self.me.id)]) == nil)
    #expect(SharingEntries.link(b, album: Self.album, member: .owner) == nil)
    #expect(EditLinkModel(b, id: Self.photo).access == .hidden)
    #expect(PartnersModel(b).access == .hidden)
  }

  @Test func fromASpaceItsEditorsCoverOthersPhotosAndSayHowManyItsViewersDoNot() {
    let server = Server(), b = book(server)
    let rows = [Self.row(1, owner: Self.ben.id), Self.row(2, owner: Self.me.id)]
    let space = RemoteId(high: 4, low: 4)
    let editor = try! #require(SharingEntries.link(b, rows: rows, space: space, spaceRole: .editor))
    #expect(editor.draft.space == space && editor.draft.contributed == 1 && editor.draft.assets.first == RemoteId(high: 5, low: 2))
    #expect(editor.warning == .contributed(1))
    let viewer = try! #require(SharingEntries.link(b, rows: rows, space: space, spaceRole: .viewer))
    #expect(viewer.draft.space == nil && viewer.warning == nil)
    #expect(SharingEntries.link(b, rows: [ViewerRow(ref: AssetRef(row: RowKey(low: 3), device: DeviceKey("d"))!, createdAt: 0)]) == nil)
  }

  @Test func anAlbumsLinkIsItsOwnersAndAnEditorsOfItsSpace() {
    let b = book(Server())
    #expect(SharingEntries.link(b, album: Self.album, member: .owner) != nil)
    #expect(SharingEntries.link(b, album: Self.album, member: .editor) == nil)
    #expect(SharingEntries.link(b, album: Self.album, member: nil, space: Self.photo, spaceRole: .editor)?.draft.space == Self.photo)
    #expect(SharingEntries.link(b, album: Self.album, member: nil, space: Self.photo, spaceRole: .viewer) == nil)
  }

  @Test func anEditSendsWhatDiffersFromWhatThePageBeganWithAndARefusalKeepsIt() async {
    let server = Server()
    server.state.withLock { $0.links = [SharedLink(id: Self.photo, key: "k", options: LinkOptions(description: "old"))] }
    let b = book(server)
    b.refreshLinks()
    await settle { b.links.value != nil }
    let model = EditLinkModel(b, id: Self.photo)
    model.appear()
    model.change(LinkOptions(description: "new"))
    server.refuse(.unreachable)
    await model.save()
    #expect(!model.isDone && model.options.description == "new" && b.links.value?.first?.options.description == "old")
    server.refuse(nil)
    await model.save()
    #expect(model.isDone && b.links.value?.first?.options.description == "new")
    #expect(server.calls.filter { $0.hasPrefix("edit") } == ["edit old>new", "edit old>new"])
  }

  @Test func aDeletedLinkLeavesTheListOnlyWhenTheServerDeletedIt() async {
    let server = Server(held: true)
    server.state.withLock { $0.links = [SharedLink(id: Self.photo, key: "k")] }
    let b = book(server)
    b.refreshLinks()
    server.release()
    await settle { b.links.value != nil }
    let model = EditLinkModel(b, id: Self.photo)
    let task = Task { await model.delete() }
    await settle { server.calls.count == 2 }
    #expect(b.links.value?.count == 1 && !model.isGone, "not gone while it is deleted here")
    server.release()
    await task.value
    #expect(b.links.value?.isEmpty == true && model.isDone)
  }

  // MARK: Partners

  @Test func aPartnerIsAddedOnceTheServerHasItAndTheShellIsTold() async {
    let server = Server(held: true), f = Flags()
    server.state.withLock { $0.users = [Self.me, Self.eve, Self.ben] }
    let b = book(server, f)
    let model = PartnersModel(b)
    model.appear()
    await settle { b.partners.value != nil }
    let candidates = Task { await model.loadCandidates() }
    await settle { server.calls == ["users"] }
    server.release()
    await candidates.value
    #expect((try? model.candidates?.get())?.map(\.name) == ["Ben", "eve"], "without oneself, by name")
    let adding = Task { await model.add(Self.ben) }
    await settle { server.calls.count == 2 }
    #expect(b.partners.value?.sharedWith.isEmpty == true && f.changed == 0)
    server.release()
    await adding.value
    #expect(b.partners.value?.sharedWith.map(\.user.name) == ["Ben"] && f.changed == 1)
  }

  @Test func aRefusedRemovalLeavesThePartnerAndSaysSo() async {
    let server = Server(), f = Flags()
    server.state.withLock { $0.synced = Partners(sharedWith: [Partner(Self.ben)]) }
    let b = book(server, f)
    let model = PartnersModel(b)
    model.appear()
    await settle { b.partners.value != nil }
    server.refuse(.validation("no"))
    await model.remove(Self.ben.id)
    #expect(b.partners.value?.sharedWith.count == 1 && f.changed == 0 && model.failure == "Unable to remove partner")
    server.refuse(nil)
    await model.remove(Self.ben.id)
    #expect(b.partners.value?.sharedWith.isEmpty == true && f.changed == 1)
  }

  @Test func theTimelineSwitchChangesWhenTheServerTookItAndARefusalRestoresIt() async {
    let server = Server(), f = Flags()
    server.state.withLock { $0.synced = Partners(sharedBy: [Partner(Self.eve, inTimeline: false)]) }
    let b = book(server, f)
    let model = PartnerModel(b, user: Self.eve.id)
    model.appear()
    await settle { model.partner != nil }
    server.refuse(.unreachable)
    await model.show(true)
    #expect(model.partner?.inTimeline == false && f.changed == 0 && model.failure == StringCatalog.shared.strings(.english)(S.sharing_needs_server))
    server.refuse(nil)
    await model.show(true)
    #expect(model.partner?.inTimeline == true && f.changed == 1 && model.failure == nil)
    #expect(PartnerModel(b, user: Self.ben.id).isGone, "one who does not share any more")
  }

  @Test func withoutTheServerPartnersAreThereAndNothingChanges() async {
    let server = Server(), f = Flags()
    server.state.withLock { $0.synced = Partners(sharedBy: [Partner(Self.eve)]) }
    f.offline = true
    let b = book(server, f)
    let model = PartnerModel(b, user: Self.eve.id)
    model.appear()
    await settle { model.partner != nil }
    #expect(model.partner?.user.name == "eve", "the synced rows need no server")
    #expect(model.access == .disabled(.offline))
    await model.show(true)
    #expect(server.calls.isEmpty && model.partner?.inTimeline == false)
  }

  // MARK: Activity

  func place(_ member: AlbumRelation? = .viewer, asset: RemoteId? = nil, enabled: Bool = true) -> ActivityPlace {
    ActivityPlace(album: Self.album, asset: asset, member: member, isActivityEnabled: enabled)
  }

  @Test func aCommentIsSentOnceAndTheBoxEmptiesWhenTheServerHasItButNotWhatWasTypedMeanwhile() async {
    let server = Server(held: true)
    let b = book(server)
    let album = ActivityModel(b, place())
    let photo = ActivityModel(b, place(asset: Self.photo))
    let other = ActivityModel(b, place(asset: RemoteId(high: 11, low: 11)))
    for m in [album, photo, other] { m.appear() }
    for _ in 0..<3 { server.release() }
    await settle { album.said.value != nil && photo.said.value != nil && other.said.value != nil }
    photo.draft = "Lovely"
    let sending = Task { await photo.send() }
    await settle { server.calls.contains("comment Lovely") }
    await photo.send()
    photo.draft = "Lovely, and"
    #expect(album.said.value?.isEmpty == true, "nothing before the server")
    server.release()
    await sending.value
    #expect(server.calls.filter { $0.hasPrefix("comment") }.count == 1)
    #expect(photo.draft == "Lovely, and")
    #expect(album.said.value?.map(\.text) == ["Lovely"] && photo.said.value?.map(\.text) == ["Lovely"])
    #expect(other.said.value?.isEmpty == true, "another photo's is not")
  }

  @Test func aRefusedCommentStaysToBeSentAgain() async {
    let server = Server()
    server.refuse(.validation("Not found or no activity.create access"))
    let model = ActivityModel(book(server), place())
    model.draft = "No"
    await model.send()
    #expect(model.draft == "No" && model.failure == "Unable to add comment")
  }

  @Test func turnedOffThereIsNothingToSayAndEverythingToRead() async {
    let server = Server()
    let model = ActivityModel(book(server), place(enabled: false))
    model.appear()
    await settle { model.said.value != nil }
    model.draft = "x"
    #expect(model.access == .disabled(.turnedOff) && !model.canSend && !model.canLike)
    await model.send()
    await model.toggleLike()
    #expect(server.calls == ["activities album"])
  }

  @Test func aLikeIsGivenAndTakenBackShownWhenTheServerHasIt() async {
    let server = Server(held: true)
    let b = book(server)
    let model = ActivityModel(b, place(asset: Self.photo))
    #expect(!model.canLike, "before it is known what is liked, nothing is")
    model.appear()
    server.release()
    await settle { model.said.value != nil }
    let liking = Task { await model.toggleLike() }
    await settle { server.calls.contains("like") }
    await model.toggleLike()
    #expect(model.liked == nil)
    server.release()
    await liking.value
    #expect(model.liked != nil && server.calls.filter { $0 == "like" }.count == 1)
    let unliking = Task { await model.toggleLike() }
    await settle { server.calls.contains("remove activity") }
    server.release()
    await unliking.value
    #expect(model.liked == nil)
  }

  @Test func onesOwnGoesAndInOnesOwnAlbumEverybodys() {
    let b = book(Server())
    let mine = Activity(id: Self.photo, album: Self.album, kind: .comment, user: Self.me)
    let bens = Activity(id: Self.album, album: Self.album, kind: .comment, user: Self.ben)
    let nobodys = Activity(id: RemoteId(high: 12, low: 12), album: Self.album, kind: .comment)
    let viewer = ActivityModel(b, place(.viewer)), owner = ActivityModel(b, place(.owner))
    #expect(viewer.mayRemove(mine) && !viewer.mayRemove(bens) && !viewer.mayRemove(nobodys))
    #expect(owner.mayRemove(mine) && owner.mayRemove(bens) && owner.mayRemove(nobodys))
  }

  @Test func aSpacesMembersAndThoseOfNoAlbumGetNoActivity() {
    let b = book(Server())
    #expect(SharingEntries.activity(b, album: Self.album, member: nil, isShared: true, isActivityEnabled: true) == nil)
    #expect(SharingEntries.activity(b, album: Self.album, member: .owner, isShared: false, isActivityEnabled: true) == nil)
    #expect(SharingEntries.activity(b, album: Self.album, member: .viewer, isShared: true, isActivityEnabled: false) != nil)
  }

  @Test func theViewersLikeShowsOnlyInASharedAlbumWhereLikesAreWanted() {
    let b = book(Server())
    let row = Self.row(1, owner: Self.ben.id)
    func shows(_ p: ActivityPlace?) -> Bool {
      let items = SharingEntries.viewerItems(b, place: { _ in p })
      let subject = ViewerSubject(key: RowKey(low: 1), row: row, context: ViewerActionContext(.remoteOnly))
      return items.first { $0.id == .action(.likeActivity) }?.shows(subject) == true
    }
    #expect(shows(place(.viewer)))
    #expect(!shows(nil) && !shows(place(nil)) && !shows(place(.viewer, enabled: false)))
    #expect(SharingEntries.viewerItems(b, place: { _ in nil }).map(\.id) == [.action(.likeActivity)])
    #expect(SharingEntries.viewerItems(b, place: { _ in nil }, newLink: { _ in }).map(\.id) == [.action(.likeActivity), .action(.shareLink)])
  }

  /// The lists' searches: a link by the title its row shows or its description, a partner by name or address, in the list's order.
  @Test func linksAndPartnersAreFoundByWhatTheirRowsSay() {
    let text = SharingText(strings: StringCatalog.shared.strings(.english))
    func link(_ n: UInt64, album: String? = nil, _ description: String = "") -> SharedLink {
      SharedLink(
        id: RemoteId(high: 77, low: n), key: "k\(n)", isOfAlbum: album != nil, albumName: album, options: LinkOptions(description: description))
    }
    let links = [link(1, album: "Summer", "for grandma"), link(2, "Garden"), link(3)]
    #expect(text.matching(links, "").count == 3)
    #expect(text.matching(links, "sumer").map(\.id.low) == [1])
    #expect(text.matching(links, "grandma").map(\.id.low) == [1])
    #expect(text.matching(links, "garden").map(\.id.low) == [2])
    let partners = [Partner(SharingUser(id: RemoteId(high: 1, low: 1), name: "Zoë", email: "z@example.com")),
                    Partner(SharingUser(id: RemoteId(high: 1, low: 2), name: "Ben", email: "ben@example.com"))]
    #expect(SharingText.matching(partners, "zoe").map(\.user.name) == ["Zoë"])
    #expect(SharingText.matching(partners, "ben").map(\.user.name) == ["Ben"])
    #expect(SharingText.matching(partners, "").count == 2)
  }
}
