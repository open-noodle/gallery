import CoreAPI
import CoreModel
import FeatureAlbums
import FeatureActions
import FeatureMemories
import FeaturePeople
import FeaturePlaces
import FeatureSearch
import FeatureShell
import FeatureSpaces
import GalleryStrings
import SwiftUI
import UIDesign
import UIMotion
import UITimeline

/// The app's shell with all its places, over the bundled library, for looking at it beside the prototype. The places other slices
/// bring are empty lists here.
struct BenchShell: View {
  let t: Timeline, o: Options
  @State private var shell = ShellContext()
  @State private var stage = GridStage()
  @State private var remembering: Remembering?
  @State private var albums: BenchAlbums?
  @State private var spaces: BenchSpaces?
  /// The album whose "Link to space" sheet is open (from the album).
  @State private var linking: LinkingAlbum?
  /// `-bar photos,people,library,search` arranges the bar, as the settings would (`-barWide` a wide window's); `-barSettings 1`
  /// opens their page over it.
  @State private var settings = AppSettingsPort(BenchSettings())
  @State private var model = ShellModel(ShellBar(
    registered: Set(ShellPlace.allCases), hasCleanup: true,
    readOnly: BenchReadOnly.isOn, chosen: BenchSettings.bar, chosenWide: BenchSettings.barWide
  ), saved: BenchSaved.shell)
  @State private var isArranging = false
  /// Search where you are, over the bundled library.
  @State private var searching: SearchSessionModel?
  /// Acting from the field, the viewer, a photo's tags and a person's page.
  @State private var acting: BenchSearchActing?
  /// A list's search: Albums, Spaces, and with `-peopleList YES` / `-placesList YES` the app's People and
  /// Places lists in their tabs.
  @State private var listing = ListSearchModel()
  @State private var everybody: PeopleModel?
  /// -bench LABEL: the benchmark, run over this shell (Bench.swift).
  @State private var bench: Bench?
  @Environment(\.scenePhase) private var phase

