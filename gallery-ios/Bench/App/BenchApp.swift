import CoreModel
import FeatureActions
import GalleryImages
import SwiftUI
import UIDesign
@_spi(Bench) import UITimeline
import UIMotion

/// The grid on the bundled library, in the app's chrome so the frames measured are the ones the app draws. Not shipped.
@main struct BenchApp: App {
  @State private var timeline: Timeline
  /// -health 1: what the long runs read (Health.swift).
  @State private var health: Health?
  init() {
    Census.startIfAsked()
    let t = Timeline(Options())
    _timeline = State(initialValue: t)
    // From the first frame on: when the photos came is part of the run (Bench.Start).
    if Options().bench != nil { StartWatch.begin(t) }
  }
  var body: some Scene {
    WindowGroup {
      Group {
        if UserDefaults.standard.bool(forKey: "connect") {
          // -connect YES: the sign-in form (Connecting.swift).
          ConnectStandIn().environment(\.strings, timeline.model.strings)
        } else if UserDefaults.standard.bool(forKey: "shell") {
          BenchShell(t: timeline, o: Options())
        } else {
          Root(t: timeline, o: Options())
        }
      }
      .overlay(alignment: .topLeading) { if let health { HealthLabel(health: health) } }
      .onAppear { if Health.isOn, health == nil { health = Health(timeline) } }
      // -colorful 1: the pages take a little of the accent, as the setting does.
      .environment(\.isColorful, UserDefaults.standard.bool(forKey: "colorful"))
    }
  }
}

struct Root: View {
  let t: Timeline, o: Options
  @State private var viewer: Viewer?
  @State private var tab = 0
  @State private var monitor = Monitor()
  @State private var bench: Bench?
  @State private var viewing: Viewing?
  @State private var acting: Acting?
  @State private var peopling: Peopling?
  @State private var placing: Placing?
  @State private var sharing: Sharing?
  @State private var cleaning: Cleaning?
  @State private var editing: Editing?
  @State private var page: String?
  /// What the shared title's picture reads.
  @State private var shell = ShellContext()
  @Environment(\.horizontalSizeClass) private var width

  struct Viewer: Equatable { var key: RowKey, rect: CGRect }

  var body: some View {
    ZStack {
      TabView(selection: Binding(get: { tab }, set: select)) {
        Tab("Photos", systemImage: "photo.on.rectangle.angled", value: 0) {
          PhotosPage(t: t, o: o, open: $viewer, viewing: viewing, acting: acting).environment(\.horizontalSizeClass, width)
        }
        if width == .regular {
          Tab("Albums", systemImage: "rectangle.stack", value: 4) { Color.clear }
        }
        Tab("Spaces", systemImage: "person.2", value: 1) { Color.clear }
        Tab("Library", systemImage: "books.vertical", value: 2) {
          if o.page == "pins" { PinsStandIn(t: t) } else if let peopling { PeopleStandIn(book: peopling.book) } else { Color.clear }
        }
        Tab("Places", systemImage: "map", value: 5) {
          if let placing { PlacesStandIn(placing: placing) } else { Color.clear }
        }
        Tab("Sharing", systemImage: "link", value: 6) {
          if let sharing { SharingStandIn(book: sharing.book) } else { Color.clear }
        }
        Tab("Cleanup", systemImage: "sparkles", value: 7) {
          if let cleaning { CleanupStandIn(cleaning: cleaning) } else { Color.clear }
        }
        Tab(value: 3, role: .search) { Color.clear }
      }
      .tabBarMinimizeBehavior(width == .regular ? .never : .onScrollDown)
      .tabViewBottomAccessory(isEnabled: width != .regular && tab == 0 && !t.model.selecting && t.index.size > 0) {
        GroupingRow(t.model)
      }
      .environment(\.horizontalSizeClass, .compact)
      if let acting { FlightOverlay(acting.flights).ignoresSafeArea().allowsHitTesting(false) }
      if let v = viewer { ViewerStandIn(t: t, open: $viewer, shown: v) }
      if !o.moves.isEmpty { MonitorLabel(m: monitor) }
      if let bench {
        Text(bench.state).font(.system(size: 4)).foregroundStyle(.clear).allowsHitTesting(false).accessibilityIdentifier("bench")
      }
    }
    .environment(\.layoutDirection, o.rtl ? .rightToLeft : .leftToRight)
    .preferredColorScheme(o.theme == 0 ? nil : o.theme == 1 ? .light : .dark)
    .environment(\.strings, t.model.strings)
    .environment(shell)
    .sheet(isPresented: Binding { page == "downloads" } set: { if !$0 { page = nil } }) {
      if let acting { NavigationStack { DownloadsScreen(acting.downloads) }.environment(\.strings, t.model.strings) }
    }
    .task { await start() }
  }

  private func select(_ n: Int) {
    if n == tab && n == 0 { if t.model.mode == .all { t.model.view?.toTop() } else { t.model.go(.all) } }
    tab = n
  }

