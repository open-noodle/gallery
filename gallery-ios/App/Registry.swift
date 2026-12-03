import CoreModel
import FeatureAlbums
import FeatureMemories
import FeaturePhotos
import FeatureSettings
import FeatureShell
import FeatureSpaces
import GalleryStrings
import SwiftUI
import UIDesign

/// What the features bring to the shell. A place, a row or a destination exists here when its slice does: 17 albums, 18 spaces,
/// 20 library, 21 search, 10 the backup's row and mark, 15 the viewer, 25 the memory lane.
@MainActor
enum Registry {
  static func tabs(_ main: MainModel) -> [ShellTab] {
    let f = main.features!, nav = main.nav, sync = main.core.sync
    return [
      ShellTab(
        .photos, hasOwnHeader: true, root: { AnyView(PhotosTab(main.photos, tab: ShellPlace.photos.rawValue)) },
        again: { main.photos.again() }, tapped: { f.memories.refresh() }
      ),
      ShellTab(.albums, root: { AnyView(AlbumsScreen(f.albums) { nav.open(.album($0)) }.shellToolbar()) }, tapped: { sync.request() }),
      ShellTab(.spaces, root: { AnyView(SpacesScreen(f.spaces) { nav.open(.space($0)) }.shellToolbar()) }, tapped: { sync.request() }),
    ]
  }

  static func destinations(_ main: MainModel) -> [ShellDestination] {
    let f = main.features!
    return [
      { route in
        switch route {
        case let .album(id): AnyView(AlbumPage(f.albums, id))
        case let .space(id): AnyView(SpacePage(f.spaces, id))
        case .memories: AnyView(MemoryListScreen(f.memories))
        default: nil
        }
      }
    ]
  }

  static func accountRows(_ main: MainModel) -> [AccountRow] {
    // Only while something is under way or waits.
    guard let loading = main.loading, loading.isWorthSaying else { return [] }
    return [
      AccountRow("picture-cache", "photo.stack", S.picture_cache_title, text: { [strings = main.strings] in loading.line(strings) }) {
        DispatchQueue.main.async { main.openSettings([.advancedSettings, .pictureCacheSettings]) }
      }
    ]
  }

  /// Without a page a link leads nowhere, and is not followed.
  static func hasPage(_ route: Route) -> Bool {
    switch route {
    case .settings, .logs, .preferenceSettings, .gridSettings, .languageSettings, .advancedSettings, .pictureCacheSettings: true
    case .album, .space, .memories, .memory: true
    default: false
    }
  }

  static let links = AccountLinks(
    documentation: "https://docs.opennoodle.de", source: "https://github.com/open-noodle/gallery",
    releases: "https://github.com/open-noodle/gallery/releases"
  )
}