  var body: some View {
    ZStack { if let albums, let spaces, let searching { content(albums.feature, spaces.feature, searching) } }
      // What a process that ends in the background keeps, as the app's scene does.
      .onChange(of: phase) { if phase != .active { BenchSaved.keep(model.saved) } }
      .onAppear {
        guard albums == nil else { return }
        let made = BenchAlbums(t), madeSpaces = BenchSpaces(t)
        let server = BenchSearchServer(t.index.snapshot, albums: made.library, spaces: madeSpaces.library)
        var ports = SearchPorts(results: server, options: server, local: server, rows: ServerRows())
        ports.spaces = ResultSpaces(server) { server.spaceColors }
        let search = SearchSessionModel(SearchFeature(ports))
        search.change = { [model] change in model.changeSearch(change) }
        search.close = { [model] in model.endSearch() }
        model.searchStarted = { [weak search] in search?.isTyping = true }
        search.name = { if case .person = $0 { "Anna" } else { nil } }
        // `-searchLayout '{"v":1,…}'` is a stored layout of the Filters page;
        // `-searchQuick people,when,favorites` only arranges the quick filters of the first-run layout.
        search.storedLayout = { BenchSearchLayout.stored }
        // `-searchKeep NAME` keeps what edit mode writes under NAME, from one launch to the next, as `AppSettings` would.
        search.storeLayout = { BenchSearchLayout.keep($0) }
        // The people updated last, as People's list says.
        search.recentPeople = { [4, 2, 7, 0, 5].map { "\(Facts.personId($0))" } }
        // Typing, as the app wires it: the albums and spaces of their own lists, their covers, the albums and spaces
        // opened. `-searchRecents` keeps the recents from one launch
        // to the next, as the account's cache would.
        search.thumbs = t.model.thumbs
        search.typing.actions = TypingAction.standard
        let albumList = made.feature.list, spaceList = madeSpaces.feature.list
        search.typing.scopes = {
          albumList.all.map { SearchScopeEntry(
            .album($0.id), name: $0.name, count: $0.photos, cover: $0.cover, color: $0.coverColor, canAdd: $0.role == .owner || $0.role == .editor)
        }
            + spaceList.all.map { SearchScopeEntry(
            .space($0.id), name: $0.name, count: $0.photos, cover: $0.cover, color: $0.coverColor, canAdd: $0.role == .owner || $0.role == .editor)
        }
        }
        search.typing.readScopes = {
          async let a: Void = albumList.run()
          async let s: Void = spaceList.run()
          _ = await (a, s)
        }
        // Picking an album or a space moves the search there, the Library and "Back to …" too, as the app wires them.
        search.typing.moveScope = { [model] scope in
          switch scope {
          case .photos: model.searchInLibrary()
          case let .album(id):
            ZoomOrigin.space = nil
            model.open(.album(id))
          case let .space(id):
            ZoomOrigin.space = nil
            model.open(.space(id))
          default: break
          }
        }
        search.typing.back = { [model] in model.searchBack() }
        let shown = { () -> SearchSpaces in
          guard spaceList.content != .loading, spaceList.content != .failed else { return SearchSpaces() }
          return SearchSpaces(timeline: Set(spaceList.all.filter(\.showsInTimeline).map { "\($0.id)" }))
        }
        model.searchSpaces = shown
        search.typing.spaces = shown
        let say = { [shell, strings = t.model.strings] (dropped: SearchFilters, into: SearchScope) in
          if let text = SearchWords.dropped(dropped, into: into, strings) { shell.say(text) }
        }
        model.searchMoved = say
        search.typing.dropped = say
        model.opened = { [weak typing = search.typing] route in
          switch route {
          case let .album(id): typing?.opened(.album(id))
          case let .space(id): typing?.opened(.space(id))
          default: break
          }
        }
        if UserDefaults.standard.bool(forKey: "searchRecents") {
          search.typing.restore(SearchRecents.read(UserDefaults.standard.string(forKey: "benchSearchRecents")))
          search.typing.keep = { UserDefaults.standard.set($0.text, forKey: "benchSearchRecents") }
        }
        model.searchable = { [model, stage, t] place, route in
          switch PageSearch(route, view: .both, user: BenchSpaceLibrary.me) {
          case let .scope(scope):
            let grid = place == .photos && route == nil ? t.model : stage.grid(of: place.rawValue)
            return .page(scope, anchor: grid?.place.map { SearchAnchor(key: $0.key, y: $0.y) })
          case .list: return .list
          case .none: return .none
          }
        }
        searching = search
        let acts = BenchSearchActing(t, shell: model, search: search, albums: made.feature, spaces: madeSpaces.feature, say: shell)
        search.ended = { [weak acts] in acts?.ended() }
        acting = acts
        connectLists(made.feature.list, madeSpaces.feature.list, acts)
        // The spaces above the albums of the add-to picker, as the app wires them.
        made.feature.hooks.spacesSection = { request, query, added in
          AnyView(madeSpaces.feature.addSection(request.photos, except: request.inSpace, query: query, done: added))
        }
        // A space's albums from the shelf of its page, as the app wires them.
        madeSpaces.feature.hooks.openAlbum = { [model] in model.open(.spaceAlbum($0, album: $1)) }
        madeSpaces.feature.hooks.allAlbums = { [model] in model.open(.spaceAlbums($0)) }
        // "Link to space" on an album's page, as the app wires it.
        if madeSpaces.feature.hasSpaceAlbums { made.feature.hooks.linkToSpace = { linking = LinkingAlbum(id: $0) } }
        albums = made
        spaces = madeSpaces
      }
  }