  private func start() async {
    if o.reduced { GridView.motion = MotionPolicy(reduced: true) }
    if o.moves.isEmpty {
      let v = Viewing(t, o)
      viewing = v
      let a = Acting(v, o)
      a.openDownloads = { page = "downloads" }
      a.actions.hooks.openDownloads = { page = "downloads" }
      acting = a
      peopling = Peopling(v, a, o)
      sharing = Sharing(v, a, o)
      cleaning = Cleaning(a, t.model.strings, o)
      if o.page.hasPrefix("cleanup") { tab = 7 }
      if ["links", "partners", "activity"].contains(o.page) { tab = 5 }
      let e = Editing(v, a, o)
      e.open = { [weak e] row in e?.present(row, in: t.model.view?.window) }
      editing = e
      if o.page == "people" || o.page == "pins" { tab = 2 }
      placing = Placing(v, a, peopling?.edits, o)
      if ["places", "map", "picker"].contains(o.page) { tab = 5 }
    }
    try? await Task.sleep(for: .seconds(0.6))
    acting?.attach()
    if o.page == "downloads" {
      let rows = (try? await viewing?.rows(of: (0..<9).map { t.index.key($0) })) ?? []
      await acting?.actions.download(rows)
      page = o.page
    }
    if o.page == "crop", let row = (try? await viewing?.rows(of: [t.index.key(3)]))?.first { acting?.screen.crop(row) }
    // Root's task runs again when the editor goes away: the page opens once.
    if o.page.hasPrefix("editor"), !Editing.pageOpened, let editing, let viewing {
      Editing.pageOpened = true
      // From the position -edit (the fourth by default), the first still photo; for "editor-video" the first video.
      let wanted = o.page == "editor-video", from = UserDefaults.standard.object(forKey: "edit") as? Int ?? 3
      let keys = (0..<min(t.index.size, 400)).map { t.index.key($0) }
      let rows = (try? await viewing.rows(of: keys)) ?? []
      let row = rows.dropFirst(wanted ? 0 : from).first { $0.isVideo == wanted && !$0.isMotion && !$0.isAnimated && $0.ref.remote != nil }
      if let row { editing.open(row) } else { acting?.toasts.say("No photo to edit") }
    }
    if let z = o.zoom { t.model.view?.zoomTo(z) }
    if let j = o.jump { t.model.view?.jump(j) }
    if let n = o.show {
      try? await Task.sleep(for: .seconds(0.8))
      let key = t.index.key(n)
      viewing?.show(key, o.loose ? nil : t.model.view?.rect(key))
    }
    if !o.moves.isEmpty {
      monitor.t = t
      await monitor.run(o.moves, every: o.every) { viewer?.key }
    }
    if let label = o.bench {
      let b = Bench(t, label: label, only: o.scenes)
      b.openViewer = { [viewing] key, rect in viewing?.show(key, rect) }
      b.closeViewer = { [viewing] in viewing?.open?.close() }
      bench = b
      await b.run()
    }
  }
}

struct PhotosPage: View {
  let t: Timeline, o: Options
  @Binding var open: Root.Viewer?
  var viewing: Viewing?
  var acting: Acting?
  @Environment(\.horizontalSizeClass) private var width
  @Environment(\.colorScheme) private var scheme

  var body: some View {
    let s = t.model
    GeometryReader { geo in
      // The app's chrome (PhotosTab): the photos darken and blur under the title, which turns white over them.
      ZStack(alignment: .top) {
        TimelineLayers(
          s, head: geo.safeAreaInsets.top + Approved.Shell.head - titleLift,
          foot: geo.safeAreaInsets.bottom + Approved.Shell.foot + (width == .regular ? GroupingPill.height : 0),
          overviewHead: geo.safeAreaInsets.top + Approved.Shell.overviewHead - titleLift, rtl: o.rtl
        )
        if s.index.size == 0 { EmptyMessage("photo.badge.plus", "No Photos", "Take a photo.") }
        Scrim(
          height: geo.safeAreaInsets.top + Approved.Shell.head - titleLift - 4,
          solid: geo.safeAreaInsets.top + Approved.Shell.head - titleLift - 44, isOn: s.photosUnderTitle
        )
        .ignoresSafeArea()
        Group {
          if s.selecting {
            SelectionHeader(s).transition(.opacity)
          } else {
            RollingTitle(s, name: "Library", logo: true) { AvatarButton() }.transition(.opacity)
          }
        }
        .environment(\.colorScheme, s.photosUnderTitle ? .dark : scheme)
        if let acting { SelectionBar(acting.selection) }
        GroupingPill(s)
      }
    }
    .toolbarVisibility(s.selecting ? .hidden : .automatic, for: .tabBar)
    .onAppear { s.menu = { AnyView(Toggle("Day headings", isOn: Binding { s.headings } set: { s.headings = $0 })) } }
    .onChange(of: viewing == nil, initial: true) {
      s.onOpen = { k, r in
        if let viewing { return viewing.show(k, r) }
        s.view?.open = k
        open = Root.Viewer(key: k, rect: r)
      }
      let ready = viewing?.readiness
      s.view?.onRest = { [weak view = s.view] in if let view { ready?.prepare(view.onScreen) } }
      s.onVanished = { v in
        acting?.selection.vanished(v)
        guard let old = v.open else { return }
        // As the viewer will: on to the photo that took its place.
        if let to = v.instead, open?.key == old {
          s.view?.open = to
          open = Root.Viewer(key: to, rect: .zero)
        } else {
          s.view?.open = nil
          open = nil
        }
      }
    }
  }
}

/// What the viewer will do to the grid: an empty cell that has to stay with its photo.
struct ViewerStandIn: View {
  let t: Timeline
  @Binding var open: Root.Viewer?
  let shown: Root.Viewer

  var body: some View {
    Color.black.opacity(0.35).ignoresSafeArea()
      .overlay { Text("\(shown.key.high):\(shown.key.low)").foregroundStyle(.white).accessibilityIdentifier("viewer") }
      .contentShape(Rectangle())
      .onTapGesture {
        t.model.view?.open = nil
        open = nil
      }
  }
}
