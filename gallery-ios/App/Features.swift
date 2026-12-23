import CoreAPI
import CoreDB
import CoreHTTP
import CoreModel
import CoreREST
import CoreSync
import FeatureActions
import FeatureAlbums
import FeatureBackup
import FeatureCleanup
import FeatureDetails
import FeatureEditor
import FeatureFolders
import FeatureLocked
import FeatureMemories
import FeaturePeople
import FeaturePhotos
import FeaturePlaces
import FeatureSharing
import FeatureSlideshow
import FeatureShell
import FeatureSearch
import FeatureSpaces
import FeatureViewer
import GalleryImages
import struct GalleryPhotos.PhotoDeleter
import GalleryStrings
import SwiftUI
import UIDesign
import UIKit
import UIMotion
import UITimeline

/// What the features do for one account. Made at its sign-in and dropped with `MainModel`, so the next account starts with none
/// of it.
@MainActor final class Features {
  let toasts = Toasts()
  let flights = Flights()
  let viewer: ViewerServices
  let readiness: ViewerReadiness
  let actions: PhotoActions
  let selection: SelectionModel
  let screen: WindowScreen
  let people: PeopleBook
  let strip: PhotoPeopleModel
  let edits: PhotoEdits
  let places: PlacesModel
  let map: MapModel
  let locations: LocationEdits
  let whereabouts = SystemWhereabouts()
  let sheets: Sheets
  /// The selection bar for grids of pages that have none of their own.
  let bars = SelectionBars()
  let albums: AlbumsFeature
  let spaces: SpacesFeature
  let addTo: AddToPresenter
  let memories: MemoriesModel
  let sharing: SharingBook
  let backup: BackupModel
  /// The Library's shelf; its page has a model of its own.
  let peopleShelf: PeopleModel
  /// The editor: whether Edit is offered, and the selection's rotation.
  let editing: EditorServices
  let editorEntry: EditorEntry
  let rotation: BatchRotation
  /// Cleanup and its row in the Library.
  let cleanup: CleanupFeature
  let cleanupEntry: CleanupLibraryEntry
  /// Slideshow and cast: the receiver is the account's, and ends with it.
  let cast: CastModel
  let slides: SlideshowServices
  weak var slideshowOpen: SlideshowController?
  /// What the open viewer pages through, for a slideshow started from it.
  weak var openSurface: (any ViewerSurface)?
  /// The locked folder: its question, and its photos from an opening to the next closing.
  let locked: LockedFeature
  /// The folder view.
  let folders: FolderBrowser
  /// Search: what the server can do, the Library's options read ahead, and the sources of results.
  let search: SearchFeature
  /// The open search's results in its page's grid; the shell owns the search itself.
  let searchSession: SearchSessionModel
  /// The field of a list's search: Albums, Spaces, People, Places.
  let listSearch = ListSearchModel()
  /// The Library: its lists, pins and the photo library's albums.
  lazy var libraryModel = makeLibrary()
  /// What the viewer is over, for its actions: the locked folder's photos are acted on as such.
  /// Where the open viewer was opened from: what its actions act in and what it offers.
  private var viewerOpening = ViewerOpening.main
  /// The space album whose selection bar shows, for its Remove from album.
  private weak var spaceAlbumInSelection: SpaceAlbumScene?
  /// Photos of the locked folder whose details were read, forgotten when it closes.
  private var lockedSeen: Set<RemoteId> = []
  /// One editor at a time: a second one would be left under the first.
  private var isEditing = false
  private let albumsPort: SyncedAlbums
  /// The photos the map has in sight, which its photos open among.
  var mapPhotos: ListPhotos?
  /// The viewer that is open, if one is.
  private(set) weak var open: ViewerController?
  /// A tap waiting for the whole picture of its photo: a second tap meanwhile opens nothing.
  private var opening = false
  /// Told once when the open viewer closes: the map lies under it.
  private var onClose: (() -> Void)?
  private let toastWindow: ToastWindow
  let core: AppCore
  let session: Session
  unowned let main: MainModel

  private var user: RemoteId { session.account.userId }
  private var isOffline: Bool { core.connection.link.value?.isAvailable != true }
  private var isReadOnly: Bool { core.appSettings.value.readOnly }
  private var capabilities: Capabilities { core.facts.state.value.capabilities }

