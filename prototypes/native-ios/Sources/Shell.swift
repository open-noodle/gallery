import SwiftUI
import UIKit

struct Root: View {
  @State private var app = Model()
  private let proto = Proto.shared

  var body: some View {
    ZStack {
      Tabs(app: app)
      Overlay(app: app).ignoresSafeArea().allowsHitTesting(false)
      if let o = app.viewer {
        ViewerHost(app: app, open: o).ignoresSafeArea().id(o.uid * 1000 + ObjectIdentifier(o.state).hashValue % 1000)
      }
      if let m = app.memory { MemoryViewer(app: app, open: m) }
      ToastView(app: app)
      if proto.fps { FrameMeter().allowsHitTesting(false) }
    }
    .sheet(isPresented: $app.panel) { PanelView(app: app) }
    .sheet(isPresented: $app.account) { AccountSheet(app: app) }
    .sheet(item: $app.picker) { PickerSheet(app: app, pick: $0) }
    .environment(\.layoutDirection, proto.rtl ? .rightToLeft : .leftToRight)
    .preferredColorScheme(proto.theme == 0 ? nil : proto.theme == 1 ? .light : .dark)
    .onChange(of: proto.big) { app.rebuild() }
    .onChange(of: proto.mode) { old, new in
      app.refreshAll()
      if new == .loading || old == .loading { app.grid?.view?.reload() }
    }
    .onChange(of: proto.shown) { app.photos.refresh() }
    .onChange(of: proto.dates) {
      DispatchQueue.main.asyncAfter(deadline: .now() + 0.1) {
        for g in [app.photos!] + app.grids.values.flatMap({ $0 }) { g.setTitle(force: true) }
      }
    }
    .task {
      if UserDefaults.standard.bool(forKey: "zoomtest") {
        // Steps through the densities by itself, for recordings.
        try? await Task.sleep(for: .seconds(1))
        app.photos.view?.jump(UserDefaults.standard.integer(forKey: "zoomfrom"))
        for z in [1, 2, 3, 4, 5, 4, 3, 2] {
          try? await Task.sleep(for: .seconds(1.6))
          app.photos.view?.zoomTo(z)
        }
      }
      if UserDefaults.standard.bool(forKey: "bench") { await Bench.run(app) }
    }
  }
}

struct Tabs: View {
  @Bindable var app: Model
  private let proto = Proto.shared
  @Environment(\.horizontalSizeClass) private var width

  var body: some View {
    TabView(selection: Binding(get: { app.tab }, set: select)) {
      Tab("Photos", systemImage: "photo.on.rectangle.angled", value: 0) { PhotosTab(app: app).environment(\.horizontalSizeClass, width) }
      if width == .regular {
        // Room for both.
        Tab("Albums", systemImage: "rectangle.stack", value: 4) { stack(4) { AlbumsPage(app: app) } }
        Tab("Spaces", systemImage: "person.2", value: 1) { stack(1) { SpacesTab(app: app) } }
      } else if proto.albumsInDock {
        Tab("Albums", systemImage: "rectangle.stack", value: 1) { stack(1) { AlbumsPage(app: app) } }
      } else {
        Tab("Spaces", systemImage: "person.2", value: 1) { stack(1) { SpacesTab(app: app) } }
      }
      Tab("Library", systemImage: "books.vertical", value: 2) { stack(2) { LibraryTab(app: app) } }
      Tab(value: 3, role: .search) { stack(3) { SearchTab(app: app) } }
    }
    // On a tablet the bar is small enough to stay; folded, the system would send its ends to the corners.
    .tabBarMinimizeBehavior(width == .regular ? .never : .onScrollDown)
    .onChange(of: width) { if width != .regular && app.tab == 4 { app.tab = 2 } }
    .tabViewBottomAccessory(isEnabled: accessory) { GroupingRow(app: app) }
    // At the bottom on a tablet too: glass over photos that folds away, instead of a row of its own at the top.
    .environment(\.horizontalSizeClass, .compact)
  }

  private var accessory: Bool {
    // On a tablet the system stretches the whole bar for this row, and resizes it again on tabs without one.
    guard width != .regular, let g = app.grid, app.tab != 3 || !(app.grids[3] ?? []).isEmpty else { return false }
    return g.grouped
  }

