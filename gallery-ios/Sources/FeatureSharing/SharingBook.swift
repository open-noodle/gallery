import CoreAPI
import CoreGraphics
import CoreModel
import Foundation
import GalleryStrings
import Observation
import UIMotion

/// What sharing pages ask of the rest. The app makes one.
@MainActor public struct SharingServices {
  public let links: any SharedLinksServer
  public let partners: any PartnersServer
  /// Nil where there is no database yet: then partners are not known without the server.
  public let synced: (any SyncedPartners)?
  public let activities: any ActivitiesServer
  public let strings: Strings
  public var user: () -> RemoteId? = { nil }
  public var isOffline: () -> Bool = { false }
  public var isReadOnly: () -> Bool = { false }
  /// `ServerFacts.knowsSpaceLinks`.
  public var knowsSpaceLinks: () -> Bool = { false }
  /// The server's web address, without `/api`. Nil while there is none.
  public var serverAddress: () -> String? = { nil }
  /// The administrator's domain for links (`server.externalDomain`), read when an address is shown.
  public var externalDomain: () -> String? = { nil }
  /// Reads the server's settings again: the domain of links may have changed since they were read.
  public var refreshFacts: () async -> Void = {}
  public var now: () -> Int64 = { Int64(Date().timeIntervalSince1970 * 1000) }
  public var feel: (Haptic) -> Void = { _ in }
  /// To the clipboard.
  public var copy: (String) -> Void = { _ in }
  /// A small picture of a photo of the server, `side` pixels.
  public var photo: (RemoteId, Int) async -> CGImage? = { _, _ in nil }
  /// Somebody's picture.
  public var avatar: (SharingUser, Int) async -> CGImage? = { _, _ in nil }

  public init(
    links: any SharedLinksServer, partners: any PartnersServer, synced: (any SyncedPartners)?, activities: any ActivitiesServer,
    strings: Strings
  ) {
    self.links = links
    self.partners = partners
    self.synced = synced
    self.activities = activities
    self.strings = strings
  }
}

/// What other slices do from sharing pages. Without one, its control is not shown.
@MainActor public struct SharingHooks {
  /// A partner's photos (27.3): the shell pushes `PartnerPage` with its grid.
  public var openPartner: ((Partner) -> Void)?
  /// A photo of an album's activity, in that album, so likes and comments work there too.
  public var openPhoto: ((_ asset: RemoteId, _ album: RemoteId) -> Void)?
  /// A partner was added or removed, or shown in the timeline or not: the shell syncs, which brings the `partner` row that the
  /// main timeline reads (`MainTimeline.owners`).
  public var partnersChanged: (() -> Void)?
  /// A short message where no page of ours is open (the viewer's like).
  public var say: ((String) -> Void)?
  public init() {}
}

/// What the server said last of a list, and whether it is being read again.
public struct Said<Value: Sendable>: Sendable {
  public var value: Value?
  /// When it was read, in milliseconds.
  public var readAt: Int64?
  public var error: AppError?
  public var isRefreshing = false

  public init(_ value: Value? = nil, readAt: Int64? = nil) {
    self.value = value
    self.readAt = readAt
  }

  /// Nothing yet, and nothing on its way.
  public var isMissing: Bool { value == nil && error != nil && !isRefreshing }
  /// As it was, while the server cannot be asked.
  public var isStale: Bool { value != nil && error != nil }
}

/// Where an album's likes and comments are, and how the viewer belongs to it.
public struct ActivityPlace: Hashable, Sendable {
  public let album: RemoteId
  /// Nil for the album's own and its photos' together.
  public let asset: RemoteId?
  public var member: AlbumRelation?
  public var isActivityEnabled: Bool
  public var albumName: String

  public init(album: RemoteId, asset: RemoteId? = nil, member: AlbumRelation?, isActivityEnabled: Bool, albumName: String = "") {
    self.album = album
    self.asset = asset
    self.member = member
    self.isActivityEnabled = isActivityEnabled
    self.albumName = albumName
  }

  var key: ActivityKey { ActivityKey(album: album, asset: asset) }
}

struct ActivityKey: Hashable { let album: RemoteId, asset: RemoteId? }