  init(_ core: AppCore, _ session: Session, _ main: MainModel) {
    self.core = core
    self.session = session
    self.main = main
    let strings = main.strings, photos = main.photos, db = core.db, connection = core.connection
    let caller = ApiCaller(connection.transport(session))
    let window: () -> UIWindow? = { [weak photos] in photos?.grid.view?.window ?? Sheets.keyWindow() }
    let look = core.appSettings, shell = main.shell
    // A sheet is hosted outside the window's views, so it has only what is given here: a screen that reads the shell
    // (`LinkToSpaceScreen` says its toasts through it) and finds none traps.
    sheets = Sheets(window: window) { view in
      let accent = Accent.named(look.value.accent.rawValue)
      return AnyView(
        view.environment(\.strings, strings).environment(\.locale, strings.locale.locale).environment(\.accent, accent).tint(accent.color)
          .environment(shell).modifier(AppPhase())
      )
    }
    toastWindow = ToastWindow(toasts, strings: strings)

    // The viewer.
    let settings = core.appSettings, network = core.network, link = connection.link, facts = core.facts.state
    let viewerSettings: @Sendable () -> ViewerSettings = { settings.value.viewer }
    let offline: @Sendable () -> Bool = { link.value?.isAvailable != true }
    let library = DatabaseViewerLibrary(db)
    // Search results this device has no row of open from what the answer said, and are completed by their id.
    core.library.serverRows.clear()
    viewer = ViewerServices(
      library: ServerRowsLibrary(library, rows: core.library.serverRows, assets: ServerAssetCalls(caller), viewer: session.account.userId),
      // What the viewer opened is kept with the grid's previews, so it opens again without the server (G10).
      pictures: PictureLoader(
        ViewerPlaces(server: ViewerServerPictures(connection, session, store: core.library.loader.viewerPreviews)),
        settings: viewerSettings, offline: offline
      ),
      videos: VideoLoader(
        device: ViewerDeviceVideos(), streams: ServerVideos(connection, session), settings: viewerSettings,
        // Not known to this app yet: no server is asked for a route it may lack.
        offered: { false }, cost: { network.isConnected && network.use.costsNothing ? .unmetered : .metered }, offline: offline
      ),
      strings: strings, words: DateText(locale: strings.locale.locale)
    )
    viewer.settings = viewerSettings
    readiness = ViewerReadiness(TimelineSurface(photos.grid), viewer.rows)

    // Actions. A photo that is locked leaves the caches it was in.
    let lockedPhotos = DatabaseLockedPhotos(db, core.library.timelines, isOpen: core.locked.isOpen)
    let pictures = core.library.pictures, thumbs = photos.grid.thumbs
    let mutations = ForgettingLocked(mutations: core.mutations) { ids in
      let former = (try? await lockedPhotos.formerPictures(of: ids)) ?? []
      pictures.forget(former)
      await MainActor.run { for photo in former { thumbs.invalidate(photo.ref.row) } }
    }
    // Search results this device has no row of are selected and acted on like the others.
    var ports = ActionPorts(
      library: ServerRowsSelection(library, rows: core.library.serverRows), mutations: mutations, share: core.share,
      downloads: core.downloads)
    let user = session.account.userId, sync = core.sync, sessions = core.sessions
    ports.user = { user }
    ports.capabilities = { facts.value.capabilities }
    ports.tagsEnabled = { sync.preferences.value?.tags ?? false }
    ports.isOffline = offline
    ports.isReadOnly = { settings.value.readOnly }
    ports.troubleshooting = { settings.value.troubleshooting }
    ports.webAddress = { sessions.secret.map { Self.web($0.endpoint) } }
    actions = PhotoActions(ports, toasts: toasts, strings: strings)
    actions.feel = { Haptics.shared.play($0) }
    screen = WindowScreen(strings: strings, window: window)
    screen.actions = actions
    actions.screen = screen
    selection = SelectionModel(photos.grid, actions, flights, place: ActionPlace(.photos))

    // Albums and spaces.
    // What checks photos before they go into an album or a space reads search results from their answer.
    let log = core.log, timelines = ServerRowTimelines(core.library.timelines, rows: core.library.serverRows)
    let transport: @Sendable (Session) -> any HTTPTransport = { connection.transport($0) }
    let portrait: @Sendable (AlbumUser) async -> CGImage? = { person in
      guard person.hasPicture else { return nil }
      return await Self.picture(connection, session, ["users", person.id.description, "profile-image"], side: 128)
    }
    // Photos only on this device are uploaded and then put there, through the journal.
    let uploads = core.backup
    let albumsPort = SyncedAlbums(core.sessions, db, uploads: uploads, log: log, transport: transport) { sync.request() }
    self.albumsPort = albumsPort
    let spacesPort = SyncedSpaces(core.sessions, db, uploads: uploads, log: log, transport: transport) { sync.request() }
    let spaceAlbums = SyncedSpaceAlbums(spacesPort, albums: albumsPort)
    albums = AlbumsFeature(
      AlbumsPorts(
        albums: albumsPort, timelines: timelines, uploads: uploads, settings: settings, link: link, facts: facts, sync: sync,
        portrait: portrait
      ),
      main.pictures, strings: strings
    )
    spaces = SpacesFeature(
      SpacesPorts(
        spaces: spacesPort, timelines: timelines, uploads: uploads, settings: settings, session: core.sessions.state, link: link,
        facts: facts, sync: sync, portrait: portrait, spaceAlbums: spaceAlbums
      ),
      main.pictures, strings: strings
    )
    let toasts = toasts
    addTo = AddToPresenter(albums, window: window, accent: { Accent.named(look.value.accent.rawValue) }) { toasts.say($0) }

    // Memories: their videos play as the viewer's do.
    var remembering = MemoryPorts(core.memories, MemoryPictures(core.library.loader), strings: strings)
    let videos = viewer.videos
    remembering.video = { photo in
      var row = ViewerRow(ref: photo.facts.ref, createdAt: photo.facts.createdAt)
      row.isVideo = true
      return await videos.video(row).map { MemoryVideo($0.asset, keeping: $0) }
    }
    remembering.say = { toasts.say($0) }
    // Share and the heart, as the viewer has them, on the photo's own row.
    let actions = actions
    @Sendable func row(_ photo: MemoryPhoto) async -> ViewerRow? {
      photo.isHere ? (try? await library.row(photo.facts.ref.row)) ?? nil : nil
    }
    remembering.share = { photo in
      Task {
        var made = ViewerRow(ref: photo.facts.ref, createdAt: photo.facts.createdAt)
        made.isVideo = photo.facts.kind == .video
        await actions.share([await row(photo) ?? made], asks: false)
      }
    }
    remembering.isFavorite = { photo in
      guard let found = await row(photo), actions.plan(.favorite, [found], in: ActionPlace(.photos)) != nil else { return nil }
      return found.isFavorite
    }
    remembering.setFavorite = { photo, on in
      guard var found = await row(photo) else { return false }
      found.isFavorite = !on
      guard let plan = actions.plan(.favorite, [found], in: ActionPlace(.photos)) else { return false }
      return await actions.perform(plan, .action(.favorite), on: nil)
    }
    remembering.showInTimeline = { [weak main] to in
      switch to {
      case let .photos(key): main?.showInPhotos(key)
      case let .space(space, key): main?.openSpace(space, at: key)
      }
    }
    memories = MemoriesModel(remembering)

    // People, the details' edits and places.
    // Faces and the last lists stay on the device for this account, so that a page opens at once.
    let faces = KeptFaces(
      PictureCache.faces.appendingPathComponent(user.description), ServerFacePictures(connection, session)
    ) { [sessions = core.sessions] in sessions.state.value == .active(session) }
    var p = PeopleServices(server: PeopleCalls(caller), own: DatabasePeople(db), faces: faces, strings: strings)
    p.kept = KeptPeopleLists(core.cache, core.sessions, session) { log.error("people", $0, $1) }
    p.user = { user }
    p.minimumFaces = { sync.preferences.value?.minimumFaces ?? 3 }
    p.capabilities = { facts.value.capabilities }
    p.isOffline = offline
    p.isReadOnly = { settings.value.readOnly }
    p.feel = { Haptics.shared.play($0) }
    p.role = { space in
      for await now in spacesPort.space(space) { return now?.role }
      return nil
    }
    people = PeopleBook(p)
    strip = PhotoPeopleModel(people)
    peopleShelf = PeopleModel(people)
    var d = DetailsServices(server: PhotoFactsCalls(caller), texts: DatabasePeople(db), troubleshoot: DatabasePeople(db), strings: strings, toasts: toasts)
    d.user = { user }
    d.preferences = { sync.preferences.value ?? UserPreferences() }
    d.capabilities = { facts.value.capabilities }
    d.isOffline = offline
    d.isReadOnly = { settings.value.readOnly }
    d.spaces = { try await DatabaseViewerLibrary(db).spaces(with: $0, for: user) }
    d.troubleshooting = { settings.value.troubleshooting }
    d.feel = { Haptics.shared.play($0) }
    edits = PhotoEdits(d)
    var s = PlacesServices(library: DatabasePlaces(db), server: LocationCalls(caller), strings: strings, toasts: toasts)
    s.user = { user }
    s.styles = {
      let config = facts.value.config
      return MapStyles(light: config?.mapLightStyleUrl, dark: config?.mapDarkStyleUrl, isOff: !facts.value.capabilities.contains(.map))
    }
    s.isOffline = offline
    s.isReadOnly = { settings.value.readOnly }
    s.picture = { id, side in await Self.picture(connection, session, ["assets", id.description, "thumbnail"], side: side) }
    // For as long as the account is signed in: the map's options are no setting of the app yet.
    let options = Slot<MapOptions>()
    s.options = { options.value ?? MapOptions() }
    s.setOptions = { options.set($0) }
    s.feel = { Haptics.shared.play($0) }
    places = PlacesModel(s)
    map = MapModel(s)
    locations = LocationEdits(s)
    locations.whereabouts = whereabouts

    // Links, partners and activity.
    var shared = SharingServices(
      // Space links came with spaces; no fact of the server says more yet.
      links: SharedLinkCalls(caller) { facts.value.capabilities.contains(.sharedSpaces) }, partners: PartnerCalls(caller),
      synced: DatabasePartners(db), activities: ActivityCalls(caller), strings: strings
    )
    shared.user = { user }
    shared.isOffline = offline
    shared.isReadOnly = { settings.value.readOnly }
    shared.knowsSpaceLinks = { facts.value.capabilities.contains(.sharedSpaces) }
    shared.serverAddress = { sessions.secret.map { Self.web($0.endpoint) } }
    shared.externalDomain = { facts.value.config?.externalDomain }
    shared.refreshFacts = { [facts = core.facts] in await facts.refresh() }
    shared.copy = { UIPasteboard.general.string = $0 }
    shared.feel = { Haptics.shared.play($0) }
    shared.photo = { id, side in await Self.picture(connection, session, ["assets", id.description, "thumbnail"], side: side) }
    shared.avatar = { person, side in await Self.picture(connection, session, ["users", person.id.description, "profile-image"], side: side) }
    sharing = SharingBook(shared)

    // The editor: the photo without its edits, frames of the untrimmed original, the sync's word that files are ready.
    let originals = VideoLoader(
      device: nil, streams: ServerVideos(connection, session),
      settings: {
        var now = viewerSettings()
        now.originalVideo = true
        return now
      },
      offered: { false }, cost: { network.isConnected && network.use.costsNothing ? .unmetered : .metered }, offline: offline
    )
    var e = EditorServices(
      server: EditorCalls(caller), readiness: SyncEditReadiness(sync: sync), pictures: EditorServerPictures(connection: connection, session: session),
      frames: originalVideo(originals), strings: strings, toasts: toasts
    )
    e.user = { user }
    e.support = { facts.value.editorSupport }
    e.isOffline = offline
    e.isReadOnly = { settings.value.readOnly }
    e.feel = { Haptics.shared.play($0) }
    editing = e
    editorEntry = EditorEntry(e)
    rotation = BatchRotation(e)

    // Cleanup: pending marks wait in a folder of the account's.
    let cleanupCalls = CleanupCalls(caller), probe = CleanupProbe(cleanupCalls) { facts.value.cleanupKind }
    let sessionState = core.sessions.state
    cleanup = CleanupFeature(
      CleanupPorts(
        server: cleanupCalls, figures: CleanupServerFigures(caller), store: CleanupFileStore(folder: AppBase.cleanupFolder),
        user: { if case let .active(now) = sessionState.value, now == session { user.description } else { nil } },
        support: { await probe.support() }, trashEnabled: { facts.value.capabilities.contains(.trash) }, isOnline: { !offline() },
        online: {
          AsyncStream { put in
            let task = Task {
              for await now in link.values() { put.yield(now?.isAvailable == true) }
              put.finish()
            }
            put.onTermination = { _ in task.cancel() }
          }
        },
        picture: { asset, size in
          let preview = size == .preview
          guard let data = try? await connection.picture(
            session, ["assets", asset.id, "thumbnail"], query: [("size", [preview ? "preview" : "thumbnail"]), ("edited", ["true"])],
            preview ? .preview : .thumbnail
          ) else { return nil }
          return PictureFile(data).decode(long: preview ? 1440 : 320)
        },
        video: { [videos = viewer.videos] asset in
          guard asset.isVideo, let id = RemoteId(asset.id), let ref = AssetRef(row: RowKey(low: 0), remote: id) else { return nil }
          var row = ViewerRow(ref: ref, createdAt: 0)
          row.isVideo = true
          return await videos.video(row)
        },
        loadPrefs: { settings.value.cleanupPrefs }, savePrefs: { text in settings.change { $0.cleanupPrefs = text } }
      ),
      strings: strings
    )
    cleanupEntry = CleanupLibraryEntry(cleanup)

    // Slideshow and cast: pictures and videos through the viewer's loaders; the receiver's session from the server.
    let castCalls = CastCalls(caller)
    cast = CastModel(
      CastPorts(
        network: NetworkCast(),
        key: {
          let made = try await castCalls.receiverSession()
          return CastKey(token: made.token, expires: made.expires)
        },
        mediaType: { await castCalls.mediaType($0) }, server: { sessions.secret?.endpoint }
      ),
      strings: strings
    )
    let rows = viewer.rows
    slides = SlideshowServices(
      rows: { await rows.load($0) }, pictures: viewer.pictures, videos: viewer.videos, settings: settings, strings: strings,
      words: DateText(locale: strings.locale.locale)
    )
    // The locked folder: each opening reads its photos anew, through pictures that keep nothing.
    let account = "\(session.account.local)"
    let keeper = AppCore.pinKeeper(reason: { strings(S.please_auth_to_access) }) { account }
    let loader = core.library.loader, words = DateText(locale: strings.locale.locale)
    locked = LockedFeature(LockedModel(core.locked, keeper: keeper, link: link), folder: core.locked) {
      let catalog = PhotoCatalog { rows in try await lockedPhotos.facts(rows, of: user) }
      return LockedPhotos(lockedPhotos.source(), OpeningPictures(catalog, loader), strings: strings, words: words)
    }

    folders = FolderBrowser(.live(caller, connection, session, timelines: core.library.timelines), strings: strings)

    // Backup's screens. Photos the server deleted may be deleted from the device too, through their own checked path and
    // the system's question. Free up space deletes through the same checked deletion as the actions.
    let devicePictures = core.library.pictures
    backup = BackupModel(BackupPorts(
      backup: core.backup, background: core.background, catalog: core.library.device, links: connection, sessions: core.sessions,
      device: core.system,
      albumSync: LinkedAlbums(core.sessions, db, log: log, transport: transport) { sync.request() },
      closed: core.extensionUploads.state,
      deletedOnServer: PhotoDeleter.deletedOnServer(),
      thumbnail: { row, side in await devicePictures.picture(row, short: side) },
      freeUp: DatabaseFreeUp(db, core.sessions.state), deviceDeletion: core.deviceDeletion, settings: core.appSettings
    ))
    let searchCalls = SearchCalls(caller)
    var searchPorts = SearchPorts(results: searchCalls, options: searchCalls, local: core.library.timelines, rows: core.library.serverRows)
    // Results this device has no row of are asked which spaces they are in, as the web's badges are (B15); new with the session.
    let resultTimelines = core.library.timelines
    searchPorts.spaces = ResultSpaces(
      searchCalls, colors: { (try? await resultTimelines.spaceColors()) ?? [:] }, isWanted: { settings.value.spaceBadges })
    search = SearchFeature(searchPorts)
    searchSession = SearchSessionModel(search)
    connect()
  }

