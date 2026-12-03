import CoreAPI
import CoreDB
import CoreModel
import CoreREST
import FeatureLocked
import FeaturePhotos
import Foundation
import GalleryImages
import UITimeline

// The locked folder's joints (30): what outlives a process, the pictures of one opening, and what a lock leaves behind.

/// That the server may still hold the session elevated: an empty file, there from asking to open until the server said it locked.
struct FileOpenMark: OpenMark {
  let file: URL

  func isSet() -> Bool { FileManager.default.fileExists(atPath: file.path) }

  func set(_ open: Bool) {
    if open {
      try? Data().write(to: file, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
    } else {
      try? FileManager.default.removeItem(at: file)
    }
  }
}

/// The pictures of one opening: their own catalog, small squares and thumbnails in memory, nothing in a file.
@MainActor final class OpeningPictures: LockedPicturing {
  private let grid: GridPictures
  private let pictures: LibraryPictures

  init(_ catalog: PhotoCatalog, _ loader: ImageLoader) {
    pictures = LibraryPictures.keptNowhere(catalog, loader)
    grid = GridPictures(catalog, pictures)
  }

  var thumbs: Thumbs { grid.thumbs }
  var tileDetails: (any TimelineDetails)? { grid }
  func listen(_ owner: AnyObject, _ changed: @escaping () -> Void) { grid.listen(owner, changed) }

  func drop() {
    grid.thumbs.release()
    grid.thumbs.close()
    Task { [pictures] in await pictures.drop() }
  }
}

/// Locking leaves nothing of a photo in the caches it was in before (30): its thumbnails and previews on the disk, its small
/// square, and its tile in the grid's memory.
struct ForgettingLocked: AssetMutations {
  let mutations: any AssetMutations
  let forget: @Sendable ([RemoteId]) async -> Void

  func start(_ mutation: Mutation) -> Task<MutationResult, Never> {
    let running = mutations.start(mutation)
    guard case .lock = mutation else { return running }
    return Task {
      let result = await running.value
      if !result.done.isEmpty { await forget(result.done) }
      return result
    }
  }
}
