import CoreModel
import FeatureActions
import GalleryImages
import SwiftUI
import UIDesign
@_spi(Bench) import UITimeline
import UIMotion

/// The grid on the bundled library, in the prototype's chrome so frames of the two can be laid side by side. Not shipped.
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
        GroupingRow(t: t)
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

  var body: some View {
    let s = t.model
    GeometryReader { geo in
      ZStack(alignment: .top) {
        TimelineLayers(
          s, head: geo.safeAreaInsets.top + 78, foot: geo.safeAreaInsets.bottom + 20 + (width == .regular ? 56 : 0),
          overviewHead: geo.safeAreaInsets.top + 88, rtl: o.rtl
        ) { v in
          if o.lane, v.banner == nil {
            let b = UIView()
            b.backgroundColor = .systemIndigo
            b.layer.cornerRadius = 20
            v.bannerHeight = 190
            v.banner = b
          }
        }
        if s.index.size == 0 { ContentUnavailableView("No Photos", systemImage: "photo.badge.plus") }
        Scrim(height: geo.safeAreaInsets.top + 92).ignoresSafeArea()
        if s.selected > 0 { SelectionHeader(s: s).transition(.opacity) } else { Header(s: s).transition(.opacity) }
        if let acting { SelectionBar(acting.selection) }
        if width == .regular && !s.selecting {
          VStack {
            Spacer()
            GroupingRow(t: t).frame(width: 412, height: 48).glassEffect(.regular.interactive(), in: .capsule).padding(.bottom, 8)
          }
        }
      }
    }
    .toolbarVisibility(s.selecting ? .hidden : .automatic, for: .tabBar)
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

struct Scrim: View {
  let height: CGFloat
  var body: some View {
    let c = Color(.systemBackground)
    LinearGradient(
      stops: [
        .init(color: c.opacity(1), location: 0), .init(color: c.opacity(0.97), location: 0.8),
        .init(color: c.opacity(0), location: 1)
      ],
      startPoint: .top, endPoint: .bottom
    )
    .frame(height: height)
    .allowsHitTesting(false)
  }
}

/// The title rolls in the direction you scroll.
struct Header: View {
  let s: TimelineModel

  var body: some View {
    let m = s.titleMonth
    HStack(alignment: .center) {
      VStack(alignment: .leading, spacing: 0) {
        if m >= 0, s.mode == .all, let r = s.titleRange {
          Text(r.main).font(.system(size: 34, weight: .bold)).kerning(-0.5).lineLimit(1).minimumScaleFactor(0.6)
            .contentTransition(.numericText(value: Double(r.day)))
          if !r.under.isEmpty {
            Text(r.under).font(.subheadline.weight(.medium)).foregroundStyle(.secondary).contentTransition(
              .numericText(value: Double(r.day)))
          }
        } else {
          Text(m < 0 ? "Photos" : s.mode == .years ? "Years" : s.mode == .months ? String(m / 12) : s.words.months[m % 12])
            .font(.system(size: 34, weight: .bold)).kerning(-0.5)
            .contentTransition(.numericText(value: Double(m)))
          if m >= 0 {
            Text(under(m)).font(.subheadline.weight(.medium)).foregroundStyle(.secondary).contentTransition(
              .numericText(value: Double(m)))
          }
        }
      }
      .frame(height: 64, alignment: .topLeading)
      Spacer()
      Text("P").font(.headline).foregroundStyle(.white).frame(width: 38, height: 38).background(
        Color.accentColor.gradient, in: .circle)
    }
    .padding(.horizontal, 18)
    .padding(.top, 2)
  }

  private func under(_ m: Int) -> String {
    switch s.mode {
    case .years: "\(s.index.size.formatted()) photos since \(String(s.index.month(s.index.size - 1) / 12))"
    case .months: "Months"
    case .all: String(m / 12)
    }
  }
}

struct SelectionHeader: View {
  let s: TimelineModel
  var body: some View {
    HStack {
      Button {
        s.view?.clearSelection()
      } label: {
        Image(systemName: "xmark").font(.body.weight(.semibold)).frame(width: 44, height: 44)
      }
      .keyboardShortcut(.cancelAction)
      .glassEffect(.regular.interactive(), in: .circle).accessibilityLabel("Cancel selection")
      Spacer()
      Text("\(s.selected) selected").font(.headline).monospacedDigit().padding(.horizontal, 18).frame(height: 44).glassEffect(
        .regular, in: .capsule
      )
      .accessibilityIdentifier("selected")
      Spacer()
      Button {
        s.view?.selectAll()
      } label: {
        Text("All").font(.body.weight(.semibold)).frame(minWidth: 28).padding(.horizontal, 10).frame(height: 44)
      }
      .keyboardShortcut("a")
      .glassEffect(.regular.interactive(), in: .capsule).accessibilityLabel("Select all")
    }
    .padding(.horizontal, 16)
    .padding(.top, 4)
  }
}

/// Years, Months, All, above the tab bar.
struct GroupingRow: View {
  let t: Timeline
  @Environment(\.tabViewBottomAccessoryPlacement) private var place
  @Namespace private var ns

  var body: some View {
    let g = t.model
    HStack(spacing: 0) {
      ForEach(Array(["Years", "Months", "All"].enumerated()), id: \.0) { k, text in
        Button {
          Haptics.shared.play(.tick)
          if let m = TimelineMode(rawValue: k) { g.go(m) }
        } label: {
          Text(text).font(.subheadline.weight(.semibold)).foregroundStyle(.primary)
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .background {
              if g.mode.rawValue == k { Capsule().fill(.primary.opacity(0.16)).matchedGeometryEffect(id: "on", in: ns) }
            }
            .contentShape(Capsule())
        }
        .buttonStyle(.plain)
      }
      if place != .inline {
        Menu {
          Toggle(
            "Day headings", systemImage: "list.bullet.below.rectangle",
            isOn: Binding(get: { g.headings }, set: { g.headings = $0 }))
          ForEach(Move.allCases, id: \.self) { m in Button(m.rawValue) { t.apply(m) } }
          Button("upload") { t.upload() }
        } label: {
          Image(systemName: "line.3.horizontal.decrease").font(.body.weight(.semibold)).frame(width: 46).frame(
            maxHeight: .infinity
          ).contentShape(Rectangle())
        }
        .accessibilityLabel("Assets shown")
      }
    }
    .padding(4)
  }
}