  /// The server's web page, without `/api`.
  nonisolated static func web(_ endpoint: String) -> String { endpoint.hasSuffix("/api") ? String(endpoint.dropLast(4)) : endpoint }

  /// A small picture of the server's, `side` pixels on its longer side.
  nonisolated static func picture(_ connection: ServerConnection, _ session: Session, _ path: [String], side: Int) async -> CGImage? {
    guard let data = try? await connection.picture(session, path, query: [], .thumbnail) else { return nil }
    return PictureFile(data).decode(long: side)
  }

  // MARK: Hooks

  private func connect() {
    let photos = main.photos, selection = selection, readiness = readiness
    photos.hooks.open = { [weak self, weak photos] key, rect, _ in
      if let photos { self?.show(key, rect, over: photos.grid) }
    }
    photos.hooks.vanished = { selection.vanished($0) }
    // The bar's search button opens search with the selection, its actions first.
    photos.hooks.selectionBar = { [weak self] _ in AnyView(SelectionBar(selection, search: { self?.searchWithSelection() })) }
    photos.hooks.rest = { readiness.prepare($0) }
    photos.hooks.tileActions = { [weak selection] in selection?.tileActions($0) ?? [] }
    // The Library's options for the first search, when the tab first shows; never in read-only mode, which has no search.
    photos.hooks.shown = { [weak self] view in
      guard let self, !self.isReadOnly else { return }
      search.warm(.photos(view))
    }
    connectSearch()
    connectActions()
    connectDetails()
    connectCollections()
    connectMemories()
    connectSharing()
    connectEditor()
    connectCleanup()
    connectSlideshow()
    connectLocked()
    connectFolders()
    connectScenes()
    let engine = core.backup
    actions.hooks.upload = { _ = try await engine.upload($0) }
    main.photos.hooks.setUpBackup = { [weak self] in self?.showBackup() }
    connectSearchActions()
    connectSearchEntries()
    // Last: the actions offer in the viewer only what has a hook by now (Add to, upload, link).
    viewer.items = ActionItems.make(actions) { [weak self] in self?.viewerOpening.place ?? ActionPlace(.photos) } + viewer.items
    main.shell.toasts = toasts
  }

