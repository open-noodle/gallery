import CoreAPI
import CoreModel
import FeatureActions
@_spi(Bench) import FeatureViewer
import FeatureSharing
import Foundation
import GalleryStrings
import SwiftUI
import Synchronization
import UIDesign
import UIKit
import UIMotion
import UITimeline

/// Shared links, partners and activity (26 to 28) with a server that answers as the launch arguments say: -latency 0.4
/// -refuse 1 -unreachable 1 -offline 1 -readOnly 1 -album 1 (the viewer is in a shared album, so it offers a like)
/// -activityOff 1 -page links|partners|activity.
@MainActor final class Sharing {
  let book: SharingBook
  private weak var presented: UIViewController?
  private let strings: Strings

  static let place = ActivityPlace(album: BenchSharing.album, member: .owner, isActivityEnabled: true, albumName: "Alps")

  init(_ viewing: Viewing, _ acting: Acting?, _ o: Options) {
    strings = viewing.timeline.model.strings
    let d = UserDefaults.standard
    let server = BenchSharing(latency: o.latency, refuse: o.refuse, unreachable: o.unreachable)
    var s = SharingServices(links: server, partners: server, synced: server, activities: server, strings: strings)
    s.user = { BenchSharing.me.id }
    s.isOffline = { o.offline }
    s.isReadOnly = { o.readOnly }
    s.knowsSpaceLinks = { true }
    s.serverAddress = { "https://photos.example" }
    s.externalDomain = { d.string(forKey: "domain") }
    s.copy = { UIPasteboard.general.string = $0 }
    s.feel = { Haptics.shared.play($0) }
    book = SharingBook(s)
    book.hooks.say = { [weak acting] in acting?.toasts.say($0) }
    book.hooks.openPhoto = { [weak acting] asset, _ in acting?.toasts.say("Open \(asset)") }
    book.hooks.partnersChanged = { [weak acting] in acting?.toasts.say("Sync") }
    register(viewing, acting, album: d.bool(forKey: "album"), activityOff: d.bool(forKey: "activityOff"))
  }

  /// What the app would do: the viewer's like and link, the selection's link.
  private func register(_ viewing: Viewing, _ acting: Acting?, album: Bool, activityOff: Bool) {
    let s = viewing.services!, book = book
    var place = Self.place
    place.isActivityEnabled = !activityOff
    let shown = place
    s.items += SharingEntries.viewerItems(book, place: { _ in album ? shown : nil }) { [weak self] model in self?.present(model) }
    let context = s.context
    s.context = { row, tile in
      var c = context(row, tile)
      if album { c.album = ViewerActionContext.Album(isShared: true, isActivityEnabled: !activityOff) }
      return c
    }
    acting?.actions.hooks.others[.shareLink] = { [weak self] rows, place, done in
      if let model = SharingEntries.link(book, rows: rows, space: place.role == nil ? nil : BenchSharing.space, spaceRole: place.role) {
        self?.present(model)
      }
      done()
    }
  }

  private func present(_ model: NewLinkModel) {
    guard let window = UIApplication.shared.connectedScenes.compactMap({ ($0 as? UIWindowScene)?.keyWindow }).first else { return }
    var top = window.rootViewController
    while let next = top?.presentedViewController { top = next }
    let host = UIHostingController(
      rootView: NavigationStack { NewLinkPage(model) { [weak self] in self?.presented?.dismiss(animated: true) } }
        .environment(\.strings, strings))
    presented = host
    top?.present(host, animated: true)
  }
}

/// The pages of 26 to 28 as a tab of the bench.
struct SharingStandIn: View {
  let book: SharingBook
  @State private var path: [Page] = []

  enum Page: Hashable {
    case links, link(RemoteId), partners, partner(RemoteId), activity
  }

  var body: some View {
    NavigationStack(path: $path) {
      List {
        NavigationLink("Shared links", value: Page.links)
        NavigationLink("Partners", value: Page.partners)
        NavigationLink("Activity of Alps", value: Page.activity)
      }
      .navigationTitle("Sharing")
      .navigationDestination(for: Page.self) { page in
        switch page {
        case .links: SharedLinksPage(book) { path.append(.link($0)) }
        case let .link(id): EditLinkPage(EditLinkModel(book, id: id)) { path.removeLast() }
        case .partners: PartnersPage(PartnersModel(book))
        case let .partner(id):
          PartnerPage(PartnerModel(book, user: id)) { header in
            ScrollView {
              header
              LazyVGrid(columns: [GridItem(.adaptive(minimum: 90), spacing: 2)], spacing: 2) {
                ForEach(0..<30, id: \.self) { n in
                  Rectangle().fill(Color(hue: Double(n) / 30, saturation: 0.3, brightness: 0.8)).aspectRatio(1, contentMode: .fill)
                }
              }
              .accessibilityLabel("Photos")
            }
          }
        case .activity: ActivityPage(ActivityModel(book, Sharing.place))
        }
      }
    }
    .onAppear {
      book.hooks.openPartner = { path.append(.partner($0.id)) }
      switch UserDefaults.standard.string(forKey: "page") {
      case "links": path = [.links]
      case "partners": path = [.partners]
      case "activity": path = [.activity]
      default: break
      }
    }
  }
}