/// Everything the sharing pages share while the app runs: links, partners and activity as the server said them last, and what
/// was confirmed since. Nothing is kept on disk, and it is for one account: the app makes another at a change of account.
@MainActor @Observable public final class SharingBook {
  @ObservationIgnored public let services: SharingServices
  @ObservationIgnored public var hooks = SharingHooks()
  private(set) var links = Said<[SharedLink]>()
  private(set) var partners = Said<Partners>()
  private(set) var activity: [ActivityKey: Said<[Activity]>] = [:]
  @ObservationIgnored private var reading: Set<String> = []

  public init(_ services: SharingServices) { self.services = services }

  var strings: Strings { services.strings }
  var viewer: RemoteId? { services.user() }

  func facts(album: AlbumRelation? = nil, isActivityEnabled: Bool = true, spaceRole: SpaceRole? = nil) -> SharingFacts {
    SharingFacts(
      viewer: viewer, isOnline: !services.isOffline(), isReadOnly: services.isReadOnly(), album: album,
      isActivityEnabled: isActivityEnabled, spaceRole: spaceRole)
  }

  func access(_ operation: SharingOperation, album: AlbumRelation? = nil, spaceRole: SpaceRole? = nil) -> SharingAccess {
    sharingAccess(operation, facts(album: album, spaceRole: spaceRole))
  }

  func access(_ operation: SharingOperation, _ place: ActivityPlace) -> SharingAccess {
    sharingAccess(operation, facts(album: place.member, isActivityEnabled: place.isActivityEnabled))
  }

  // MARK: Reading

  /// Reads `said` again unless it is being read. Without the server nothing is asked of it (4.12); what was said stays.
  private func read<T: Sendable>(
    _ name: String, _ said: ReferenceWritableKeyPath<SharingBook, Said<T>>, needsServer: Bool = true,
    _ ask: @escaping @Sendable () async throws -> T
  ) {
    if reading.contains(name) { return }
    if needsServer && services.isOffline() {
      self[keyPath: said].error = .offline
      self[keyPath: said].isRefreshing = false
      return
    }
    reading.insert(name)
    self[keyPath: said].isRefreshing = true
    let at = services.now()
    Task { [weak self] in
      let result = await outcome(ask)
      guard let self else { return }
      reading.remove(name)
      switch result {
      case let .success(value): self[keyPath: said] = Said(value, readAt: at)
      case let .failure(error):
        self[keyPath: said].isRefreshing = false
        self[keyPath: said].error = error
      }
    }
  }

  public func refreshLinks() {
    let server = services.links
    read("links", \.links) { try await server.links() }
  }

  /// The synced rows, which are there without the server: what the partner pages show.
  public func refreshPartners() {
    guard let viewer, let synced = services.synced else {
      partners.error = .unsupported
      return
    }
    read("partners", \.partners, needsServer: false) { try await synced.partners(of: viewer) }
  }

  func said(_ place: ActivityPlace) -> Said<[Activity]> { activity[place.key] ?? Said() }

  public func refreshActivity(_ place: ActivityPlace) {
    let name = "activity:\(place.album):\(place.asset?.description ?? "")"
    if activity[place.key] == nil { activity[place.key] = Said() }
    let server = services.activities, album = place.album, asset = place.asset
    if reading.contains(name) { return }
    if services.isOffline() {
      activity[place.key]?.error = .offline
      return
    }
    reading.insert(name)
    activity[place.key]?.isRefreshing = true
    let at = services.now()
    Task { [weak self] in
      let result = await outcome { try await server.activities(of: album, asset: asset) }
      guard let self else { return }
      reading.remove(name)
      switch result {
      case let .success(list): activity[place.key] = Said(list, readAt: at)
      case let .failure(error):
        activity[place.key]?.isRefreshing = false
        activity[place.key]?.error = error
      }
    }
  }

  // MARK: Links

  /// The address of a link, with the external domain where the server has one. Nil without a server's address.
  public func address(_ link: SharedLink) -> String? {
    services.serverAddress().map { link.address(server: $0, externalDomain: services.externalDomain()) }
  }

  /// Nothing changes here before the server has it, and nothing is kept to send later.
  func create(_ draft: LinkDraft) async -> Result<SharedLink, AppError> {
    let server = services.links
    let result = await change { try await server.create(draft) }
    if case let .success(link) = result { links.value = [link] + (links.value ?? []).filter { $0.id != link.id } }
    return result
  }

  func edit(_ link: SharedLink, from: LinkOptions, to: LinkOptions) async -> Result<SharedLink, AppError> {
    let server = services.links
    let result = await change { try await server.edit(link, from: from, to: to) }
    if case let .success(changed) = result { links.value = links.value?.map { $0.id == changed.id ? changed : $0 } }
    return result
  }