  private func connectActions() {
    actions.hooks.openURL = { UIApplication.shared.open($0) }
    actions.hooks.openDownloads = { [weak self] in
      guard let self else { return }
      sheets.present(AnyView(NavigationStack { DownloadsScreen(core.downloadList) }))
    }
    viewer.items = [
      ViewerItem(.action(.viewInTimeline), S.view_in_timeline, symbol: "photo.on.rectangle.angled", needsServer: false) {
        [weak self] subject, stage in
        stage.close()
        if let row = subject.shown ?? subject.row { Task { await self?.main.showInTimeline(row) } }
      }
    ]
    viewer.isOffline = { [weak self] in self?.isOffline ?? true }
    viewer.isReadOnly = { [weak self] in self?.isReadOnly ?? true }
    let user = user, look = core.appSettings
    viewer.context = { [weak self] row, tile in
      var context = ViewerServices.plain(row, tile)
      context.isOwner = row?.owner == user
      context.troubleshooting = look.value.troubleshooting
      context.isCasting = self?.cast.isCasting ?? false
      context.album = self?.albums.viewerAlbum.map { .init(isShared: $0.isShared, isActivityEnabled: $0.isActivityEnabled) }
      return self?.viewerOpening.context(context) ?? context
    }
  }

  private func connectDetails() {
    let edits = edits, strip = strip, locations = locations
    let faces = ViewerDetailsSection("people", order: 150, shown: { strip.show($0.ref.remote, owner: $0.owner) }) { row, _ in
      AnyView(PhotoPeopleStrip(
        strip, asset: row.ref.remote, owner: row.owner, takenOn: dayOf(wallMillis: row.localDateTime ?? row.createdAt), cameFrom: nil,
        back: {}
      ))
    }
    let place = ViewerDetailsSection("place", order: 100) { row, facts in locations.section(row, facts) }
    viewer.details = [faces, place] + edits.parts().map { ViewerDetailsSection($0.id, order: $0.order, shown: $0.shown, content: $0.view) }
    viewer.editDate = { row, facts in
      edits.dateOffer(row, facts).map { ViewerDetailsButton(isEnabled: $0.isEnabled, note: $0.note, perform: $0.perform) }
    }
    viewer.detailsShown = { [weak self] row in
      if row.visibility == .locked, let id = row.ref.remote { self?.lockedSeen.insert(id) }
      edits.load(row)
    }
    viewer.overlay = { row in row.ref.remote.map { TextLayer(edits, asset: $0) } }
    viewer.showsServerText = { edits.showsText }
    viewer.items.append(
      ViewerItem(.action(.advancedInfo), S.troubleshoot, symbol: "stethoscope", needsServer: false) { subject, _ in
        if let row = subject.shown { edits.troubleshoot(row) }
      })
    let sheets = sheets
    edits.hooks.present = { sheets.present($0) }
    edits.hooks.dismiss = { sheets.dismiss() }
    edits.hooks.openAlbum = { [weak self] album in
      self?.closeViewer()
      self?.main.nav.open(.album(album.id))
    }
    edits.hooks.openSpace = { [weak self] space in
      self?.closeViewer()
      self?.main.nav.open(.space(space.id))
    }
    locations.hooks.present = { sheets.present($0) }
    locations.hooks.dismiss = { sheets.dismiss() }
    locations.hooks.openMap = { [weak self] at in
      self?.closeViewer()
      self?.main.nav.open(Route.map(at), in: .library)
    }
    actions.hooks.others[.editDateTime] = { rows, _, done in edits.editDate(rows, done: done) }
    actions.hooks.others[.tag] = { rows, _, done in edits.addTags(rows, done: done) }
    actions.hooks.others[.troubleshoot] = { rows, _, done in
      if let row = rows.first { edits.troubleshoot(row) }
      done()
    }
    actions.hooks.others[.editLocation] = { rows, _, done in locations.edit(rows, done: done) }
    people.hooks.open = { [weak self] ref in
      self?.closeViewer()
      self?.main.nav.open(ref.space.map { .spacePerson(ref.id, space: $0) } ?? .person(ref.id))
    }
    map.hooks.openPhoto = { [weak self] key, _ in
      guard let self, let list = mapPhotos else { return }
      map.cover(true)
      onClose = { [weak self] in self?.map.cover(false) }
      show(key, nil, over: LooseSurface(list.index, main.photos.grid.thumbs), opening: ViewerOpening(ActionPlace(.map)))
    }
  }

