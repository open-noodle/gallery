import CoreAPI
import CoreModel
import CoreREST
import FeaturePeople
import FeatureSearch
import FeatureShell
import FeatureSpaces
import GalleryStrings
import UIDesign
import UITimeline

extension Features {
  /// Search where you are: the shell asks the page on top what it searches and where its grid stands;
  /// the open search's results go to that grid; the field's changes and ✕ go back to the shell, which owns the search.
  func connectSearch() {
    let nav = main.nav, stage = main.stage, photos = main.photos, user = session.account.userId, people = people
    nav.searchable = { [weak stage, weak photos] place, route in
      guard let photos else { return .none }
      switch PageSearch(route, view: photos.model.view, user: user) {
      case let .scope(scope):
        // The Photos tab's grid is there when another tab is shown, and kept where it stood.
        let grid = place == .photos && route == nil ? photos.grid : stage?.grid(of: place.rawValue)
        return .page(scope, anchor: grid?.place.map { SearchAnchor(key: $0.key, y: $0.y) })
      case .list: return .list
      case .none: return .none
      }
    }
    searchSession.change = { [weak nav] change in nav?.changeSearch(change) }
    searchSession.close = { [weak nav] in nav?.endSearch() }
    // The bar's Search opens with the keyboard, as the lists' own searches do.
    nav.searchStarted = { [weak searchSession] in searchSession?.isTyping = true }
    // People lend their pictures of faces and who was updated last.
    searchSession.faces = people.faces
    // The Filters page's layout and the quick filters, one per device.
    let settings = core.appSettings
    searchSession.storedLayout = { settings.value.searchLayout }
    searchSession.storeLayout = { text in settings.change { $0.searchLayout = text } }
    // The pickers' sorts, as the user left them.
    searchSession.prefs = settings.value.searchSheetPrefs
    searchSession.storePrefs = { prefs in settings.change { $0.searchSheetPrefs = prefs } }
    searchSession.recentPeople = { [weak people] in people?.recentlyUpdated() ?? [] }
    connectTyping()
    connectListSearch()
    searchSession.name = { scope in
      switch scope {
      case let .person(id): people.best(PersonRef(id)).flatMap { $0.hasName ? $0.name : nil }
      case let .spacePerson(space, id): people.best(PersonRef(id, space: space)).flatMap { $0.hasName ? $0.name : nil }
      default: nil
      }
    }
  }

  /// List search: the Albums, Spaces, People and Places lists search themselves with the field at the
  /// bottom. Their own models hold what is typed and filter by it; the field reads and writes it through a port per list.
  private func connectListSearch() {
    let nav = main.nav, shell = main.shell, albums = albums.list, spaces = spaces.list, people = people, places = places, map = map
    // A page whose list is only its own: the shell holds what is typed, and the page reads it from there and filters itself.
    let page = { (route: Route, placeholder: StringKey) in
      ListSearchPort(
        query: { ListQuery(text: shell.typed(on: route)) }, set: { shell.typed = TypedOnPage(page: route, text: $0.text) }, people: nil,
        counted: "", placeholder: placeholder, start: { shell.typed = TypedOnPage(page: route, text: "") }, end: { shell.typed = nil })
    }
    listSearch.close = { [weak nav] in nav?.endListSearch() }
    listSearch.port = { route in
      switch route {
      case .albums:
        ListSearchPort(
          query: { albums.listQuery }, set: { albums.listQuery = $0 }, people: { albums.people }, counted: "albums_count",
          placeholder: S.search_albums, start: { albums.startSearch() }, end: { albums.endSearch() })
      case .spaces:
        ListSearchPort(
          query: { spaces.listQuery }, set: { spaces.listQuery = $0 }, people: { spaces.people }, counted: "spaces_result_count",
          placeholder: S.spaces_search_hint, token: { token, tr in tr(S.search_with_member, ["name": .text(token.name)]) },
          start: { spaces.startSearch() }, end: { spaces.endSearch() })
      case .people:
        ListSearchPort(
          query: { ListQuery(text: people.search) }, set: { people.search = $0.text }, people: nil, counted: "",
          placeholder: S.search_people, start: { people.startSearch() }, end: { people.endSearch() })
      case .places:
        ListSearchPort(
          query: { ListQuery(text: places.search) }, set: { places.search = $0.text }, people: nil, counted: "",
          placeholder: S.search_places, start: { places.startSearch() }, end: { places.endSearch() })
      case .map, .mapAt:
        ListSearchPort(
          query: { ListQuery(text: map.search) }, set: { map.search = $0.text }, people: nil, counted: "",
          placeholder: S.search_places, start: { map.startSearch() }, end: { map.endSearch() })
      case .spaceAlbums: page(route, S.space_albums_search_hint)
      case .memories: page(route, S.memories_search_placeholder)
      case .sharedLinks: page(route, S.search_shared_links)
      case .partners: page(route, S.search_partners)
      case .folder: page(route, S.search_this_folder)
      case .deviceAlbums: page(route, S.search_albums)
      default: nil
      }
    }
  }