  private func select(_ t: Int) {
    if t == app.tab {
      if t == 0 { if app.photos.mode == 2 { app.photos.view?.toTop() } else { app.photos.go(2) } }
      app.paths[t] = NavigationPath()
      return
    }
    if proto.readOnly && t != 0 {
      Haptics.reject()
      return
    }
    Haptics.fastTick()
    app.tab = t
  }

  private func stack(_ t: Int, @ViewBuilder _ root: () -> some View) -> some View {
    NavigationStack(path: Binding(get: { app.paths[t] ?? NavigationPath() }, set: { app.paths[t] = $0 })) {
      root().navigationDestination(for: Route.self) { Page(app: app, tab: t, route: $0) }
    }
    .environment(\.horizontalSizeClass, width)
  }

  private struct Page: View {
    let app: Model, tab: Int, route: Route
    var body: some View {
      switch route {
      case .grid(let s): GridPage(app: app, tab: tab, surface: s)
      case .albums: AlbumsPage(app: app)
      case .people: PeoplePage(app: app)
      case .places: PlacesPage(app: app)
      case .memories: MemoriesPage(app: app)
      case .map: PlacesPage(app: app)
      case .soon(let t, let x): ContentUnavailableView(t, systemImage: "hammer", description: Text(x)).navigationTitle(t)
      }
    }
  }
}

/// On a tablet: the same row as a pill of its own, as wide as the tab bar it sits above.
struct GroupingPill: View {
  let app: Model, s: SurfaceState
  @Environment(\.horizontalSizeClass) private var width
  static let height: CGFloat = 56

  var body: some View {
    if width == .regular && s.grouped {
      VStack {
        Spacer()
        GroupingRow(app: app, state: s)
          .frame(width: 412, height: 48)
          .glassEffect(.regular.interactive(), in: .capsule)
          .padding(.bottom, 8)
      }
      .transition(Policy.reduced ? .opacity : .move(edge: .bottom).combined(with: .opacity))
    }
  }
}

/// Years, Months, All, above the tab bar; folds into it while scrolling. Steers whichever grid is showing.
struct GroupingRow: View {
  let app: Model
  var state: SurfaceState?
  @Environment(\.tabViewBottomAccessoryPlacement) private var place
  @Namespace private var ns

  var body: some View {
    if let g = state ?? app.grid {
      HStack(spacing: 0) {
        ForEach(Array(["Years", "Months", "All"].enumerated()), id: \.0) { k, t in
          Button {
            Haptics.tick()
            g.go(k)
          } label: {
            Text(t)
              .font(.subheadline.weight(.semibold))
              .foregroundStyle(.primary)
              .frame(maxWidth: .infinity, maxHeight: .infinity)
              .background { if g.mode == k { Capsule().fill(.primary.opacity(0.16)).matchedGeometryEffect(id: "on", in: ns) } }
              .contentShape(Capsule())
          }
          .buttonStyle(.plain)
          .accessibilityAddTraits(g.mode == k ? .isSelected : [])
        }
        if place != .inline, g.surface == .photos {
          Menu {
            Picker("Assets shown", selection: Binding(get: { Proto.shared.shown }, set: { Proto.shared.shown = $0 })) {
              Label("Everything", systemImage: "photo.stack").tag(0)
              Label("Only my photos", systemImage: "person").tag(1)
              Label("Only spaces", systemImage: "person.2").tag(2)
            }
            Section { Toggle("Day headings", systemImage: "list.bullet.below.rectangle", isOn: Binding(get: { Proto.shared.dayHeadings }, set: { Proto.shared.dayHeadings = $0 })) }
          } label: {
            Image(systemName: Proto.shared.shown == 0 ? "line.3.horizontal.decrease" : "line.3.horizontal.decrease.circle.fill")
              .font(.body.weight(.semibold)).frame(width: 46).frame(maxHeight: .infinity).contentShape(Rectangle())
          }
          .accessibilityLabel("Assets shown")
        }
      }
      .padding(4)
    }
  }
}

/// The three stacked views over one list. Photos, an album and the trash all are this.
struct TimelineLayers: View {
  let app: Model, s: SurfaceState
  var head: CGFloat, foot: CGFloat
  var overviewHead: CGFloat?

  var body: some View {
    ZStack {
      TimelineHost(app: app, s: s, head: head, foot: foot)
        .modifier(Sink(delta: s.depth - 2, at: s.focus))
      if let p = s.periods {
        if s.live.contains(1) {
          MonthsView(s: s, periods: p, head: overviewHead ?? head, foot: foot).modifier(Sink(delta: s.depth - 1, at: s.focus)).zIndex(1)
        }
        if s.live.contains(0) {
          YearsView(s: s, periods: p, head: overviewHead ?? head, foot: foot).modifier(Sink(delta: s.depth, at: s.focus)).zIndex(2)
        }
      }
    }
    .ignoresSafeArea()
  }
}

