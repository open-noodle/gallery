import CoreAPI
import CoreDB
import CoreModel
import CoreREST
import FeatureActions
import FeatureLibrary
import FeatureShell
import FeatureViewer
import Foundation
import UIMotion
import UITimeline

/// The Library's own model: its lists from the database, the photo library's albums, partners, pins in the app's settings,
/// and the faces of albums and spaces for the pinned row.
extension Features {
  func makeLibrary() -> LibraryModel {
    let core = core, session = session, user = session.account.userId, db = core.db
    let timelines = core.library.timelines, settings = core.appSettings, facts = core.facts.state, link = core.connection.link
    var s = LibraryServices(
      open: { list in timelines.open(.main(.both)) { LibraryListTimeline(list, viewer: $0) } }, strings: main.strings
    )
    s.deviceAlbums = { core.library.device.albums(session.account) }
    s.partners = { (try? await DatabasePartners(db).partners(of: user).sharedBy) ?? [] }
    // What another account pinned on this device is neither shown nor built on.
    let owner = "\(session.account.userId)/\(session.account.local)"
    s.pins = { settings.value.pins(of: owner) }
    s.setPins = { pins in settings.change { $0.libraryPins = pins; $0.libraryPinsOf = owner } }
    // The Collections page's arrangement, one per account as the pins are.
    s.layout = { settings.value.libraryLayout(of: owner) }
    s.setLayout = { text in settings.change { $0.libraryLayout = text; $0.libraryLayoutOf = owner } }
    s.capabilities = { facts.value.capabilities }
    // Albums and Spaces the user has not touched: shown while the bar does not show their place, read on every draw.
    let nav = main.nav
    s.untouchedShown = { section in
      let place: ShellPlace? = switch section {
      case .albums: .albums
      case .spaces: .spaces
      default: nil
      }
      guard let place else { return true }
      return MainActor.assumeIsolated { LibraryShelf.isShown(place, bar: nav.bar.places) }
    }
    s.trashDays = { facts.value.config?.trashDays }
    s.isOffline = { link.value?.isAvailable != true }
    s.isReadOnly = { settings.value.readOnly }
    s.trash = LibraryTrashCalls(ApiCaller(core.connection.transport(session)))
    let albums = albums, spaces = spaces, toasts = toasts, sync = core.sync
    s.faces = { route in
      switch route {
      case let .album(id):
        albums.list.all.first { $0.id == id }.map {
          PinFace($0.name, cover: $0.cover, color: $0.coverColor, symbol: "rectangle.stack", count: $0.photos)
        }
      case let .space(id):
        spaces.list.all.first { $0.id == id }.map {
          PinFace($0.name, cover: $0.cover, color: $0.coverColor, symbol: "person.2", count: $0.photos)
        }
      default: nil
      }
    }
    s.candidates = {
      albums.list.all.map { (Route.album($0.id), $0.name) } + spaces.list.all.map { (Route.space($0.id), $0.name) }
    }
    // Their lists are read by their pages and shelves only; the pin sheet reads them itself while it is open.
    s.readCandidates = {
      async let albumList: Void = albums.list.run()
      async let spaceList: Void = spaces.list.run()
      _ = await (albumList, spaceList)
    }
    // A pin's mosaic reads its page's photos where that page reads them: all from the database. A space's person has none
    // here (its page waits for the server's search), so its pin stays its cover.
    s.photos = { route in
      switch route {
      case let .album(id): timelines.open(.album(id))
      case let .space(id): timelines.open(.space(id))
      case let .person(id): timelines.open(.main(.both)) { _ in PersonTimeline(person: id) }
      case let .partner(id): timelines.open(.main(.both)) { _ in PartnerTimeline(partner: id) }
      case let .photoList(list): timelines.open(.main(.both)) { LibraryListTimeline(list, viewer: $0) }
      case let .deviceAlbum(id): timelines.open(.deviceAlbum(id))
      default: nil
      }
    }
    // A mosaic's photo opens the viewer over the Collections page, swiping through the pinned page's photos, with what that
    // page's viewer offers; the page is not pushed underneath, so closing it is back on Collections.
    let thumbs = main.pictures.thumbs
    s.openPhoto = { [weak self] route, photos, at in
      guard at >= 0, at < photos.count else { return }
      let opening: ViewerOpening = switch route {
      case let .album(id): ViewerOpening(ActionPlace(albums.list.all.first { $0.id == id }?.role == .owner ? .ownAlbum : .otherAlbum))
      case let .space(id): ViewerOpening(ActionPlace(.space, role: spaces.list.all.first { $0.id == id }?.role))
      case .person: ViewerOpening(ActionPlace(.person))
      case .partner: ViewerOpening(ActionPlace(.partner))
      case let .photoList(list): .list(list)
      case .deviceAlbum: ViewerOpening(ActionPlace(.deviceAlbum))
      default: .main
      }
      let key = photos.key(at)
      // Not over the pinned page: what only that page's viewer offers (Set as album or space cover, which work on the page's
      // own model) is not offered here, whatever page the viewer was last opened over.
      self?.albums.viewerClosed()
      self?.spaces.viewerClosed()
      Task { @MainActor [weak self] in
        // Off the main thread, as a grid's index is: a long list's key table takes milliseconds.
        let index = await Task.detached { TimelineIndex(photos) }.value
        self?.show(key, nil, over: LooseSurface(index, thumbs), opening: opening)
      }
    }
    s.changed = { sync.request() }
    s.say = { toasts.say($0) }
    s.feel = { Haptics.shared.play($0) }
    return LibraryModel(s)
  }
}
