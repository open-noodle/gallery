import CoreAPI
import CoreModel
import FeatureAlbums
import FeatureMemories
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
  /// The album whose "Link to space" sheet is open (19.2, from the album).
  @State private var linking: LinkingAlbum?
  /// `-bar photos,people,library,search` arranges the bar, as the settings would (`-barWide` a wide window's); `-barSettings 1`
  /// opens their page over it.
  @State private var settings = AppSettingsPort(BenchSettings())
  @State private var model = ShellModel(ShellBar(
    registered: Set(ShellPlace.allCases), spacesInBar: !UserDefaults.standard.bool(forKey: "albums"), hasCleanup: true,
    chosen: BenchSettings.bar, chosenWide: BenchSettings.barWide
  ))
  @State private var isArranging = false

  var body: some View {
    ZStack { if let albums, let spaces { content(albums.feature, spaces.feature) } }
      .onAppear {
        guard albums == nil else { return }
        let made = BenchAlbums(t), madeSpaces = BenchSpaces(t)
        // The spaces above the albums of the add-to picker (18.1), as the app wires them.
        made.feature.hooks.spacesSection = { request, query, added in
          AnyView(madeSpaces.feature.addSection(request.photos, except: request.inSpace, query: query, done: added))
        }
        // "Link to space" on an album's page, as the app wires it.
        if madeSpaces.feature.hasSpaceAlbums { made.feature.hooks.linkToSpace = { linking = LinkingAlbum(id: $0) } }
        albums = made
        spaces = madeSpaces
      }
  }

  private func content(_ albums: AlbumsFeature, _ spaces: SpacesFeature) -> some View {
    ShellView(
      model,
      tabs: [
        ShellTab(
          .photos, hasOwnHeader: true, root: { AnyView(BenchPhotos(t: t, o: o, remembering: remembering)) },
          again: { if t.model.mode == .all { t.model.view?.toTop() } else { t.model.go(.all) } }),
        ShellTab(.albums, root: { AnyView(AlbumsScreen(albums) { model.open(.album($0)) }.shellToolbar()) }),
        ShellTab(.spaces, root: { AnyView(SpacesScreen(spaces) { model.open(.space($0)) }.shellToolbar()) }), library,
        stand(.people, "People"), stand(.places, "Places"), stand(.map, "Map"), stand(.memories, "Memories"),
        stand(.favorites, "Favorites"), stand(.folders, "Folders"), stand(.cleanup, "Cleanup"), stand(.archive, "Archive"),
        stand(.trash, "Trash"), stand(.sharedLinks, "Shared links"), stand(.partners, "Partners"), stand(.search, "Search"),
      ],
      destinations: [
        { route in
          guard case let .album(id) = route else { return nil }
          return AnyView(AlbumPage(albums, id).environment(\.shellPlace, ShellPlace.albums.rawValue))
        },
        { route in
          guard case let .space(id) = route else { return nil }
          return AnyView(SpacePage(spaces, id).environment(\.shellPlace, ShellPlace.spaces.rawValue))
        },
        { route in
          guard case let .spaceAlbums(id, folder) = route else { return nil }
          return AnyView(spaces.albumsScreen(id, folder: folder))
        },
        { route in
          guard case let .spaceAlbum(id, album) = route else { return nil }
          return AnyView(spaces.albumPage(id, album: album).environment(\.shellPlace, ShellPlace.spaces.rawValue))
        },
      ]
    )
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
      shell.readOnly = UserDefaults.standard.bool(forKey: "readonly")
      shell.backup = UserDefaults.standard.bool(forKey: "backedup") ? .done : .unknown
      shell.onReadOnly = { on in
        shell.readOnly = on
        shell.say(t.model.strings(on ? S.readonly_mode_enabled : S.readonly_mode_disabled))
      }
    }
    .task {
      try? await Task.sleep(for: .seconds(0.6))
      if let z = o.zoom { t.model.view?.zoomTo(z) }
    }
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
    ShellTab(place, root: { AnyView(List(0..<40, id: \.self) { Text("\(name) \($0)") }.navigationTitle(name).shellToolbar()) })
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
  @Environment(GridStage.self) private var stage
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
        if s.index.size == 0 { EmptyMessage("photo.badge.plus", "No Photos", "Take a photo.") }
        UIDesign.Scrim(height: geo.safeAreaInsets.top + Approved.Shell.head - titleLift - 4, solid: geo.safeAreaInsets.top + Approved.Shell.head - titleLift - 44, isOn: s.photosUnderTitle).ignoresSafeArea()
        Group {
          if s.selecting {
            UITimeline.SelectionHeader(s).transition(.opacity)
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
    }
    .toolbarVisibility(s.selecting ? .hidden : .automatic, for: .tabBar)
    .onAppear {
      s.menu = { AnyView(Toggle("Day headings", isOn: Binding { s.headings } set: { s.headings = $0 })) }
      stage.appear(s, in: ShellPlace.photos.rawValue)
    }
    .onDisappear { stage.disappear(s, in: ShellPlace.photos.rawValue) }
  }
}