  private func connectCollections() {
    let addTo = addTo, albums = albums, spaces = spaces, nav = main.nav, actions = actions
    actions.hooks.addTo = { rows, picker, _, done in addTo.present(AddToRequest(rows.map(\.ref), picker: picker, done: done)) }
    // An album's and a space's photos open as theirs: View in timeline, and archiving keeps them on the page.
    albums.hooks.open = { [weak self] key, rect, places, album in
      let own = albums.list.all.first { $0.id == album }?.role == .owner
      self?.show(key, rect, over: places, opening: ViewerOpening(ActionPlace(own ? .ownAlbum : .otherAlbum)))
    }
    albums.hooks.spacesSection = { request, query, added in
      AnyView(spaces.addSection(request.photos, except: request.inSpace, query: query, done: added))
    }
    spaces.hooks.open = { [weak self] key, rect, places, space in
      let role = spaces.list.all.first { $0.id == space }?.role
      self?.show(key, rect, over: places, opening: ViewerOpening(ActionPlace(.space, role: role)))
    }
    let toasts = toasts
    viewer.items += [albums.coverItem { toasts.say($0) }, spaces.coverItem { toasts.say($0) }]
    spaces.hooks.addTo = { photos, space, done in addTo.present(AddToRequest(photos, picker: .albumsOnly, inSpace: space, done: done)) }
    spaces.hooks.people = { nav.open(.people(space: $0)) }
    // The shelf of a space's page scrolls inside its grid, under no navigation stack: it opens its albums through these.
    spaces.hooks.openAlbum = { nav.open(.spaceAlbum($0, album: $1)) }
    spaces.hooks.allAlbums = { nav.open(.spaceAlbums($0)) }
    // A space's albums and folders find their own way; only the bar and linking from an album are the app's.
    // The viewer's role in the space decides Remove from album, as Flutter's `canEdit` (the space's role, not the album's):
    // read while the bar is drawn, so it follows the space as it arrives.
    spaces.hooks.albumSelectionBar = { [weak self] scene in
      guard let self else { return AnyView(EmptyView()) }
      spaceAlbumInSelection = scene
      let place = ActionPlace(.spaceAlbum, role: scene.model.spaceValue?.role)
      let model = bars.model(scene.grid, actions, flights, place: place)
      if model.place != place { model.place = place }
      return AnyView(SelectionBar(model, search: { [weak self] in self?.searchWithSelection() }))
    }
    // Registered, it is offered wherever the surface lists it: a space's album, and a search in one's own album.
    let albumsPort = albumsPort
    actions.hooks.others[.removeFromAlbum] = { [weak self] rows, place, done in
      guard let self else { return }
      let remove: @MainActor ([ViewerRow]) async -> RemoveResult
      if place.surface == .spaceAlbum, let scene = spaceAlbumInSelection {
        remove = { await scene.model.remove($0.map(\.ref.row)) }
      } else if place.surface == .ownAlbum, case let .album(album)? = main.nav.search?.scope {
        remove = { await albumsPort.remove($0.compactMap(\.ref.remote), from: album).value }
      } else {
        return
      }
      Task { if await actions.removeFromAlbum(rows, remove) { done() } }
    }
    if spaces.hasSpaceAlbums {
      let sheets = sheets
      albums.hooks.linkToSpace = { album in sheets.present(AnyView(spaces.linkToSpace(album))) }
    }
  }

