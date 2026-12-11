import CoreAPI
import CoreModel
import Foundation
import Observation

/// A new album (17.2).
@MainActor @Observable
public final class CreateAlbumModel {
  public var name = ""
  public var description = ""
  /// What it begins with, in the order it was chosen.
  public private(set) var photos: [AssetRef] = []
  public private(set) var isCreating = false
  public private(set) var status = AlbumsStatus.unknown

  @ObservationIgnored let ports: AlbumsPorts

  public init(_ ports: AlbumsPorts, photos: [AssetRef] = []) {
    self.ports = ports
    self.photos = photos
  }

  public func run() async { for await now in ports.status() { status = now } }

  public var canCreate: Bool { !name.trimmed.isEmpty && !isCreating && status.context.isOnline }
  public var isOffline: Bool { !status.context.isOnline }

  public func add(_ more: [AssetRef]) {
    let known = Set(photos)
    photos += more.filter { !known.contains($0) }
  }

  public func remove(_ photo: AssetRef) { photos.removeAll { $0 == photo } }

  /// Nil while one is being made already.
  public func create() async -> AlbumResult? {
    guard canCreate else { return nil }
    isCreating = true
    defer { isCreating = false }
    return await ports.albums.start(.create(
      name: name.trimmed, description: description.trimmed, assets: photos.compactMap(\.remote),
      device: photos.filter { $0.remote == nil }.compactMap(\.device)
    )).value
  }
}

/// An album's name, description and date (17.2).
@MainActor @Observable
public final class EditAlbumModel {
  public var name: String
  public var description: String
  public var date: Date
  public private(set) var isSaving = false

  @ObservationIgnored private let album: Album
  @ObservationIgnored private let save: (AlbumEdit) async -> AppError?

  public init(_ album: Album, save: @escaping (AlbumEdit) async -> AppError?) {
    self.album = album
    self.save = save
    name = album.name
    description = album.description
    date = Date(timeIntervalSince1970: Double(album.createdAt) / 1000)
  }

  public var isNamed: Bool { !name.trimmed.isEmpty }

  /// Only what was changed: what somebody else changes meanwhile stays theirs, and a server that takes no date is not asked to.
  public var edit: AlbumEdit {
    let millis = Int64((date.timeIntervalSince1970 * 1000).rounded())
    return AlbumEdit(
      name: name.trimmed == album.name ? nil : name.trimmed, description: description.trimmed == album.description ? nil : description.trimmed,
      createdAt: millis == album.createdAt ? nil : millis
    )
  }

  public var hasChanged: Bool { edit != AlbumEdit() }

  /// Nil when it is done. What was typed stays when it is not.
  public func commit() async -> AppError? {
    guard isNamed, !isSaving else { return .validation(nil) }
    if !hasChanged { return nil }
    isSaving = true
    defer { isSaving = false }
    return await save(edit)
  }
}

/// An album's options (17.5): likes and comments, people, spaces.
@MainActor @Observable
public final class AlbumOptionsModel {
  public private(set) var details: AlbumDetails?
  public private(set) var status = AlbumsStatus.unknown
  /// What the switch shows while the server has not answered.
  public private(set) var activity: Bool?
  /// Nil until the server has said it. Not asked where the album is not the viewer's.
  public private(set) var links: [AlbumSpaceLink]?
  /// Who is being removed, or which space.
  public private(set) var busy: Set<RemoteId> = []

  @ObservationIgnored let id: RemoteId
  @ObservationIgnored private let ports: AlbumsPorts

  public init(_ id: RemoteId, _ ports: AlbumsPorts) {
    self.id = id
    self.ports = ports
  }

  public func access(_ operation: AlbumOperation) -> AlbumAccess { albumAccess(operation, details?.album.role, status.context) }
  public var isActivityOn: Bool { activity ?? details?.album.isActivityEnabled ?? false }

  public func run() async {
    await withTaskGroup(of: Void.self) { group in
      group.addTask { for await now in self.ports.albums.album(self.id) { await self.set(now) } }
      group.addTask { for await now in self.ports.status() { await self.set(now) } }
    }
  }

  private func set(_ now: AlbumDetails?) {
    if details != now { details = now }
    if links == nil, canAskForLinks { Task { await readLinks() } }
  }

  private func set(_ now: AlbumsStatus) {
    if status == now { return }
    status = now
    if links == nil, canAskForLinks { Task { await readLinks() } }
  }

  @ObservationIgnored private var isAsking = false
  private var canAskForLinks: Bool { !isAsking && access(.unlinkFromSpace) == .allowed }

  /// Beside the rest, so it is left out rather than said to have failed.
  func readLinks() async {
    isAsking = true
    defer { isAsking = false }
    if let found = try? await ports.albums.spaceLinks(of: id) { links = found }
  }

  public func setActivity(_ on: Bool) async -> AppError? {
    activity = on
    let error = await ports.albums.start(.edit(id, AlbumEdit(isActivityEnabled: on))).value.error
    activity = nil
    return error
  }

  public func remove(_ user: AlbumUser) async -> AppError? { await during(user.id) { await self.ports.albums.start(.removeUser(self.id, user.id)).value.error } }
  public func leave() async -> AppError? { await ports.albums.start(.leave(id)).value.error }

  public func unlink(_ link: AlbumSpaceLink) async -> AppError? {
    let error = await during(link.space) { await self.ports.albums.start(.unlink(space: link.space, album: self.id)).value.error }
    if error == nil { links?.removeAll { $0.space == link.space } }
    return error
  }

  private func during(_ id: RemoteId, _ work: () async -> AppError?) async -> AppError? {
    busy.insert(id)
    defer { busy.remove(id) }
    return await work()
  }
}

/// Whom to invite (17.5).
@MainActor @Observable
public final class InviteModel {
  /// Nil until they are read.
  public private(set) var users: [AlbumUser]?
  public private(set) var chosen: [AlbumUser] = []
  public private(set) var isSending = false
  public private(set) var hasFailed = false
  public var query = ""

  @ObservationIgnored private let id: RemoteId
  @ObservationIgnored private let ports: AlbumsPorts

  public init(_ id: RemoteId, _ ports: AlbumsPorts) {
    self.id = id
    self.ports = ports
  }

  /// Every account but those that are in the album, whoever owns it, and the viewer's.
  public func read() async {
    var members = Set<RemoteId>()
    for await now in ports.albums.album(id) {
      guard let now else { continue }
      members = Set(now.members.map(\.id))
      if let owner = now.album.owner { members.insert(owner.id) }
      break
    }
    do {
      users = try await ports.albums.users().filter { !members.contains($0.id) }
    } catch {
      hasFailed = true
    }
  }

  public var shown: [AlbumUser] {
    let words = query.trimmed.lowercased()
    return (users ?? []).filter { words.isEmpty || $0.name.lowercased().contains(words) || $0.email.lowercased().contains(words) }
  }

  public func toggle(_ user: AlbumUser) {
    if let at = chosen.firstIndex(of: user) { chosen.remove(at: at) } else { chosen.append(user) }
  }

  /// Nil when they are invited. Who was chosen stays when they are not.
  public func send() async -> AppError? {
    guard !chosen.isEmpty, !isSending else { return .validation(nil) }
    isSending = true
    defer { isSending = false }
    return await ports.albums.start(.addUsers(id, chosen.map(\.id))).value.error
  }
}

extension String {
  var trimmed: String { trimmingCharacters(in: .whitespacesAndNewlines) }
}
