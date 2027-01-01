import CoreAPI
import CoreDB
import CoreModel
import FeatureActions
import FeatureAlbums
import FeatureBackup
import FeatureCleanup
import FeatureFolders
import FeatureLibrary
import FeatureLocked
import FeatureMemories
import FeaturePeople
import FeaturePhotos
import FeaturePlaces
import FeatureSettings
import FeatureSharing
import FeatureShell
import FeatureSpaces
import FeatureTags
import GalleryStrings
import SwiftUI
import UIDesign
import UITimeline

/// What the features bring to the shell: the places, rows and destinations of albums, spaces, the library, search, the
/// backup's row and mark, the viewer and the memory lane.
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
      // Pages of the Library the user may put in the bar (`BarScreen`), each the first page of its own stack.
      ShellTab(.people, root: { page(main, .people()) }),
      ShellTab(.places, root: { page(main, .places) }),
      ShellTab(.map, root: { page(main, .map) }),
      ShellTab(.memories, root: { page(main, .memories) }, tapped: { f.memories.refresh() }),
      ShellTab(.favorites, root: { listPage(main, .favorites) }),
      ShellTab(.folders, root: { page(main, .folder(FolderTree.top)) }),
      ShellTab(.archive, root: { listPage(main, .archive) }),
      // Offered only where the server keeps a trash, as the Library's row (`ShellBar.hasTrash`).
      ShellTab(.trash, root: { listPage(main, .trash) }),
      ShellTab(.sharedLinks, root: { page(main, .sharedLinks) }),
      ShellTab(.partners, root: { page(main, .partners) }),
      // Its pages are of its own kind, so it brings its own stack, as when it opens over the Library.
      ShellTab(.cleanup, hasOwnStack: true, root: {
        AnyView(NavigationStack { OverviewScreen(f.cleanup).cleanupDestinations(f.cleanup).galleryLogoBar().shellToolbar() })
      }),
      // Search is a button, not a page: it opens a search on the page the user is on. This is never shown.
      ShellTab(.search, root: { AnyView(EmptyView()) }),
    ]
  }

  /// One of the Library's lists as the first page of a place of the bar, its grid registered under that place.
  private static func listPage(_ main: MainModel, _ which: LibraryList) -> AnyView {
    let place = ShellPlace(rawValue: which.rawValue) ?? .library
    return AnyView(list(main, place, opening: .list(which), empty: empty(main, which)) { LibraryListTimeline(which, viewer: $0) }
      .modifier(LibraryListChrome(main.features.libraryModel, which)).shellToolbar())
  }

  /// A destination as the first page of a place of the bar.
  private static func page(_ main: MainModel, _ route: Route) -> AnyView {
    let view = destinations(main).lazy.compactMap { $0(route) }.first ?? AnyView(EmptyView())
    return AnyView(view.shellToolbar())
  }

  /// The quiet group, in its order. Read in the Library's body, so counts and rows follow what they show.
  fileprivate static func libraryRows(_ main: MainModel) -> [LibraryRow] {
    let f = main.features!, library = f.libraryModel, capabilities = main.core.facts.state.value.capabilities
    let hasSpaces = capabilities.contains(.sharedSpaces)
    func count(_ list: LibraryList) -> @MainActor () -> String? { { library.summary(list).map { $0.count.formatted() } } }
    func list(_ list: LibraryList, _ id: String) -> LibraryRow {
      LibraryRow(id, LibraryModel.symbol(list), LibraryModel.title(list), .photoList(list), detail: count(list))
    }
    // Each partner's photos, by name (`library.page.dart`).
    let partners = library.partners.map { partner in
      LibraryRow(
        "partner-\(partner.id)", "person.crop.circle", S.partner_list_user_photos, .partner(partner.id),
        text: main.strings(S.partner_list_user_photos, ["user": .text(partner.user.name)])
      )
    }
    // A server without the folder shows no row for it.
    let locked = capabilities.contains(.lockedFolder) ? [LibraryRow("locked", "lock", S.locked_folder, .lockedFolder)] : []
    // Only where the server keeps a trash.
    let trash = library.isOffered(.trash) ? [list(.trash, "trash")] : []
    let entry = f.cleanupEntry
    // Only where the probe found cleanup on the server (`library_cleanup_button.dart`).
    let cleanup = entry.isShown ? [
      LibraryRow(
        "cleanup", "sparkles", S.cleanup, .cleanup, open: { f.showCleanup() }
      )
    ] : []
    // Their shelves stand for Albums and Spaces; while one has none, its row is the way to the page, to make one.
    let albums = f.albums.list.shown.isEmpty ? [LibraryRow("albums", "rectangle.stack", S.albums, .albums, place: .albums)] : []
    let spaces = hasSpaces && f.spaces.list.shown.isEmpty
      ? [LibraryRow("spaces", "person.2", S.spaces, .spaces, place: .spaces)] : []
    let device = LibraryRow(
      "device", "iphone", S.on_this_device, .deviceAlbums, detail: { library.deviceAlbumCount?.formatted() }
    )
    return partners + albums + spaces + [list(.recentlyTaken, "recently-taken"), list(.archive, "archive")] + locked + trash + [
      LibraryRow("shared-links", "link", S.shared_links, .sharedLinks),
      LibraryRow("partners", "person.2.circle", S.partners, .partners),
      // Every server has it, as Flutter's Library always shows it.
      LibraryRow("folders", "folder", S.folders, .folder(FolderTree.top)),
      device,
    ] + cleanup + [
      // Backup's screens have a stack of their own.
      LibraryRow("backup", "icloud.and.arrow.up", S.backup, .backup) { f.showBackup() },
    ]
  }

  /// The shelves, with the pinned row first: pinned, Albums and Spaces when the bar does not show them, the quick
  /// tiles, people, places with the map, memories. Free up space is a page of backup's, so it has no row here.
  fileprivate static func shelves(_ main: MainModel) -> [LibraryShelf] {
    let f = main.features!, nav = main.nav, library = f.libraryModel, thumbs = main.pictures.thumbs
    let hasSpaces = main.core.facts.state.value.capabilities.contains(.sharedSpaces)
    return [
      LibraryShelf { AnyView(PinnedRow(library, thumbs: thumbs) { nav.open($0) }) },
      LibraryShelf(place: .albums) {
        AnyView(AlbumsShelf(f.albums, all: { nav.open(.albums) }) { nav.open(.album($0)) })
      },
    ] + (hasSpaces ? [
      LibraryShelf(place: .spaces) { AnyView(SpacesShelf(f.spaces, all: { nav.open(.spaces) }) { nav.open(.space($0)) }) }
    ] : []) + [
      LibraryShelf { AnyView(QuickTiles(library, thumbs: thumbs) { nav.open($0) }) },
      LibraryShelf { AnyView(PeopleShelf(f.peopleShelf) { nav.open(.people()) }) },
      LibraryShelf { AnyView(PlacesOnShelf(places: f.places, nav: nav, strings: main.strings)) },
      LibraryShelf { AnyView(TagsShelf(f.tags, thumbs: thumbs) { nav.open($0) }) },
      LibraryShelf { AnyView(MemoriesShelf(f.memories) { nav.open(.memories) }) },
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
          AnyView(f.spaces.albumPage(id, album: album))
        case .albums: AnyView(AlbumsScreen(f.albums) { nav.open(.album($0)) })
        // From the account sheet, while the bar has no Library: over the page that is open.
        case .library: AnyView(LibraryTab(main: main))
        case .spaces: AnyView(SpacesScreen(f.spaces) { nav.open(.space($0)) })
        case .memories: AnyView(MemoryListScreen(f.memories))
        case let .albumActivity(id): AnyView(AlbumActivity(features: f, album: id))
        case .lockedFolder: AnyView(LockedFolderPage(f.locked))
        case let .folder(path): AnyView(FolderPage(f.folders, path: path))
        // The Library's lists and the photo library's albums, from the database: they open without the server.
        case let .photoList(which):
          AnyView(
            list(main, .library, opening: .list(which), empty: empty(main, which)) { LibraryListTimeline(which, viewer: $0) }
              .modifier(LibraryListChrome(f.libraryModel, which))
          )
        case .deviceAlbums: AnyView(DeviceAlbumsPage(f.libraryModel) { nav.open($0) })
        case let .deviceAlbum(id): AnyView(deviceAlbum(main, id))
        default: nil
        }
      },
      { route in
        switch route {
        case let .people(space): AnyView(Kept { PeopleModel(f.people, space: space) } content: { PeoplePage($0) })
        case let .person(id): person(main, f, PersonRef(id, space: nil))
        case let .spacePerson(id, space): person(main, f, PersonRef(id, space: space))
        case .places: AnyView(PlacesPage(f.places))
        case let .place(city):
          AnyView(PlacePage(f.places, city: city) {
            list(main, nil, opening: ViewerOpening(ActionPlace(.place))) { viewer in PlaceTimeline(viewer: viewer, city: city) }
          })
        case let .tags(path): AnyView(TagsPage(f.tags, path: path, thumbs: main.pictures.thumbs) { nav.open($0) })
        case let .tag(path, ids): AnyView(tag(main, f, path, ids))
        case .map, .mapAt:
          AnyView(MapPage(f.map, whereabouts: f.whereabouts, at: route.coordinate) { bounds in
            let options = f.map.options, places = f.map.places
            return AnyView(
              // One grid while the map moves: each rest reads the photos in sight into it, never a new grid (and a flash).
              list(main, .library, opening: ViewerOpening(ActionPlace(.map)), key: MapList(bounds: bounds, places: places), made: { f.mapPhotos = $0 }) { viewer in
                MapTimeline(viewer: viewer, options: options, bounds: bounds, places: places, now: Int64(Date().timeIntervalSince1970 * 1000))
              }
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
                list(main, .library, opening: ViewerOpening(ActionPlace(.partner))) { _ in PartnerTimeline(partner: id) }
              }
            }
          })
        default: nil
        }
      },
    ]
  }

  /// A person's page. One of the viewer's own people: their photos from the faces synced with them. A space's person has no
  /// faces here, so the page lists no photos; its search asks the server for them.
  private static func person(_ main: MainModel, _ f: Features, _ ref: PersonRef) -> AnyView {
    AnyView(Kept { PersonModel(f.people, ref) } content: { model in
      PersonPage(model) {
        let opening = ViewerOpening(ActionPlace(.person))
        if let space = ref.space {
          let timelines = main.core.library.timelines, server = f.people.services.server
          ListPhotosGrid(
            { timelines.spacePerson(ref.id, in: space) { try await server.photos(of: ref.id, in: space) } }, main.pictures,
            place: nil
          ) { key, rect, _, grid in f.show(key, rect, over: grid, opening: opening) }
        } else {
          list(main, nil, opening: opening) { _ in PersonTimeline(person: ref.id) }
        }
      }
    })
  }

  /// A tag's photos, which the server names: the last it named at once, and without it.
  private static func tag(_ main: MainModel, _ f: Features, _ path: String, _ ids: [RemoteId]) -> some View {
    let timelines = main.core.library.timelines, calls = f.tagCalls, tags = f.tags
    let bar: ((TimelineModel) -> AnyView)? = main.shell.readOnly ? nil : {
      AnyView(SelectionBar(f.bars.model($0, f.actions, f.flights, place: ActionPlace(.place, keepsArchived: true))))
    }
    return TagPage(path) {
      ListPhotosGrid(
        { timelines.named(kept: { await calls.keptPhotos(path) }) { try await calls.photos(path, ids: tags.ids(path, or: ids)) } },
        main.pictures, place: nil, made: { f.tagPhotos = $0 },
        selectionBar: bar
      ) { key, rect, _, grid in f.show(key, rect, over: grid, opening: ViewerOpening(ActionPlace(.place, keepsArchived: true))) }
    }
  }

  /// A list with no page of its own, as a grid whose photos open in the viewer as the list's (`opening`: the trash's with
  /// Restore, the others' with View in timeline).
  private static func list(
    _ main: MainModel, _ place: ShellPlace?, opening: ViewerOpening, key: AnyHashable? = nil, empty: (symbol: String, title: String, text: String)? = nil,
    made: @escaping (ListPhotos) -> Void = { _ in }, _ query: @escaping @Sendable (RemoteId) -> any DatabaseTimeline
  ) -> some View {
    let f = main.features!, timelines = main.core.library.timelines
    return ListPhotosGrid(
      { timelines.open(.main(.both), query) }, main.pictures, place: place?.rawValue, key: key, empty: empty, made: made
    ) { key, rect, _, grid in f.show(key, rect, over: grid, opening: opening) }
  }

  /// What one of the Library's lists says while it is empty.
  private static func empty(_ main: MainModel, _ which: LibraryList) -> (symbol: String, title: String, text: String) {
    let words = LibraryModel.empty(which)
    return (words.symbol, main.strings(words.title), words.text.map { main.strings($0) } ?? "")
  }

  /// An album of the photo library, whatever was chosen for backup.
  static func deviceAlbum(_ main: MainModel, _ id: String, name: String? = nil, fromBackup: Bool = false) -> some View {
    let f = main.features!, timelines = main.core.library.timelines
    let named = name ?? f.libraryModel.deviceAlbums?.first { $0.id == id }?.name ?? ""
    let bar = fromBackup || main.shell.readOnly ? nil : f.deviceAlbumBar
    // Under a line of its own the grid starts below the bar (see `LibraryListChrome`).
    return VStack(spacing: 0) {
      Color.clear.frame(height: 1).accessibilityHidden(true)
      ListPhotosGrid(
        { timelines.open(.deviceAlbum(id)) }, main.pictures, place: fromBackup ? "backup" : nil,
        selectionBar: bar
      ) { key, rect, _, grid in
        f.show(key, rect, over: grid, opening: ViewerOpening(ActionPlace(.deviceAlbum)))
      }
    }
    .navigationTitle(named.isEmpty ? main.strings(S.on_this_device) : named)
    .inlineTitle()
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
    // The way to the Library's pages when the user took it out of the bar: pushed in the tab that is open, as its pages are.
    let library = main.nav.bar.places.contains(.library) ? [] : [
      AccountRow("library", ShellPlace.library.symbol, S.collections, text: { nil }) {
        main.shell.isAccountOpen = false
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.35) { main.nav.open(.library) }
      }
    ]
    // Only while something is under way or waits.
    guard let loading = main.loading, loading.isWorthSaying else { return library + [backup] }
    return library + [backup,
      AccountRow("picture-cache", "photo.stack", S.picture_cache_title, text: { [strings = main.strings] in loading.line(strings) }) {
        DispatchQueue.main.async { main.openSettings([.advancedSettings, .pictureCacheSettings]) }
      }
    ]
  }

  /// Without a page a link leads nowhere, and is not followed.
  static func hasPage(_ route: Route) -> Bool {
    switch route {
    case .settings, .logs, .preferenceSettings, .gridSettings, .languageSettings, .advancedSettings, .networkingSettings, .pictureCacheSettings,
      .viewerSettings, .notificationSettings, .syncStatus, .whatsNew:
      true
    case .library, .album, .space, .spaceAlbums, .spaceAlbum, .memories, .memory, .albumActivity, .albums, .spaces, .people, .person, .spacePerson, .places, .place, .map, .tags, .tag,
      .sharedLinks, .sharedLink, .partners, .partner, .lockedFolder, .folder, .photoList, .deviceAlbums, .deviceAlbum:
      true
    default: false
    }
  }

  static let links = AccountLinks(
    documentation: "https://docs.opennoodle.de", source: "https://github.com/open-noodle/gallery",
    releases: "https://github.com/open-noodle/gallery/releases"
  )
}

/// Which photos the map lists: those in sight, of the places searched.
private struct MapList: Hashable {
  let bounds: MapBounds
  let places: Set<String>?
}

/// The Library's first page. Its rows are read in its own body, so the cleanup row comes once the probe found cleanup.
private struct LibraryTab: View {
  let main: MainModel

  var body: some View {
    LibraryScreen(main.nav, rows: Registry.libraryRows(main), shelves: Registry.shelves(main))
      .task { await main.features.cleanupEntry.refresh() }
      .task { await main.features.libraryModel.run() }
  }
}

/// Places with the way to the map, where the viewer has photos with a place.
private struct PlacesOnShelf: View {
  let places: PlacesModel
  let nav: ShellModel
  let strings: Strings

  var body: some View {
    VStack(alignment: .leading, spacing: 0) {
      if places.hasSome {
        ShelfTitle(strings(S.places), action: (strings(S.map), { nav.open(.map) })) { nav.open(.places) }
        PlacesShelf(places, isLabelled: false) { nav.open(.places) }.padding(.horizontal, 18)
      } else {
        // Something to hang the reading on: modifiers of what draws nothing reach no view.
        Color.clear.frame(height: 0).accessibilityHidden(true)
      }
    }
    .task { places.appear() }
  }
}