  private func connectMemories() {
    let memories = memories, photos = main.photos
    memories.onLane = { [weak photos] _ in photos?.laneChanged() }
    photos.hooks.lane = (view: { MemoryLaneView(memories) }, height: MemoryLaneView.height)
    photos.hooks.laneShows = { !memories.lane.isEmpty }
  }

  private func connectSharing() {
    let book = sharing, nav = main.nav, toasts = toasts, sync = core.sync
    book.hooks.say = { toasts.say($0) }
    book.hooks.partnersChanged = { sync.request() }
    book.hooks.openPartner = { nav.open(.partner($0.id)) }
    book.hooks.openPhoto = { _, album in nav.open(.album(album)) }
    viewer.items += SharingEntries.viewerItems(book, place: { _ in nil }) { [weak self] in self?.present($0) }
    actions.hooks.others[.shareLink] = { [weak self] rows, _, done in
      if let model = SharingEntries.link(book, rows: rows) { self?.present(model) }
      done()
    }
    albums.hooks.shareLink = { [weak self] album in
      guard let self else { return }
      Task {
        let role = await self.album(album)?.album.role
        if let model = SharingEntries.link(book, album: album, member: role.flatMap { AlbumRelation(rawValue: $0.rawValue) }) {
          self.present(model)
        }
      }
    }
    spaces.hooks.shareAlbumLink = { [weak self] space, album, role in
      guard let self else { return }
      Task {
        let member = await self.album(album)?.album.role
        if let model = SharingEntries.link(
          book, album: album, member: member.flatMap { AlbumRelation(rawValue: $0.rawValue) }, space: space, spaceRole: role)
        {
          self.present(model)
        }
      }
    }
    albums.hooks.activity = { nav.open(.albumActivity($0)) }
    places.hooks.openPlace = { nav.open(.place($0)) }
    places.hooks.openMap = { nav.open(Route.map($0)) }
  }

  private func connectEditor() {
    viewer.items.append(EditorItems.edit(editorEntry) { [weak self] row in self?.edit(row) })
    editorEntry.onKnown = { [weak self] _ in self?.open?.refresh() }
    let rotation = rotation
    actions.hooks.more = RotationChoice.all.map { choice in
      SelectionMore(id: "rotate-\(choice.quarterTurns)", title: choice.title, symbol: choice.symbol, shows: { rotation.isOffered }) {
        rows, done in
        Task {
          await rotation.rotate(rows, quarterTurns: choice.quarterTurns)
          done()
        }
      }
    }
  }

  /// Full screen over whatever is on top, the viewer included; it closes itself.
  private func edit(_ row: ViewerRow) {
    guard !isEditing, let id = row.ref.remote else { return }
    let model = EditorModel(editing, id: id)
    guard let host = sheets.present(AnyView(EditorScreen(model)), fullScreen: true) else { return }
    isEditing = true
    model.onClose = { [weak self, weak host] in
      self?.isEditing = false
      host?.dismiss(animated: true)
    }
  }