/// delta > 0: we are past this layer, it swells and fades. delta < 0: it waits slightly smaller underneath.
struct Sink: ViewModifier, Animatable {
  var delta: Double
  let at: UnitPoint
  var animatableData: Double {
    get { delta }
    set { delta = newValue }
  }

  func body(content: Content) -> some View {
    content
      .scaleEffect(delta > 0 ? 1 + 0.7 * delta : 1 + 0.12 * delta, anchor: at)
      .opacity(delta > 0 ? (1 - delta * 1.25).clamped(0, 1) : delta < -0.995 ? 0 : 1)
      .allowsHitTesting(abs(delta) < 0.5)
      .accessibilityHidden(abs(delta) > 0.5)
  }
}

struct TimelineHost: UIViewRepresentable {
  let app: Model, s: SurfaceState
  let head: CGFloat, foot: CGFloat

  func makeUIView(context: Context) -> TimelineView {
    let v = TimelineView(app.thumbs)
    v.tint = UIColor(Color.accentColor)
    v.onTop = { [weak s] in s?.reached($0) }
    v.onSelection = { [weak s] n in
      guard let s, s.selected != n else { return }
      if (s.selected == 0) != (n == 0) { withAnimation(Policy.move(Motion.snappy)) { s.selected = n } } else { s.selected = n }
    }
    v.onScrollY = { [weak s] y in
      s?.range(false)
      guard let s, s.surface.hero || s.surface == .trash else { return }
      s.scrollY = y
    }
    v.onOpen = { [weak s, weak app] i, r in if let s { app?.open(s, s.lib.uid(i), r) } }
    v.badges = s.surface != .trash
    update(v)
    s.view = v
    lane(v)
    v.setData(s.lib, app.thumbs)
    if s.surface == .photos {
      let z = UserDefaults.standard.integer(forKey: "zoom")
      DispatchQueue.main.asyncAfter(deadline: .now() + 0.4) {
        if UserDefaults.standard.object(forKey: "zoom") != nil { v.zoomTo(z) }
      }
      DispatchQueue.main.async { v.wave() }
    }
    return v
  }

  /// Memories sit above the first day of Photos, unless the list is narrowed.
  private func lane(_ v: TimelineView) {
    guard s.surface == .photos else { return }
    let mode = Proto.shared.mode
    let list = mode == .empty || mode == .firstRun || Proto.shared.shown != 0 || s.lib.size == 0 ? [] : Shelves.of(app.store).memories
    if list.isEmpty {
      v.banner = nil
      return
    }
    let l = (v.banner as? MemoryLane) ?? MemoryLane()
    l.rtl = Proto.shared.rtl
    l.set(list)
    l.open = { [weak app, weak l] k in
      guard let app, let l else { return }
      app.memory = OpenMemory(
        list: l.list, index: k,
        rect: { [weak l] n in
          l?.reveal(n)
          return l?.rect(n)
        }, hide: { [weak l] n in l?.hide(n) }
      )
    }
    v.bannerHeight = MemoryLane.height
    v.banner = l
  }

  private func update(_ v: TimelineView) {
    v.rtl = Proto.shared.rtl
    v.selectable = !Proto.shared.readOnly
    v.head = Double(head)
    v.foot = Double(foot)
    if v.always != Proto.shared.alwaysDays || v.dates != Proto.shared.dates {
      v.always = Proto.shared.alwaysDays
      v.dates = Proto.shared.dates
      v.relayout()
    }
  }

  func updateUIView(_ v: TimelineView, context: Context) {
    let flip = v.rtl != Proto.shared.rtl
    update(v)
    lane(v)
    if flip { v.relayout() }
  }
}