  /// Typing: the albums and spaces it lists from their own lists, the covers, the recents kept for the
  /// account, the albums and spaces opened, and the actions it offers. Picking an album or a space moves the search there
  ///: its page is pushed without the zoom, and the shell takes the search along with its filters. Running actions and
  /// going to a page are wired in `SearchActionsWiring.swift`.
  private func connectTyping() {
    let typing = searchSession.typing, albums = albums, spaces = spaces, nav = main.nav
    // Which spaces the timeline shows, once their list has been read: the people a moving search takes along.
    let shown = { [weak spaces] () -> SearchSpaces in
      guard let list = spaces?.list, list.content != .loading, list.content != .failed else { return SearchSpaces() }
      return SearchSpaces(timeline: Set(list.all.filter(\.showsInTimeline).map { "\($0.id)" }))
    }
    nav.searchSpaces = shown
    typing.spaces = shown
    // A move that dropped people says so briefly.
    let toasts = toasts, strings = main.strings
    let say = { (dropped: SearchFilters, into: SearchScope) in
      if let text = SearchWords.dropped(dropped, into: into, strings) { toasts.say(text) }
    }
    nav.searchMoved = say
    typing.dropped = say
    searchSession.thumbs = main.photos.grid.thumbs
    searchSession.isOffline = { [weak self] in self?.core.connection.link.value?.isAvailable != true }
    typing.scopes = {
      albums.list.all.map { SearchScopeEntry(
            .album($0.id), name: $0.name, count: $0.photos, cover: $0.cover, color: $0.coverColor, canAdd: $0.role == .owner || $0.role == .editor)
        }
        + spaces.list.all.map { SearchScopeEntry(
            .space($0.id), name: $0.name, count: $0.photos, cover: $0.cover, color: $0.coverColor, canAdd: $0.role == .owner || $0.role == .editor)
        }
    }
    // Followed while typing is open, and let go when it closes (`TypingModel.opened`, `closed`).
    typing.readScopes = {
      async let albumList: Void = albums.list.run()
      async let spaceList: Void = spaces.list.run()
      _ = await (albumList, spaceList)
    }
    // An album or space page is pushed on this tab, without growing out of a card (C6); the Library is the Photos tab's own.
    typing.moveScope = { [weak nav] scope in
      switch scope {
      case .photos: nav?.searchInLibrary()
      case let .album(id):
        ZoomOrigin.space = nil
        nav?.open(.album(id))
      case let .space(id):
        ZoomOrigin.space = nil
        nav?.open(.space(id))
      default: break
      }
    }
    typing.back = { [weak nav] in nav?.searchBack() }
    let log = core.log
    let kept = KeptSearchRecents(core.cache, core.sessions, session) { log.error("search", $0, $1) }
    typing.keep = { recents in Task { await kept.keep(recents) } }
    Task { [weak typing] in
      let read = await kept.read()
      typing?.restore(read)
    }
    nav.opened = { [weak typing] route in
      switch route {
      case let .album(id): typing?.opened(.album(id))
      case let .space(id): typing?.opened(.space(id))
      default: break
      }
    }
    typing.actions = TypingAction.standard
  }
}