  private func connectCleanup() {
    let toasts = toasts, sync = core.sync
    cleanup.hooks.say = { text, undo in toasts.say(text, undo: undo) }
    cleanup.hooks.changed = { sync.request() }
    // What it trashed on the server goes from this device too, through the one way photos leave
    // it: the backup screen's for photos deleted on the server.
    let backup = backup, strings = main.strings
    cleanup.hooks.trashedOnServer = { ids in
      let assets = ids.compactMap(RemoteId.init)
      Task { @MainActor in
        let outcome = await backup.deleteCopies(of: assets) {
          let before = sync.status.value.completedAt
          sync.request()
          let end = ContinuousClock.now + .seconds(30)
          while sync.status.value.completedAt == before, ContinuousClock.now < end { try? await Task.sleep(for: .milliseconds(200)) }
        }
        guard let outcome, outcome.deleted > 0 || outcome.declined || outcome.failed else { return }
        toasts.say(strings.removed(outcome))
      }
    }
    cleanup.hooks.openInLibrary = { [weak self] asset in self?.openPhoto(asset.id) }
    // "Show that day" is not offered: the details sheet has nothing for it.
    cleanup.hooks.showDay = nil
  }

  /// The locked folder's photos open as locked ones, its selection acts as the folder's, and nothing of it stays
  /// open, in the viewer or in memory, once it closes.
  private func connectLocked() {
    let toasts = toasts, strings = main.strings, edits = edits
    locked.model.onMessage = { toasts.say(strings(FeatureLocked.text($0))) }
    locked.hooks.open = { [weak self] key, rect, grid in
      self?.show(key, rect, over: TimelineSurface(grid), opening: ViewerOpening(ActionPlace(.locked)))
    }
    // Made with the grid, or the first selection, which makes the bar appear, would pass before the model listens.
    locked.hooks.opened = { [weak self] grid in
      guard let self else { return }
      _ = bars.model(grid, actions, flights, place: ActionPlace(.locked))
    }
    locked.hooks.selectionBar = { [weak self] grid in
      guard let self else { return AnyView(EmptyView()) }
      return AnyView(SelectionBar(bars.model(grid, actions, flights, place: ActionPlace(.locked))))
    }
    locked.hooks.closed = { [weak self] in
      guard let self else { return }
      if viewerOpening.place.surface == .locked { closeViewer() }
      edits.forget(lockedSeen)
      lockedSeen = []
    }
  }

  /// A folder's photos open over its list; a breadcrumb goes back along the stack.
  private func connectFolders() {
    let list = FolderViewerList(db: core.db), nav = main.nav, thumbs = main.photos.grid.thumbs
    folders.hooks.open = { [weak self] ids, at in
      Task { [weak self] in
        let (index, keys) = await list.index(ids)
        guard let self, let key = keys[at] else { return }
        show(key, nil, over: LooseSurface(index, thumbs), opening: ViewerOpening(ActionPlace(.photos), origin: .other))
      }
    }
    folders.hooks.goTo = { nav.goToFolder($0) }
  }

  /// Cleanup's pages come as a sheet with a stack of their own, as backup's do: the shell's stack holds routes alone. With a
  /// queue (the Cleanup widget's rows), that queue's page is open over the overview, which Back returns to.
  func showCleanup(on queue: CleanupQueue? = nil) {
    sheets.present(AnyView(CleanupSheet(cleanup: cleanup, path: queue.map { [CleanupRoute.queue($0)] } ?? [])))
  }

  /// A photo a link names, with the page of the album the link names under it. A locked photo never opens: the
  /// timeline's rows leave it out.
  func openLinked(_ id: RemoteId, album: RemoteId?) {
    if let album { main.nav.open(.album(album)) }
    openPhoto("\(id)", opening: .deepLink)
  }

  /// A photo a link names within a collection (a widget's, `asset?id=…&in=album:…`): the collection's page, with the photo open
  /// among its photos, so that one outside the main timeline (archived, someone else's) opens too. A person's page opens with the
  /// photo over it from the main timeline, which holds the people's photos the People page shows. Right after a sign-in the photo
  /// arrives with the first sync.
  func openWithin(_ id: RemoteId, _ collection: PhotoCollection) {
    closeViewer()
    main.nav.endSearch()
    let scope: TimelineScope, opening: ViewerOpening
    switch collection {
    case let .album(album):
      main.nav.open(.album(album))
      scope = .album(album)
      let own = albums.list.all.first { $0.id == album }?.role == .owner
      opening = ViewerOpening(ActionPlace(own ? .ownAlbum : .otherAlbum))
    case let .space(space):
      main.nav.open(.space(space), in: main.nav.bar.places.contains(.spaces) ? .spaces : .library)
      scope = .space(space)
      opening = ViewerOpening(ActionPlace(.space, role: spaces.list.all.first { $0.id == space }?.role))
    case let .person(person):
      main.nav.open(.person(person))
      return openPhoto("\(id)")
    case let .spacePerson(space, person):
      main.nav.open(.spacePerson(person, space: space))
      return openPhoto("\(id)")
    }
    let timelines = core.library.timelines, thumbs = main.photos.grid.thumbs
    Task { [weak self] in
      var found: RowKey?
      for _ in 0..<60 {
        found = try? await timelines.row(of: id)
        if found != nil || Task.isCancelled { break }
        try? await Task.sleep(for: .milliseconds(500))
      }
      guard let key = found, let index = await Self.index(timelines.open(scope), holding: key) else { return }
      // The viewer that was open closes first.
      for _ in 0..<30 where self?.open != nil { try? await Task.sleep(for: .milliseconds(50)) }
      self?.show(key, nil, over: LooseSurface(index, thumbs), opening: opening)
    }
  }