  func delete(_ link: RemoteId) async -> AppError? {
    let server = services.links
    let result = await change { try await server.delete(link) }
    if case .success = result { links.value = links.value?.filter { $0.id != link } }
    return result.error
  }

  // MARK: Partners

  func candidates() async -> Result<[SharingUser], AppError> {
    if services.isOffline() { return .failure(.offline) }
    let server = services.partners, viewer = viewer, already = Set((partners.value?.sharedWith ?? []).map(\.id))
    return await outcome { try await server.users() }.map { users in
      sortedByName(users.filter { $0.id != viewer && !already.contains($0.id) })
    }
  }

  func addPartner(_ user: SharingUser) async -> AppError? {
    let server = services.partners
    let result = await change { try await server.add(user.id) }
    if case .success = result {
      var now = partners.value ?? Partners()
      if !now.sharedWith.contains(where: { $0.id == user.id }) {
        now.sharedWith = sortedByName(now.sharedWith.map(\.user) + [user]).map { u in
          now.sharedWith.first { $0.id == u.id } ?? Partner(u)
        }
      }
      partners.value = now
      hooks.partnersChanged?()
    }
    return result.error
  }

  func removePartner(_ user: RemoteId) async -> AppError? {
    let server = services.partners
    let result = await change { try await server.remove(user) }
    if case .success = result {
      partners.value?.sharedWith.removeAll { $0.id == user }
      hooks.partnersChanged?()
    }
    return result.error
  }

  func show(_ user: RemoteId, inTimeline: Bool) async -> AppError? {
    let server = services.partners
    let result = await change { try await server.show(user, inTimeline: inTimeline) }
    if case .success = result {
      if let at = partners.value?.sharedBy.firstIndex(where: { $0.id == user }) { partners.value?.sharedBy[at].inTimeline = inTimeline }
      hooks.partnersChanged?()
    }
    return result.error
  }

  // MARK: Activity

  func comment(_ place: ActivityPlace, _ text: String) async -> AppError? {
    let server = services.activities
    let result = await change { try await server.comment(place.album, asset: place.asset, text: text) }
    if case let .success(made) = result { added(made, place) }
    return result.error
  }

  func like(_ place: ActivityPlace) async -> AppError? {
    let server = services.activities
    let result = await change { try await server.like(place.album, asset: place.asset) }
    if case let .success(made) = result { added(made, place) }
    return result.error
  }

  func remove(_ one: Activity) async -> AppError? {
    let server = services.activities
    let result = await change { try await server.removeActivity(one.id) }
    if case .success = result {
      for key in activity.keys where key.album == one.album { activity[key]?.value?.removeAll { $0.id == one.id } }
    }
    return result.error
  }

  /// In the album's list and in its photo's, not in another photo's. Made, and not to be read: the lists are read again all the
  /// same when the page comes back.
  private func added(_ made: Activity?, _ place: ActivityPlace) {
    guard let made else {
      refreshActivity(place)
      return
    }
    for key in activity.keys where key.album == place.album && (key.asset == nil || key.asset == made.asset) {
      guard var list = activity[key]?.value else { continue }
      list.removeAll { $0.id == made.id }
      list.append(made)
      activity[key]?.value = list
    }
  }

  // MARK: Every change

  private func change<T: Sendable>(_ send: @escaping @Sendable () async throws -> T) async -> Result<T, AppError> {
    if services.isOffline() { return .failure(.offline) }
    let result = await outcome(send)
    services.feel(result.error == nil ? .confirm : .reject)
    return result
  }
}

func outcome<T: Sendable>(_ ask: @Sendable () async throws -> T) async -> Result<T, AppError> {
  do {
    return .success(try await ask())
  } catch let error as AppError {
    return .failure(error)
  } catch {
    return .failure(.bug(error))
  }
}

extension Result where Failure == AppError {
  var error: AppError? { if case let .failure(e) = self { e } else { nil } }
}

/// By name without case, then by id, as Flutter's `getCandidates` and the synced query order them.
func sortedByName(_ users: [SharingUser]) -> [SharingUser] {
  users.sorted { a, b in
    // By UTF-16 units, as Dart and Kotlin compare, so every app lists them alike.
    let x = Array(a.name.lowercased().utf16), y = Array(b.name.lowercased().utf16)
    return x == y ? a.id.description < b.id.description : x.lexicographicallyPrecedes(y)
  }
}