/// Six links, three partners and a conversation, answered after `latency`.
final class BenchSharing: SharedLinksServer, PartnersServer, SyncedPartners, ActivitiesServer {
  static let me = SharingUser(id: RemoteId(high: 1, low: 1), name: "Pierre", email: "me@example.com")
  static let album = RemoteId(high: 6, low: 6)
  static let space = RemoteId(high: 3, low: 3)
  static let users = ["Ann", "Ben", "Élodie", "Farah", "Iñigo", "Jo"].enumerated().map { n, name in
    SharingUser(id: RemoteId(high: 4, low: UInt64(n + 1)), name: name, email: "\(name.lowercased())@example.com")
  }

  let latency: Double, refuse: Bool, unreachable: Bool
  private let state: Mutex<State>

  struct State {
    var links: [SharedLink]
    var partners: Partners
    var activities: [Activity]
    var next: UInt64 = 100
  }

  init(latency: Double, refuse: Bool, unreachable: Bool) {
    self.latency = latency
    self.refuse = refuse
    self.unreachable = unreachable
    let now = Int64(Date().timeIntervalSince1970 * 1000)
    let links = [
      SharedLink(id: RemoteId(high: 7, low: 1), key: "a1b2c3", isOfAlbum: true, albumName: "Alps", photos: 120,
                 options: LinkOptions(allowUpload: true), createdAt: now),
      SharedLink(id: RemoteId(high: 7, low: 2), key: "d4e5f6", photos: 3,
                 options: LinkOptions(description: "Summer", password: "secret", slug: "summer", expiresAt: now + 3 * 86_400_000)),
      SharedLink(id: RemoteId(high: 7, low: 3), key: "g7h8", photos: 1, options: LinkOptions(allowDownload: false, showMetadata: false)),
      SharedLink(id: RemoteId(high: 7, low: 4), key: "i9j0", photos: 9, options: LinkOptions(description: "Old", expiresAt: now - 1000)),
    ]
    let partners = Partners(
      sharedWith: [Partner(Self.users[0])], sharedBy: [Partner(Self.users[1], inTimeline: true), Partner(Self.users[2])])
    let activities = [
      Activity(id: RemoteId(high: 8, low: 1), album: Self.album, kind: .comment, text: "What a trip!", createdAt: now - 3 * 86_400_000,
               user: Self.users[1]),
      Activity(id: RemoteId(high: 8, low: 2), album: Self.album, asset: RemoteId(high: 5, low: 2), kind: .like, createdAt: now - 7_200_000,
               user: Self.users[0]),
      Activity(id: RemoteId(high: 8, low: 3), album: Self.album, kind: .comment, text: "Thanks for adding these", createdAt: now - 60_000,
               user: Self.me),
    ]
    state = Mutex(State(links: links, partners: partners, activities: activities))
  }

  private func wait(_ change: Bool = false) async throws {
    try await Task.sleep(for: .seconds(latency))
    if unreachable { throw AppError.unreachable }
    if change && refuse { throw AppError.validation("refused") }
  }

  private func id() -> RemoteId { state.withLock { $0.next += 1; return RemoteId(high: 9, low: $0.next) } }

  func links() async throws -> [SharedLink] {
    try await wait()
    return state.withLock { $0.links }
  }

  func create(_ draft: LinkDraft) async throws -> SharedLink {
    try await wait(true)
    let link = SharedLink(
      id: id(), key: "k\(Int.random(in: 1000...9999))", isOfAlbum: draft.album != nil, photos: draft.assets.count,
      thumbnail: draft.assets.first, options: draft.options, createdAt: Int64(Date().timeIntervalSince1970 * 1000))
    state.withLock { $0.links.insert(link, at: 0) }
    return link
  }

  func edit(_ link: SharedLink, from: LinkOptions, to: LinkOptions) async throws -> SharedLink {
    try await wait(true)
    var changed = link
    changed.options = to
    changed.options.allowDownload = to.mayDownload
    state.withLock { s in s.links = s.links.map { $0.id == link.id ? changed : $0 } }
    return changed
  }

  func delete(_ link: RemoteId) async throws {
    try await wait(true)
    state.withLock { $0.links.removeAll { $0.id == link } }
  }

  func users() async throws -> [SharingUser] {
    try await wait()
    return [Self.me] + Self.users
  }

  func add(_ user: RemoteId) async throws { try await wait(true) }
  func remove(_ user: RemoteId) async throws { try await wait(true) }
  func show(_ user: RemoteId, inTimeline: Bool) async throws { try await wait(true) }
  func partners(of viewer: RemoteId) async throws -> Partners { state.withLock { $0.partners } }

  func activities(of album: RemoteId, asset: RemoteId?) async throws -> [Activity] {
    try await wait()
    return state.withLock { s in s.activities.filter { asset == nil || $0.asset == asset } }
  }

  func comment(_ album: RemoteId, asset: RemoteId?, text: String) async throws -> Activity? {
    try await wait(true)
    let one = Activity(
      id: id(), album: album, asset: asset, kind: .comment, text: text, createdAt: Int64(Date().timeIntervalSince1970 * 1000), user: Self.me)
    state.withLock { $0.activities.append(one) }
    return one
  }

  func like(_ album: RemoteId, asset: RemoteId?) async throws -> Activity? {
    try await wait(true)
    let one = Activity(id: id(), album: album, asset: asset, kind: .like, createdAt: Int64(Date().timeIntervalSince1970 * 1000), user: Self.me)
    state.withLock { $0.activities.append(one) }
    return one
  }

  func removeActivity(_ id: RemoteId) async throws {
    try await wait(true)
    state.withLock { $0.activities.removeAll { $0.id == id } }
  }
}