  /// The collection's photos once they hold `key`, for 20 seconds at most.
  private static func index(_ source: any TimelineSource, holding key: RowKey) async -> TimelineIndex? {
    await withTaskGroup(of: TimelineIndex?.self) { group in
      group.addTask {
        for await state in source.states() {
          guard case let .ready(snapshot) = state else { continue }
          let index = TimelineIndex(snapshot)
          if index.find(key) != nil { return index }
        }
        return nil
      }
      group.addTask {
        try? await Task.sleep(for: .seconds(20))
        return nil
      }
      let first = await group.next() ?? nil
      group.cancelAll()
      return first
    }
  }

  /// A link to search (a widget's): the Library's search, with the keyboard up.
  func searchFromLink() {
    closeViewer()
    main.nav.searchFromLink()
    if main.nav.search != nil { searchSession.isTyping = true }
  }

  /// A photo of the timeline in the viewer, over whatever is on top. One the timeline does not show is not opened.
  private func openPhoto(_ asset: String, opening: ViewerOpening = .main) {
    guard let id = RemoteId(asset) else { return }
    let timelines = core.library.timelines, grid = main.photos.grid
    Task { [weak self] in
      guard let key = try? await timelines.row(of: id), grid.index.find(key) != nil else { return }
      self?.show(key, nil, over: LooseSurface(grid.index, grid.thumbs), opening: opening)
    }
  }

  /// Backup's screens bring their own navigation stack, so they come as a sheet.
  func showBackup() {
    let core = core, main = main, shell = main.shell, sheets = sheets
    sheets.present(AnyView(BackupScreen(backup, links: BackupLinks(
      // A grid of its own: the shell's tabs do not know of it.
      albumPage: { AnyView(Registry.deviceAlbum(main, $0, name: $1, place: "backup").environment(main.stage)) },
      // A single photo of the device has no page of its own yet.
      openPhoto: { _ in },
      signIn: { Task { await core.signIn.signOut() } },
      approveNetwork: {
        sheets.dismiss()
        shell.isAccountOpen = true
      },
      say: { shell.say($0) },
      close: { sheets.dismiss() }
    ))))
  }

  /// An album as synced, once.
  func album(_ id: RemoteId) async -> AlbumDetails? {
    for await now in albumsPort.album(id) { return now }
    return nil
  }

  private func present(_ model: NewLinkModel) {
    let sheets = sheets
    sheets.present(AnyView(NavigationStack { NewLinkPage(model) { sheets.dismiss() } }))
  }

  /// Once the window is there.
  func attach(_ scene: UIWindowScene?) {
    toastWindow.attach(to: scene)
    locked.cover.attach(to: scene)
  }

  // MARK: The viewer

  func show(_ key: RowKey, _ rect: CGRect?, over grid: TimelineModel, opening: ViewerOpening = .main) {
    show(key, rect, over: TimelineSurface(grid), opening: opening)
  }

  /// A grid of a page that hands on only where its photos stand.
  func show(_ key: RowKey, _ rect: CGRect?, over places: any PhotoPlaces, opening: ViewerOpening = .main) {
    if let grid = (places as? GridView)?.timeline { show(key, rect, over: grid, opening: opening) }
  }

  /// `opening` says what the viewer offers: a photo of the trash has Restore, one of an album View in timeline.
  func show(
    _ key: RowKey, _ rect: CGRect?, over surface: any ViewerSurface, opening from: ViewerOpening = .main, waited: Bool = false
  ) {
    guard open == nil, !opening, let window = main.photos.grid.view?.window ?? Sheets.keyWindow() else { return }
    let covers = surface.thumbs.covers
    // Once: a picture that cannot be had opens as before, rather than being waited for again and again.
    if !waited, covers.peek(key, .small) == nil, covers.peek(key, .large) == nil {
      opening = true
      Task { @MainActor [weak self] in
        await Self.wait(for: key, covers, most: .milliseconds(180))
        self?.opening = false
        self?.show(key, rect, over: surface, opening: from, waited: true)
      }
      return
    }
    // Before the controller, which asks for the context of its first photo.
    viewerOpening = from
    let controller = ViewerController(viewer, over: surface, at: key, from: rect, kind: from.kind)
    openSurface = surface
    controller.onClosed = { [weak self] _ in
      self?.viewerOpening = .main
      self?.albums.viewerClosed()
      self?.spaces.viewerClosed()
      self?.open = nil
      // The cast and Spatial Scene follow the photo in front.
      self?.viewer.shown?(nil)
      self?.onClose?()
      self?.onClose = nil
    }
    open = controller
    ViewerPresenter.present(controller, in: window)
  }

  func closeViewer() { open?.close() }

  /// Until the small whole picture is in memory, or for so long at most, whichever comes first.
  private static func wait(for key: RowKey, _ covers: Covers, most: Duration) async {
    // Not awaited: a slow load goes on for the next time, and the wait ends on time.
    Task.detached(priority: .userInitiated) { _ = await covers.load(key, .small) }
    let end = ContinuousClock.now + most
    while covers.peek(key, .small) == nil, ContinuousClock.now < end { try? await Task.sleep(for: .milliseconds(8)) }
  }
}

/// Cleanup in a sheet, on the overview or on one of its queues.
private struct CleanupSheet: View {
  let cleanup: CleanupFeature
  @State var path: [CleanupRoute]

  var body: some View {
    NavigationStack(path: $path) { OverviewScreen(cleanup).cleanupDestinations(cleanup) }
  }
}