struct PhotosTab: View {
  let app: Model
  @Environment(\.horizontalSizeClass) private var width
  var body: some View {
    let s = app.photos!
    GeometryReader { geo in
      ZStack(alignment: .top) {
        TimelineLayers(app: app, s: s, head: geo.safeAreaInsets.top + 78, foot: geo.safeAreaInsets.bottom + 20 + (width == .regular ? GroupingPill.height : 0), overviewHead: geo.safeAreaInsets.top + 88)
        if s.lib.size == 0 { EmptyState(app: app, surface: .photos) }
        Scrim(height: geo.safeAreaInsets.top + 92).ignoresSafeArea()
        if s.selected > 0 { SelectionHeader(app: app, s: s).transition(.opacity) } else { PhotosHeader(app: app, s: s).transition(.opacity) }
        SyncLine().padding(.top, 2)
        GroupingPill(app: app, s: s)
        SelectionBar(app: app, s: s)
      }
    }
    .toolbarVisibility(s.selecting ? .hidden : .automatic, for: .tabBar)
  }
}

struct Scrim: View {
  let height: CGFloat
  var body: some View {
    LinearGradient(stops: [.init(color: Color(.systemBackground).opacity(1), location: 0), .init(color: Color(.systemBackground).opacity(0.97), location: 0.8), .init(color: Color(.systemBackground).opacity(0), location: 1)], startPoint: .top, endPoint: .bottom)
      .frame(height: height)
      .allowsHitTesting(false)
  }
}

/// The title rolls in the direction you scroll.
struct PhotosHeader: View {
  let app: Model, s: SurfaceState

  var body: some View {
    let m = s.titleMonth
    HStack(alignment: .center) {
      VStack(alignment: .leading, spacing: 0) {
        if m >= 0, s.mode == 2, let r = s.titleRange {
          Text(r).font(.system(size: 34, weight: .bold)).kerning(-0.5).lineLimit(1).minimumScaleFactor(0.6)
            .contentTransition(Policy.reduced ? .opacity : .numericText(value: Double(s.titleDay)))
          if !s.titleUnder.isEmpty {
            Text(s.titleUnder).font(.subheadline.weight(.medium)).foregroundStyle(.secondary)
              .contentTransition(Policy.reduced ? .opacity : .numericText(value: Double(s.titleDay)))
          }
        } else {
          Text(m < 0 ? "Photos" : s.mode == 0 ? "Years" : s.mode == 1 ? String(m / 12) : Day.months[m % 12])
            .font(.system(size: 34, weight: .bold)).kerning(-0.5)
            .contentTransition(Policy.reduced ? .opacity : .numericText(value: Double(m)))
          if m >= 0 {
            Text(s.mode == 0 ? "\(photosText(s.lib.size)) since \(String(Int(s.lib.month[s.lib.size - 1]) / 12))" : s.mode == 1 ? "Months" : String(m / 12))
              .font(.subheadline.weight(.medium)).foregroundStyle(.secondary).contentTransition(.numericText(value: Double(m)))
          }
        }
      }
      .frame(height: 64, alignment: .topLeading)
      .contentShape(Rectangle())
      .onLongPressGesture { openPanel(app) }
      Spacer()
      OfflineMark()
      Avatar(app: app)
    }
    .padding(.horizontal, 18)
    .padding(.top, 2)
  }
}

func openPanel(_ app: Model) {
  Haptics.longPress()
  app.panel = true
}

struct Avatar: View {
  let app: Model
  var body: some View {
    Button { app.account = true } label: {
      Text("P").font(.headline).foregroundStyle(.white).frame(width: 38, height: 38)
        .background(Proto.shared.readOnly ? AnyShapeStyle(.gray.gradient) : AnyShapeStyle(Color.accentColor.gradient), in: .circle)
        .overlay(alignment: .bottomTrailing) { if Proto.shared.readOnly { Image(systemName: "eye.fill").font(.system(size: 9)).padding(4).background(.background, in: .circle) } }
    }
    .accessibilityLabel("Account")
    .simultaneousGesture(LongPressGesture().onEnded { _ in
      Haptics.longPress()
      Proto.shared.readOnly.toggle()
      if Proto.shared.readOnly { app.tab = 0 }
      app.say(Proto.shared.readOnly ? "View only" : "Editing again")
    })
  }
}

/// One quiet mark, no toast, no dialog.
struct OfflineMark: View {
  var body: some View {
    if Proto.shared.mode == .offline {
      Label("Offline", systemImage: "icloud.slash").font(.footnote.weight(.medium)).foregroundStyle(.secondary).padding(.trailing, 8).transition(.opacity)
    }
  }
}