  private func content(_ albums: AlbumsFeature, _ spaces: SpacesFeature, _ searching: SearchSessionModel) -> some View {
    ShellView(
      model,
      tabs: [
        ShellTab(
          .photos, hasOwnHeader: true,
          root: { [acting] in
            AnyView(BenchPhotos(t: t, o: o, remembering: remembering) {
              acting.map { acts in AnyView(SelectionBar(acts.acting.selection, search: { acts.searchWithSelection() })) }
            })
          },
          again: { if t.model.mode == .all { t.model.view?.toTop() } else { t.model.go(.all) } }),
        ShellTab(.albums, root: { AnyView(AlbumsScreen(albums) { model.open(.album($0)) }.shellToolbar()) }),
        ShellTab(.spaces, root: { AnyView(SpacesScreen(spaces) { model.open(.space($0)) }.shellToolbar()) }), library,
        peopleTab, placesTab, stand(.map, "Map"),
        stand(.memories, "Memories"),
        ShellTab(.favorites, root: { [t] in
          AnyView(BenchListPage(t: t, title: "Favorites", place: .favorites) { _, flags in flags.contains(.favorite) }.shellToolbar())
        }), stand(.folders, "Folders"), stand(.cleanup, "Cleanup"), stand(.archive, "Archive"),
        stand(.trash, "Trash"), stand(.sharedLinks, "Shared links"), stand(.partners, "Partners"), stand(.search, "Search"),
      ],
      destinations: [
        { route in
          guard case let .album(id) = route else { return nil }
          return AnyView(AlbumPage(albums, id))
        },
        { route in
          guard case let .space(id) = route else { return nil }
          return AnyView(SpacePage(spaces, id))
        },
        { route in
          guard case let .spaceAlbums(id, folder) = route else { return nil }
          return AnyView(spaces.albumsScreen(id, folder: folder))
        },
        { route in
          guard case let .spaceAlbum(id, album) = route else { return nil }
          return AnyView(spaces.albumPage(id, album: album))
        },
        { [acting] route in
          // A person of the People page's own (`BenchPeople`): the app's person page.
          guard case let .person(id) = route, id.high == 2, let book = acting?.peopling.book else { return nil }
          return AnyView(KeptPersonPage(book: book, ref: PersonRef(id)) { Color.clear })
        },
        { [acting] route in
          // A city of the Places list, as the app's page of it.
          guard case let .place(city) = route, let placing = acting?.placing else { return nil }
          return AnyView(PlacePage(placing.places, city: city) {
            BenchPlacePhotos(markers: BenchPlaces.markers.filter { $0.city == city })
          })
        },
        { [acting] route in
          // The map, from the row above the places, as the app's page of it: the photos in sight, of the places searched.
          guard route == .map, let placing = acting?.placing else { return nil }
          return AnyView(MapPage(placing.map, whereabouts: placing.whereabouts, at: nil) { bounds in
            AnyView(BenchPlacePhotos(markers: markersIn(BenchPlaces.markers, placing.map.places).filter {
              bounds.contains(latitude: $0.latitude, longitude: $0.longitude)
            }))
          })
        },
        { [model, t] route in
          // As the app's person page: the person's photos, in the place it was opened in.
          guard case .person = route else { return nil }
          return AnyView(BenchListPage(t: t, title: "Anna", place: model.place) { i, _ in i % 3 == 0 })
        },
      ]
    ) { [stage] session in
      AnyView(SearchOverlay(searching, session: session, grid: session.flatMap { stage.grid(of: $0.place) }))
    } listSearch: { [listing] open, shown in
      AnyView(ListSearchOverlay(listing, route: open?.route, shown: shown))
    }
    .overlay { if let acting { FlightOverlay(acting.acting.flights).ignoresSafeArea().allowsHitTesting(false) } }
    .task {
      // The toasts' window once the grid is in one.
      try? await Task.sleep(for: .seconds(0.8))
      acting?.acting.attach()
    }
    .sheet(item: $linking) { spaces.linkToSpace($0.id) }
    .sheet(isPresented: $isArranging) {
      NavigationStack { BarScreen(settings, bar: model.bar) }.environment(\.strings, t.model.strings)
    }
    .task {
      // Once the bar knows its width: the page arranges the bar of the window it is in.
      try? await Task.sleep(for: .seconds(0.8))
      isArranging = UserDefaults.standard.bool(forKey: "barSettings")
    }
    .task {
      for await now in settings.state.values() {
        var bar = model.bar
        bar.chosen = now.bar.map { $0.compactMap(ShellPlace.init(rawValue:)) }
        bar.chosenWide = now.barWide.map { $0.compactMap(ShellPlace.init(rawValue:)) }
        model.set(bar)
      }
    }
    .environment(\.strings, t.model.strings)
    .overlay { if let remembering { RememberingOverlay(remembering: remembering) } }
    .overlay {
      if let bench {
        Text(bench.state).font(.system(size: 4)).foregroundStyle(.clear).allowsHitTesting(false).accessibilityIdentifier("bench")
      }
    }
    .task { await runBench(searching) }
    .environment(shell)
    .environment(stage)
    .environment(\.accent, Accent(light: 0x007AFF, dark: 0x0A84FF))
    .tint(Accent(light: 0x007AFF, dark: 0x0A84FF).color)
    .environment(\.layoutDirection, o.rtl ? .rightToLeft : .leftToRight)
    .preferredColorScheme(o.theme == 0 ? nil : o.theme == 1 ? .light : .dark)
    .onAppear {
      if Remembering.isOn { remembering = Remembering(t, o) }
      shell.person = ShellPerson(name: "Maria")
      shell.isOffline = UserDefaults.standard.bool(forKey: "offline")
      shell.isSyncing = UserDefaults.standard.bool(forKey: "syncing")
      shell.readOnly = BenchReadOnly.isOn
      shell.backup = UserDefaults.standard.bool(forKey: "backedup") ? .done : .unknown
      shell.onReadOnly = { on in
        BenchReadOnly.isOn = on
        shell.readOnly = on
        shell.say(t.model.strings(on ? S.readonly_mode_enabled : S.readonly_mode_disabled))
      }
    }
    .task {
      try? await Task.sleep(for: .seconds(0.6))
      if let z = o.zoom { t.model.view?.zoomTo(z) }
    }
  }

