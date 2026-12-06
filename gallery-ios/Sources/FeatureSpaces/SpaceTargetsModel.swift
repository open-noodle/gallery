import CoreAPI
import CoreModel
import Foundation
import GalleryStrings
import Observation

/// What is said after photos were put into a space (`space_detail.page.dart`, `gallery_action.notifier.dart`).
public enum SpaceAddMessage: Hashable, Sendable {
  case added(Int)
  case uploading(Int)
  /// Some went and the rest stays selected.
  case partly(Int, of: Int)
  /// Photos of this device could not be handed to the uploader.
  case notUploaded
  case failed

  public init(_ result: AddResult) {
    let asked = result.added.count + result.failed.count + result.uploading.count + result.left.filter { $0.remote == nil }.count
    if result.isSuccess {
      self = result.uploading.isEmpty ? .added(result.added.count) : .uploading(result.uploading.count)
    } else if !result.added.isEmpty || !result.uploading.isEmpty {
      self = .partly(result.added.count + result.uploading.count, of: asked)
    } else {
      self = result.failed.isEmpty && !result.left.isEmpty ? .notUploaded : .failed
    }
  }

  /// Whether what was chosen may go: all of it is there or on its way.
  public var isDone: Bool {
    switch self {
    case .added, .uploading: true
    case .partly, .notUploaded, .failed: false
    }
  }

  public func text(_ tr: Strings) -> String {
    switch self {
    case let .added(count): tr(S.added_to_space_count, ["count": .number(count)])
    case let .uploading(count): tr(S.album_uploads_first, ["count": .number(count)])
    case let .partly(done, all): tr(S.added_to_space_partial_count, ["successCount": .number(done), "totalCount": .number(all)])
    case .notUploaded: tr(S.add_to_space_some_local_assets)
    case .failed: tr(S.errors_error_adding_assets_to_space)
    }
  }
}

extension SpacePickProblem {
  public func text(_ tr: Strings) -> String {
    switch self {
    case .notYours: tr(S.spaces_hidden_non_owned_selection)
    case .locked: tr(S.spaces_hidden_locked_selection)
    case .tooMany: tr(S.spaces_hidden_too_many_assets, ["count": .number(maxSpaceAssets)])
    }
  }
}

/// The spaces photos can go to, above the albums of the add-to picker (18.1). Disabled for photos that are not the viewer's, locked
/// ones and more than one request takes; without the space they were picked in.
@MainActor @Observable
public final class SpaceTargetsModel {
  public let photos: [AssetRef]
  public let except: RemoteId?
  public var query = ""
  public private(set) var spaces: [Space]?
  public private(set) var status = SpacesStatus.unknown
  /// Nil while it is worked out, and when there is none.
  public private(set) var problem: SpacePickProblem?
  public private(set) var isChecked = false
  /// The one photos are being added to.
  public private(set) var adding: RemoteId?

  @ObservationIgnored let ports: SpacesPorts

  public init(_ photos: [AssetRef], except: RemoteId? = nil, _ ports: SpacesPorts) {
    self.photos = photos
    self.except = except
    self.ports = ports
  }

  public func run() async {
    await withTaskGroup(of: Void.self) { group in
      group.addTask { for await now in self.ports.spaces.spaces() { await self.set(now) } }
      group.addTask { for await now in self.ports.status() { await self.set(now) } }
      group.addTask { await self.check() }
    }
  }

  private func check() async {
    problem = await pickProblem(photos, ports)
    isChecked = true
  }

  private func set(_ now: SpacesState) { if case let .ready(all) = now { spaces = all } }
  private func set(_ now: SpacesStatus) { if status != now { status = now } }

  /// Only those the viewer may add to, by name, whatever is typed.
  public var shown: [Space] { spacesToAddTo(spaces ?? [], status.context, query: query, except: except) }

  /// Unknown while the photos are being looked at: nothing is offered before it is known.
  public var canAdd: Bool { isChecked && problem == nil && adding == nil && status.context.isOnline && !photos.isEmpty }

  /// Nil while something is being added already, or nothing may be.
  public func add(to space: Space) async -> SpaceAddMessage? {
    guard canAdd, spaceAccess(.addPhotos, space.role, status.context) == .allowed else { return nil }
    adding = space.id
    defer { adding = nil }
    return SpaceAddMessage(await ports.spaces.add(photos, to: space.id).value)
  }
}

/// How many went, or why the rest stayed.
public func removalText(_ removal: SpaceRemoval, _ tr: Strings) -> String {
  if removal.error != nil { return tr(S.errors_error_removing_assets_from_space) }
  if removal.kept == 0 { return tr(S.assets_removed_count, ["count": .number(removal.removed.count)]) }
  guard let albums = removal.albums else { return tr(S.no_assets_removed_from_space) }
  if albums.isEmpty { return tr(S.remove_from_space_library_blocked, ["count": .number(removal.kept)]) }
  return tr(S.remove_from_space_album_blocked, ["count": .number(removal.kept), "albums": .text(albums.joined(separator: ", "))])
}

/// Photos into a space named by a row (search spec 6.7.1, C8): what the space picker does, without it, with the same words.
/// Photos the space would refuse whole (someone else's, locked, too many) are not sent, and the reason is said.
public enum SpaceAdding {
  public static func add(
    _ photos: [AssetRef], to space: RemoteId, via spaces: any SpacesPort, timelines: any TimelinePort, viewer: RemoteId?, _ tr: Strings
  ) async -> (text: String, isDone: Bool) {
    let facts = (try? await timelines.facts(photos.map(\.row))) ?? [:]
    let problem = spacePickProblem(photos.map { photo in
      guard let fact = facts[photo.row] else { return (owner: nil, isLocked: photo.remote != nil) }
      return (owner: fact.owner, isLocked: fact.isLocked)
    }, viewer: viewer)
    if let problem { return (problem.text(tr), false) }
    let message = SpaceAddMessage(await spaces.add(photos, to: space).value)
    return (message.text(tr), message.isDone)
  }
}
