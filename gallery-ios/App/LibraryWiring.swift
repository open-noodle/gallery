import CoreAPI
import CoreDB
import CoreModel
import CoreREST
import FeatureLibrary
import FeatureShell
import Foundation
import UIMotion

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
        albums.list.all.first { $0.id == id }.map { PinFace($0.name, cover: $0.cover, color: $0.coverColor, symbol: "rectangle.stack") }
      case let .space(id):
        spaces.list.all.first { $0.id == id }.map { PinFace($0.name, cover: $0.cover, color: $0.coverColor, symbol: "person.2") }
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
    s.changed = { sync.request() }
    s.say = { toasts.say($0) }
    s.feel = { Haptics.shared.play($0) }
    return LibraryModel(s)
  }
}
