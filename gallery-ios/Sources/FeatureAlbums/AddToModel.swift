import CoreAPI
import CoreModel
import Foundation
import GalleryStrings
import Observation

/// Photos to be put somewhere, whoever asks: a selection or the viewer.
@MainActor
public struct AddToRequest: Identifiable {
  public let id = UUID()
  public let photos: [AssetRef]
  public let picker: AddToPicker
  /// Where they are already, which is not offered.
  public let inAlbum: RemoteId?
  public let inSpace: RemoteId?
  /// They are there, or on their way: the selection can go.
  public let done: @MainActor () -> Void

  public init(
    _ photos: [AssetRef], picker: AddToPicker = .albumsAndSpaces, inAlbum: RemoteId? = nil, inSpace: RemoteId? = nil,
    done: @escaping @MainActor () -> Void = {}
  ) {
    self.photos = photos
    self.picker = picker
    self.inAlbum = inAlbum
    self.inSpace = inSpace
    self.done = done
  }
}

/// What is said after photos were put into an album (`collection_picker.widget.dart`, `remote_album.page.dart`).
public enum AddMessage: Hashable, Sendable {
  case added(Int)
  /// Nothing was new there.
  case already
  /// `of` as many as were asked for.
  case partly(Int, of: Int)
  case uploading(Int)
  /// The server said no to all of them, and why each.
  case refused(Int)
  /// Photos of this device could not be handed to the uploader.
  case notUploaded
  case failed

  public init(_ result: AddResult) {
    let there = result.added.count + result.already.count
    if result.added.isEmpty, result.already.isEmpty, result.uploading.isEmpty {
      self = result.failed.isEmpty ? (result.left.isEmpty ? .already : .notUploaded) : Self.isAnswer(result) ? .refused(result.failed.count) : .failed
    } else if !result.failed.isEmpty {
      self = .partly(there, of: there + result.failed.count)
    } else if !result.uploading.isEmpty {
      self = .uploading(result.uploading.count)
    } else if !result.left.isEmpty {
      self = .notUploaded
    } else {
      self = result.added.isEmpty ? .already : .added(result.added.count)
    }
  }

  /// The server was asked and answered photo by photo.
  private static func isAnswer(_ result: AddResult) -> Bool {
    result.failed.values.allSatisfy { error in
      switch error {
      case .forbidden, .gone: true
      case let .validation(text): text != nil
      default: false
      }
    }
  }

  /// Whether what was chosen may go: all of it is there or on its way.
  public var isDone: Bool {
    switch self {
    case .added, .already, .uploading: true
    case .partly, .refused, .notUploaded, .failed: false
    }
  }

  /// With an album's name where the page does not say which it is.
  public func text(_ tr: Strings, album: String?) -> String {
    switch self {
    case let .added(count):
      if let album { tr(S.add_to_album_bottom_sheet_added, ["album": .text(album)]) } else { tr(S.assets_added_to_album_count, ["count": .number(count)]) }
    case .already: tr(S.add_to_album_bottom_sheet_already_exists, ["album": .text(album ?? tr(S.album))])
    case let .partly(done, all): tr(S.assets_added_to_album_partial_count, ["successCount": .number(done), "totalCount": .number(all)])
    case let .uploading(count): tr(S.album_uploads_first, ["count": .number(count)])
    case let .refused(count): tr(S.assets_cannot_be_added_to_album_count, ["count": .number(count)])
    case .notUploaded: tr(S.add_to_album_bottom_sheet_some_local_assets)
    case .failed: tr(S.errors_error_adding_assets_to_album)
    }
  }
}

/// The albums photos can go to (17.7). The user's order of the album list.
@MainActor @Observable
public final class AddToModel {
  public let request: AddToRequest
  public var query = ""
  public private(set) var albums: [Album]?
  public private(set) var status = AlbumsStatus.unknown
  public private(set) var hasFailed = false
  /// The one photos are being added to.
  public private(set) var adding: RemoteId?

  @ObservationIgnored let ports: AlbumsPorts

  public init(_ request: AddToRequest, _ ports: AlbumsPorts) {
    self.request = request
    self.ports = ports
  }

  public func run() async {
    await withTaskGroup(of: Void.self) { group in
      group.addTask { for await now in self.ports.albums.albums() { await self.set(now) } }
      group.addTask { for await now in self.ports.status() { await self.set(now) } }
    }
  }

  private func set(_ now: AlbumsState) {
    switch now {
    case .loading: albums = nil
    case .failed: hasFailed = true
    case let .ready(all):
      hasFailed = false
      albums = all
    }
  }

  private func set(_ now: AlbumsStatus) { status = now }

  /// Not those the server would refuse whole, whatever is typed, nor the one they are in.
  public var shown: [Album] {
    let settings = ports.settings.value
    let open = (albums ?? []).filter { mayReceivePhotos($0.role) && $0.id != request.inAlbum }
    return sortAlbums(filterAlbums(open, query: query), AlbumSort(settings.albumSort, reverse: settings.albumSortReverse))
  }

  public var canAdd: Bool { adding == nil && status.context.isOnline && !status.context.readOnly && !request.photos.isEmpty }

  /// Nil while something is being added already.
  public func add(to album: Album) async -> AddMessage? {
    guard canAdd else { return nil }
    adding = album.id
    defer { adding = nil }
    return AddMessage(await ports.albums.add(request.photos, to: album.id).value)
  }
}

/// Photos into an album named by a row, or a new album named by the text (search spec 6.7.1, C8): what the add-to picker and
/// the new album's sheet do, without them, with the same words. `isDone`: all of it is there or on its way.
public enum AlbumAdding {
  public static func add(
    _ photos: [AssetRef], to album: RemoteId, named name: String?, via albums: any AlbumsPort, _ tr: Strings
  ) async -> (text: String, isDone: Bool) {
    let message = AddMessage(await albums.add(photos, to: album).value)
    return (message.text(tr, album: name), message.isDone)
  }

  public static func create(
    _ name: String, with photos: [AssetRef], via albums: any AlbumsPort, _ tr: Strings
  ) async -> (text: String, isDone: Bool) {
    let result = await albums.start(.create(
      name: name, description: "", assets: photos.compactMap(\.remote), device: photos.filter { $0.remote == nil }.compactMap(\.device)
    )).value
    guard result.error == nil, result.notUploading == 0 else {
      return (tr(result.error == nil ? S.add_to_album_bottom_sheet_some_local_assets : S.errors_failed_to_create_album), false)
    }
    return (tr(S.search_album_created, ["name": .text(name), "count": .number(photos.count)]), true)
  }
}