/// Fades in after 400 ms and never moves content.
struct SyncLine: View {
  @State private var late = false
  var body: some View {
    let on = Proto.shared.mode == .syncing
    ZStack {
      if on && late { ProgressView().progressViewStyle(.linear).frame(height: 2).transition(.opacity) }
    }
    .frame(maxWidth: .infinity)
    .task(id: on) {
      late = false
      guard on else { return }
      try? await Task.sleep(for: .seconds(0.4))
      withAnimation(Policy.fade(Motion.base)) { late = true }
    }
  }
}

struct EmptyState: View {
  let app: Model, surface: Surface
  var body: some View {
    let (icon, title, text): (String, String, String) = switch surface {
    case .favorites: ("heart", "No Favorites", "Tap the heart on a photo to keep it here.")
    case .archive: ("archivebox", "Nothing Archived", "Archived photos leave the timeline and stay in their albums.")
    case .trash: ("trash", "Trash Is Empty", "Deleted photos wait here for 30 days.")
    case .locked: ("lock", "Nothing Locked", "Move photos here to keep them out of the rest of the app.")
    case .device: ("iphone", "No Photos on This iPhone", "Photos you take will show up here.")
    case .photos: ("photo.badge.plus", "No Photos", "Take a photo, or turn on backup to bring in the ones on this iPhone.")
    default: ("photo.stack", "Nothing Here Yet", "Photos added here will show up.")
    }
    ContentUnavailableView {
      Label(title, systemImage: icon)
    } description: {
      Text(text)
    } actions: {
      if surface == .photos { Button("Turn On Backup") { app.say("Backup screens come later") }.buttonStyle(.borderedProminent) }
    }
  }
}

struct ToastView: View {
  let app: Model
  var body: some View {
    VStack {
      Spacer()
      if let t = app.toast {
        HStack(spacing: 12) {
          if t.cover >= 0 { Cover(src: t.cover, big: false).frame(width: 34, height: 34).clipShape(.rect(cornerRadius: 9)) }
          Text(t.text).font(.subheadline.weight(.medium))
          if let u = t.undo {
            Button("Undo") {
              u()
              withAnimation(Policy.move(Motion.snappy)) { app.toast = nil }
            }
            .font(.subheadline.weight(.semibold))
          }
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 10)
        .frame(minHeight: 48)
        .glassEffect(.regular.interactive(), in: .capsule)
        .transition(.move(edge: .bottom).combined(with: .opacity))
        .id(t.id)
        .task(id: t.id) {
          try? await Task.sleep(for: .seconds(t.undo == nil ? 2.5 : 5))
          if !Task.isCancelled { withAnimation(Policy.move(Motion.snappy)) { app.toast = nil } }
        }
      }
    }
    .padding(.bottom, 128)
  }
}

struct Overlay: UIViewRepresentable {
  let app: Model
  final class V: UIView {
    override func didMoveToWindow() {
      super.didMoveToWindow()
      if let w = window { Fingers.watch(w) }
    }
  }

  func makeUIView(context: Context) -> UIView {
    let v = V()
    app.overlay = v
    return v
  }

  func updateUIView(_ v: UIView, context: Context) {}
}

struct FrameMeter: UIViewRepresentable {
  final class Meter: UILabel {
    private var link: CADisplayLink?
    private var last = 0.0, n = 0, worst = 0.0, since = 0.0
    override func didMoveToWindow() {
      link?.invalidate()
      guard window != nil else { return }
      let l = CADisplayLink(target: self, selector: #selector(tick))
      l.preferredFrameRateRange = CAFrameRateRange(minimum: 60, maximum: 120, preferred: 120)
      l.add(to: .main, forMode: .common)
      link = l
    }

    @objc private func tick(_ l: CADisplayLink) {
      if last > 0 { worst = max(worst, l.timestamp - last) }
      last = l.timestamp
      n += 1
      if l.timestamp - since > 0.5 {
        text = " \(Int(Double(n) / (l.timestamp - since))) fps  \(Int(worst * 1000)) ms "
        n = 0
        worst = 0
        since = l.timestamp
      }
    }
  }

  func makeUIView(context: Context) -> Meter {
    let m = Meter()
    m.font = .monospacedDigitSystemFont(ofSize: 12, weight: .semibold)
    m.backgroundColor = .black.withAlphaComponent(0.6)
    m.textColor = .white
    return m
  }

  func updateUIView(_ v: Meter, context: Context) {}

  func sizeThatFits(_ p: ProposedViewSize, uiView: Meter, context: Context) -> CGSize? { CGSize(width: 120, height: 20) }
}