  /// The text field that has the keyboard, in any window.
  private static func editing() -> UITextField? {
    func find(_ v: UIView) -> UITextField? {
      if let f = v as? UITextField, f.isFirstResponder { return f }
      for s in v.subviews { if let f = find(s) { return f } }
      return nil
    }
    let windows = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.flatMap(\.windows)
    return windows.lazy.compactMap(find).first
  }

  /// The benchmark, once everything it moves is here: the grid, the viewer, search, memories, the bar.
  private func runBench(_ searching: SearchSessionModel) async {
    guard let label = o.bench, bench == nil else { return }
    try? await Task.sleep(for: .seconds(1))
    let b = Bench(t, label: label, only: o.scenes)
    var reach = Bench.Reach()
    let viewing = acting?.viewing, model = model, remembering = remembering
    reach.openViewer = { key, rect in viewing?.show(key, rect) }
    reach.viewer = { viewing?.open }
    // Without the keyboard, which the app opens with it: the scenes measure what they measured before, and typing on its own.
    reach.startSearch = {
      model.startSearch()
      searching.isTyping = false
    }
    reach.endSearch = { model.endSearch() }
    reach.changeSearch = { change in model.changeSearch { change(&$0.state) } }
    reach.typing = { searching.isTyping = $0 }
    reach.type = { searching.typing.text = $0 }
    weak var field: UITextField?
    reach.key = { letters in
      if field?.isFirstResponder != true { field = Self.editing() }
      guard !letters.isEmpty else { return }
      if let field { field.insertText(letters) } else { searching.typing.text += letters }
    }
    reach.lane = { remembering?.lane }
    reach.tab = { name in if let place = ShellPlace(rawValue: name) { model.select(place) } }
    b.reach = reach
    bench = b
    await b.run()
  }

  /// The People tab: the app's list of people with `-peopleList YES`, else Anna and Ann for the person pages' tests.
  private var peopleTab: ShellTab {
    guard UserDefaults.standard.bool(forKey: "peopleList"), let everybody else { return ShellTab(.people, root: { AnyView(BenchPeopleTab()) }) }
    return ShellTab(.people, root: { AnyView(PeoplePage(everybody).shellToolbar()) })
  }

  /// The Places tab: the app's list of places with `-placesList YES`.
  private var placesTab: ShellTab {
    guard let placing = acting?.placing else { return stand(.places, "Places") }
    return ShellTab(.places, root: { AnyView(PlacesPage(placing.places).shellToolbar()) })
  }

  /// The lists' search, as `App/SearchWiring.swift` wires the app's: each list's own model holds what is typed.
  private func connectLists(_ albums: AlbumsModel, _ spaces: SpacesModel, _ acts: BenchSearchActing) {
    let nav = model, shell = shell, book = acts.peopling.book, places = acts.placing?.places, map = acts.placing?.map
    listing.close = { nav.endListSearch() }
    listing.port = { route in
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
          query: { ListQuery(text: book.search) }, set: { book.search = $0.text }, people: nil, counted: "",
          placeholder: S.search_people, start: { book.startSearch() }, end: { book.endSearch() })
      case .places:
        places.map { places in
          ListSearchPort(
            query: { ListQuery(text: places.search) }, set: { places.search = $0.text }, people: nil, counted: "",
            placeholder: S.search_places, start: { places.startSearch() }, end: { places.endSearch() })
        }
      case .map:
        map.map { map in
          ListSearchPort(
            query: { ListQuery(text: map.search) }, set: { map.search = $0.text }, people: nil, counted: "",
            placeholder: S.search_places, start: { map.startSearch() }, end: { map.endSearch() })
        }
      case .spaceAlbums:
        ListSearchPort(
          query: { ListQuery(text: shell.typed(on: route)) }, set: { shell.typed = TypedOnPage(page: route, text: $0.text) }, people: nil,
          counted: "", placeholder: S.space_albums_search_hint, start: { shell.typed = TypedOnPage(page: route, text: "") },
          end: { shell.typed = nil })
      default: nil
      }
    }
    // A person or a city opens its page, as the app's lists do.
    book.hooks.open = { ref in nav.open(.person(ref.id)) }
    acts.placing?.places.hooks.openPlace = { city in nav.open(.place(city)) }
    acts.placing?.places.hooks.openMap = { at in nav.open(.map(at)) }
    acts.placing?.map.hooks.searchEverywhere = { typed in nav.searchLibrary(.words(typed)) }
    if UserDefaults.standard.bool(forKey: "peopleList") { everybody = PeopleModel(book) }
  }

  private var library: ShellTab {
    // -realLibrary 1: the app's own Library page, empty, for its page and its header.
    if UserDefaults.standard.bool(forKey: "realLibrary") {
      return ShellTab(.library, root: { [model] in AnyView(LibraryScreen(model, rows: [], shelves: [])) })
    }
    guard let remembering else { return stand(.library, "Library") }
    return ShellTab(.library, root: { AnyView(MemoryListScreen(remembering.model)) })
  }

  private func stand(_ place: ShellPlace, _ name: String) -> ShellTab {
    ShellTab(place, root: { AnyView(List(0..<40, id: \.self) { Text("\(name) \($0)") }.scrollsUnderHeader().navigationTitle(name).shellToolbar()) })
  }
}

