import CoreAPI
import CoreModel
import Foundation
import Observation

/// Which albums of this device are backed up, and which never are. What is chosen is kept at once, by account.
@MainActor @Observable
public final class AlbumSelectionModel {
  public enum Message: Hashable, Sendable { case recentsStay, notSaved }

  /// Nil until they were read.
  public private(set) var albums: [DeviceAlbum]?
  public private(set) var index: IndexStatus
  public private(set) var hasFailed = false
  public var query = ""
  public var message: Message?

  @ObservationIgnored private let catalog: any DeviceCatalog
  @ObservationIgnored private let account: AccountKey
  @ObservationIgnored private var last: Task<Void, Never>?

  public init(_ catalog: any DeviceCatalog, _ account: AccountKey) {
    self.catalog = catalog
    self.account = account
    index = catalog.index.value
  }

  public var access: PhotoAccess { index.access }

  /// What the page shows where the albums go.
  public enum Listing: Hashable, Sendable {
    case loading
    /// The library is being read and no album is stored yet (`NoAlbums`).
    case reading(seen: Int, total: Int)
    case unreadable
    case failed
    case albums([DeviceAlbum])
  }

  public var listing: Listing {
    guard let albums else { return hasFailed ? .failed : .loading }
    guard albums.isEmpty else { return .albums(albums) }
    return switch index.noAlbums {
    case .none: .albums([])
    case let .reading(seen, total): .reading(seen: seen, total: total)
    case .unreadable: .unreadable
    }
  }

  /// Follows the albums and the access to them until it is cancelled.
  public func follow() async {
    async let access: Void = followAccess()
    hasFailed = false
    do {
      for try await albums in catalog.albums(account) { self.albums = albums }
    } catch {
      if !Task.isCancelled { hasFailed = true }
    }
    await access
  }

  private func followAccess() async {
    for await status in catalog.index.values() { index = status }
  }

  /// Those whose name fits the search.
  public var shown: [DeviceAlbum] {
    let query = query.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
    guard let albums else { return [] }
    return query.isEmpty ? albums : albums.filter { $0.name.lowercased().contains(query) }
  }

  public var selected: [DeviceAlbum] { albums?.filter { $0.selection == .selected } ?? [] }
  public var excluded: [DeviceAlbum] { albums?.filter { $0.selection == .excluded } ?? [] }
  public var canSelectAll: Bool { shown.contains { $0.selection != .selected } }

  /// How much of what is shown is chosen, for Select all's mark.
  public enum ShownSelection: Hashable, Sendable { case none, some, all }

  public var shownSelection: ShownSelection {
    let chosen = shown.filter { $0.selection == .selected }.count
    return chosen == 0 ? .none : chosen == shown.count ? .all : .some
  }
  public var canDeselectAll: Bool { shown.contains { $0.selection == .selected } }

  public func toggle(_ album: DeviceAlbum) { choose([album], now(album) == .selected ? .none : .selected) }

  public func toggleExcluded(_ album: DeviceAlbum) {
    if now(album) == .excluded {
      choose([album], .none)
    } else if album.canBeExcluded {
      choose([album], .excluded)
    } else {
      message = .recentsStay
    }
  }

  public func remove(_ album: DeviceAlbum) { choose([album], .none) }

  /// Those that are shown, as everything here.
  public func selectAll() { choose(shown.filter { $0.selection != .selected }, .selected) }

  public func deselectAll() { choose(shown.filter { $0.selection == .selected }, .none) }

  /// The row that was tapped may be drawn from before the last choice.
  private func now(_ album: DeviceAlbum) -> AlbumSelection {
    albums?.first { $0.id == album.id }?.selection ?? album.selection
  }

  private func choose(_ some: [DeviceAlbum], _ selection: AlbumSelection) {
    if some.isEmpty { return }
    let ids = Set(some.map(\.id)), before = albums
    albums = albums?.map { album in
      var album = album
      if ids.contains(album.id) { album.selection = selection }
      return album
    }
    let choices = Dictionary(uniqueKeysWithValues: ids.map { ($0, selection) })
    last = Task { [catalog, account, last] in
      // In the order of the taps.
      await last?.value
      do {
        try await catalog.choose(account, choices)
      } catch {
        albums = before
        message = error as? DeviceCatalogError == .recentsCannotBeExcluded ? .recentsStay : .notSaved
      }
    }
  }
}
