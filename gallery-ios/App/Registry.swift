import CoreAPI
import CoreDB
import CoreModel
import FeatureAlbums
import FeatureBackup
import FeatureCleanup
import FeatureFolders
import FeatureLocked
import FeatureMemories
import FeaturePeople
import FeaturePhotos
import FeaturePlaces
import FeatureSettings
import FeatureSharing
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
      ShellTab(.library, root: { AnyView(LibraryTab(main: main)) }),
      // Search (21) waits for its design.
      ShellTab(.search, root: { AnyView(EmptyMessage("magnifyingglass", main.strings(S.search), main.strings(S.nothing_here_yet))) }),
    ]
  }

  fileprivate static func libraryRows(_ main: MainModel) -> [LibraryRow] {
    let hasSpaces = main.core.facts.state.value.capabilities.contains(.sharedSpaces)
    // A server without the folder shows no row for it (30).
    let locked = main.core.facts.state.value.capabilities.contains(.lockedFolder)
      ? [LibraryRow("locked", "lock", S.locked_folder, .lockedFolder)] : []
    let entry = main.features.cleanupEntry
    // Only where the probe found cleanup on the server (`library_cleanup_button.dart`).
    let cleanup = entry.isShown ? [
      LibraryRow(
        "cleanup", "sparkles", S.cleanup, .cleanup, open: { main.features.showCleanup() },
        label: { AnyView(CleanupEntry(line: entry.line)) }
      )
    ] : []
    return [
      LibraryRow("albums", "rectangle.stack", S.albums, .albums, place: .albums),
    ] + (hasSpaces ? [LibraryRow("spaces", "person.2", S.spaces, .spaces, place: .spaces)] : []) + [
      LibraryRow("people", "person.crop.circle", S.people, .people()),
      LibraryRow("places", "mappin.and.ellipse", S.places, .places),
      LibraryRow("map", "map", S.map, .map),
      LibraryRow("memories", "clock.arrow.circlepath", S.memories, .memories),
    ] + locked + [
      LibraryRow("shared-links", "link", S.shared_links, .sharedLinks),
      LibraryRow("partners", "person.2.circle", S.partners, .partners),
      // Every server has it, as Flutter's Library always shows it.
      LibraryRow("folders", "folder", S.folders, .folder(FolderTree.top)),
      // Backup's screens have a stack of their own.
      LibraryRow("backup", "icloud.and.arrow.up", S.backup, .backup) { main.features.showBackup() },
    ] + cleanup
  }

  fileprivate static func shelves(_ main: MainModel) -> [AnyView] {
    let f = main.features!, nav = main.nav
    return [
      AnyView(PeopleShelf(f.peopleShelf) { nav.open(.people()) }),
      AnyView(PlacesShelf(f.places) { nav.open(.places) }),
    ]
  }

  static func destinations(_ main: MainModel) -> [ShellDestination] {
    let f = main.features!, nav = main.nav
    return [
      { route in
        switch route {
        case let .album(id): AnyView(AlbumPage(f.albums, id))
        case let .space(id): AnyView(SpacePage(f.spaces, id))
        case let .spaceAlbums(id, folder): AnyView(f.spaces.albumsScreen(id, folder: folder))
        case let .spaceAlbum(id, album):
          AnyView(f.spaces.albumPage(id, album: album).environment(\.shellPlace, ShellPlace.spaces.rawValue))
        case .albums: AnyView(AlbumsScreen(f.albums) { nav.open(.album($0)) })
        case .spaces: AnyView(SpacesScreen(f.spaces) { nav.open(.space($0)) })
        case .memories: AnyView(MemoryListScreen(f.memories))
        case let .albumActivity(id): AnyView(AlbumActivity(features: f, album: id))
        case .lockedFolder: AnyView(LockedFolderPage(f.locked))
        case let .folder(path): AnyView(FolderPage(f.folders, path: path))
        default: nil
        }
      },
      { route in
        switch route {
        case let .people(space): AnyView(Kept { PeopleModel(f.people, space: space) } content: { PeoplePage($0) })
        case let .person(id): person(f, PersonRef(id, space: nil))
        case let .spacePerson(id, space): person(f, PersonRef(id, space: space))
        case .places: AnyView(PlacesPage(f.places))
        case let .place(city):
          AnyView(PlacePage(f.places, city: city) {
            list(main, .library) { viewer in PlaceTimeline(viewer: viewer, city: city) }
          })
        case .map:
          AnyView(MapPage(f.map, whereabouts: f.whereabouts) { bounds in
            let options = f.map.options
            return AnyView(
              list(main, .library, made: { f.mapPhotos = $0 }) { viewer in
                MapTimeline(viewer: viewer, options: options, bounds: bounds, now: Int64(Date().timeIntervalSince1970 * 1000))
              }
              .id(bounds)
            )
          })
        default: nil
        }
      },
      { route in
        switch route {
        case .sharedLinks: AnyView(SharedLinksPage(f.sharing) { nav.open(.sharedLink($0)) })
        case let .sharedLink(id):
          AnyView(Kept { EditLinkModel(f.sharing, id: id) } content: { EditLinkPage($0) { back(nav) } })
        case .partners: AnyView(Kept { PartnersModel(f.sharing) } content: { PartnersPage($0) })
        case let .partner(id):
          AnyView(Kept { PartnerModel(f.sharing, user: id) } content: { model in
            PartnerPage(model) { header in
              VStack(spacing: 0) {
                header
                list(main, .library) { _ in PartnerTimeline(partner: id) }
              }
            }
          })
        default: nil
        }
      },
    ]
  }

  /// A person's page. Their photos are the server's search, which waits for 21; the page says so.
  private static func person(_ f: Features, _ ref: PersonRef) -> AnyView {
    AnyView(Kept { PersonModel(f.people, ref) } content: { model in
      PersonPage(model) { EmptyMessage("person.crop.rectangle.stack", "", "") }
    })
  }

  /// A list with no page of its own, as a grid whose photos open in the viewer.
  private static func list(
    _ main: MainModel, _ place: ShellPlace, made: @escaping (ListPhotos) -> Void = { _ in },
    _ query: @escaping @Sendable (RemoteId) -> any DatabaseTimeline
  ) -> some View {
    let f = main.features!, timelines = main.core.library.timelines
    return ListPhotosGrid(
      { timelines.open(.main(.both), query) }, main.pictures, place: place.rawValue, made: made
    ) { key, rect, _, grid in f.show(key, rect, over: grid) }
  }

  private static func back(_ nav: ShellModel) {
    if var path = nav.paths[nav.place], !path.isEmpty {
      path.removeLast()
      nav.paths[nav.place] = path
    }
  }

  static func accountRows(_ main: MainModel) -> [AccountRow] {
    let backup = AccountRow("backup", "icloud.and.arrow.up", S.backup, text: { nil }) {
      main.shell.isAccountOpen = false
      // After the account sheet has gone: one sheet at a time.
      DispatchQueue.main.asyncAfter(deadline: .now() + 0.5) { main.features.showBackup() }
    }
    // Only while something is under way or waits.
    guard let loading = main.loading, loading.isWorthSaying else { return [backup] }
    return [backup,
      AccountRow("picture-cache", "photo.stack", S.picture_cache_title, text: { [strings = main.strings] in loading.line(strings) }) {
        DispatchQueue.main.async { main.openSettings([.advancedSettings, .pictureCacheSettings]) }
      }
    ]
  }

  /// Without a page a link leads nowhere, and is not followed.
  static func hasPage(_ route: Route) -> Bool {
    switch route {
    case .settings, .logs, .preferenceSettings, .gridSettings, .languageSettings, .advancedSettings, .pictureCacheSettings,
      .viewerSettings, .notificationSettings, .syncStatus, .whatsNew:
      true
    case .album, .space, .spaceAlbums, .spaceAlbum, .memories, .memory, .albumActivity, .albums, .spaces, .people, .person, .spacePerson, .places, .place, .map,
      .sharedLinks, .sharedLink, .partners, .partner, .lockedFolder, .folder:
      true
    default: false
    }
  }

  static let links = AccountLinks(
    documentation: "https://docs.opennoodle.de", source: "https://github.com/open-noodle/gallery",
    releases: "https://github.com/open-noodle/gallery/releases"
  )
}

/// The Library's first page. Its rows are read in its own body, so the cleanup row comes once the probe found cleanup.
private struct LibraryTab: View {
  let main: MainModel

  var body: some View {
    LibraryScreen(main.nav, rows: Registry.libraryRows(main), shelves: Registry.shelves(main))
      .task { await main.features.cleanupEntry.refresh() }
  }
}