/// The settings of a bench run: in memory, the bar as `-bar` names it.
private final class BenchSettings: SettingsStore, @unchecked Sendable {
  static let bar = places("bar"), barWide = places("barWide")
  private static func places(_ key: String) -> [ShellPlace]? {
    UserDefaults.standard.string(forKey: key).map { $0.split(separator: ",").compactMap { ShellPlace(rawValue: String($0)) } }
  }
  private var text: String?

  init() {
    var settings = AppSettings()
    settings.bar = Self.bar?.map(\.rawValue)
    settings.barWide = Self.barWide?.map(\.rawValue)
    text = (try? JSONEncoder().encode(settings)).map { String(decoding: $0, as: UTF8.self) }
  }

  func read() -> String? { text }
  func write(_ text: String) { self.text = text }
}

private struct LinkingAlbum: Identifiable {
  let id: RemoteId
}

private struct BenchPhotos: View {
  let t: Timeline, o: Options, remembering: Remembering?
  /// The selection's bar, with its search button.
  var selectionBar: () -> AnyView? = { nil }
  @Environment(GridStage.self) private var stage
  @Environment(ShellContext.self) private var shell
  @Environment(\.horizontalSizeClass) private var width
  @Environment(\.layoutDirection) private var direction
  @Environment(\.colorScheme) private var scheme

  var body: some View {
    let s = t.model
    GeometryReader { geo in
      ZStack(alignment: .top) {
        TimelineLayers(
          s, head: geo.safeAreaInsets.top + Approved.Shell.head - titleLift,
          foot: geo.safeAreaInsets.bottom + Approved.Shell.foot + (width == .regular ? GroupingPill.height : 0),
          overviewHead: geo.safeAreaInsets.top + Approved.Shell.overviewHead - titleLift, rtl: direction == .rightToLeft
        ) { remembering?.place($0) }
        // The app's Photos page says why it has none from its own source: never over a search's answer.
        if s.index.size == 0, s.searchHeader == nil { EmptyMessage("photo.badge.plus", "No Photos", "Take a photo.") }
        UIDesign.Scrim(height: geo.safeAreaInsets.top + Approved.Shell.head - titleLift - 4, solid: geo.safeAreaInsets.top + Approved.Shell.head - titleLift - 44, isOn: s.photosUnderTitle).ignoresSafeArea()
        Group {
          if s.selecting {
            UITimeline.SelectionHeader(s).transition(.opacity)
          } else if let search = s.searchHeader {
            search(.title).transition(.opacity)
          } else {
            RollingTitle(s, name: "Library", logo: true) {
              OfflineMark()
              AvatarButton()
            }
            .transition(.opacity)
          }
          SyncLine().padding(.top, Approved.Shell.head - titleLift - 3)
        }
        .environment(\.colorScheme, s.photosUnderTitle ? .dark : scheme)
        GroupingPill(s)
      }
      // The selection's bar with its search button; while searching, search stands it above its field instead.
      if s.selecting, s.searchHeader == nil, let bar = selectionBar() { bar }
    }
    .toolbarVisibility(s.selecting ? .hidden : .automatic, for: .tabBar)
    .onAppear {
      s.menu = { AnyView(Toggle("Day headings", isOn: Binding { s.headings } set: { s.headings = $0 })) }
      stage.appear(s, in: ShellPlace.photos.rawValue)
    }
    .onDisappear { stage.disappear(s, in: ShellPlace.photos.rawValue) }
    // As the app's Photos tab: read-only mode selects nothing.
    .onChange(of: shell.readOnly, initial: true) { _, on in
      s.selectable = !on
      if on { s.view?.clearSelection() }
    }
  }
}
