import SwiftUI

struct AlbumsPage: View {
  let app: Model
  @Namespace private var ns
  @State private var query = ""
  var body: some View {
    _ = app.store.version
    let s = Shelves.of(app.store)
    return ScrollView {
      LazyVGrid(columns: [GridItem(.adaptive(minimum: 150), spacing: 14)], spacing: 20) {
        ForEach(s.albums.filter { query.isEmpty || $0.album.name.localizedCaseInsensitiveContains(query) }, id: \.album.k) { AlbumCard(app: app, a: $0) }
      }
      .padding(.horizontal, 18).padding(.vertical, 8)
    }
    .environment(\.zoom, ns)
    .modifier(Zooms(ns: ns))
    .navigationTitle("Albums")
    .searchable(text: $query, placement: .navigationBarDrawer(displayMode: .automatic), prompt: "Albums")
    .toolbar { HeaderItems(app: app) }
  }
}

struct SpacesTab: View {
  let app: Model
  @Namespace private var ns
  var body: some View {
    _ = app.store.version
    let s = Shelves.of(app.store)
    return ScrollView {
      LazyVGrid(columns: [GridItem(.adaptive(minimum: 320), spacing: 14)], spacing: 14) {
        ForEach(s.spaces, id: \.space.k) { SpaceCard(app: app, x: $0).frame(height: 208) }
      }
      .padding(.horizontal, 16)
    }
    .environment(\.zoom, ns)
    .modifier(Zooms(ns: ns))
    .navigationTitle("Spaces")
    .toolbar { HeaderItems(app: app) }
  }
}

struct PeoplePage: View {
  let app: Model
  @Namespace private var ns
  var body: some View {
    let s = Shelves.of(app.store)
    ScrollView {
      LazyVGrid(columns: [GridItem(.adaptive(minimum: 100), spacing: 12)], spacing: 22) { ForEach(s.people, id: \.face.k) { PersonDot(app: app, p: $0, size: 100) } }.padding(18)
    }
    .environment(\.zoom, ns)
    .modifier(Zooms(ns: ns))
    .navigationTitle("People")
  }
}

struct PlacesPage: View {
  let app: Model
  var body: some View {
    PlacesMap(app: app, pins: Shelves.of(app.store).places, live: true).ignoresSafeArea(edges: .bottom).navigationTitle("Places").navigationBarTitleDisplayMode(.inline)
  }
}

struct MemoriesPage: View {
  let app: Model
  @Namespace private var ns
  var body: some View {
    ScrollView {
      LazyVGrid(columns: [GridItem(.adaptive(minimum: 150), spacing: 12)], spacing: 12) {
        let l = Shelves.of(app.store).memories
        ForEach(l.indices, id: \.self) { k in MemoryButton(app: app, list: l, k: k).frame(height: 220) }
      }
      .padding(16)
    }
    .environment(\.zoom, ns)
    .modifier(Zooms(ns: ns))
    .navigationTitle("Memories")
  }
}

/// Any grid that is not the Photos tab.
struct GridPage: View {
  let app: Model, tab: Int, surface: Surface
  @State private var s: SurfaceState?
  @State private var askEmpty = false
  @Environment(\.horizontalSizeClass) private var width

  var body: some View {
    GeometryReader { geo in
      ZStack(alignment: .top) {
        Color(.systemBackground).ignoresSafeArea()
        if let s {
          let top = geo.safeAreaInsets.top
          let hero: CGFloat = surface.hero ? 320 : 0
          TimelineLayers(app: app, s: s, head: surface.hero ? hero + 4 : top + 10, foot: geo.safeAreaInsets.bottom + 20 + (width == .regular ? GroupingPill.height : 0), overviewHead: surface.hero ? hero + 12 : top + 12)
          if surface.hero { HeroHeader(app: app, s: s, height: hero).ignoresSafeArea().allowsHitTesting(false) }
          if s.lib.size == 0 { EmptyState(app: app, surface: surface) }
          GroupingPill(app: app, s: s)
          SelectionBar(app: app, s: s)
        }
      }
    }
    .navigationTitle(title)
    .navigationBarTitleDisplayMode(.inline)
    .navigationBarBackButtonHidden(s?.selecting ?? false)
    .toolbar {
      if !under.isEmpty {
        ToolbarItem(placement: .principal) {
          VStack(spacing: 0) {
            Text(title).font(.headline).lineLimit(1)
            Text(under).font(.footnote.weight(.semibold)).foregroundStyle(.primary.opacity(0.78)).lineLimit(1).monospacedDigit()
              .contentTransition(Policy.reduced ? .opacity : .numericText(value: Double(s?.titleDay ?? 0)))
          }
          .padding(.horizontal, 16)
          .frame(height: 44)
          .glassEffect(.regular, in: .capsule)
        }
      }
      if let s, s.selecting {
        ToolbarItem(placement: .topBarLeading) { Button("Cancel", systemImage: "xmark") { s.view?.clearSelection() } }
        ToolbarItem(placement: .topBarTrailing) { Button("All") { s.view?.selectAll() } }
      } else if surface == .trash, let s, s.lib.size > 0 {
        ToolbarItem(placement: .topBarTrailing) { Button("Empty") { askEmpty = true }.disabled(app.offline) }
      } else if let s, s.lib.size > 0, surface != .locked {
        ToolbarItem(placement: .topBarTrailing) { Button("Select") { if s.lib.size > 0 { s.view?.select(s.lib.uid(s.top.clamped(0, s.lib.size - 1))) } } }
      }
    }
    .confirmationDialog("Delete everything in the trash for good?", isPresented: $askEmpty, titleVisibility: .visible) {
      Button("Delete \(photosText(s?.lib.size ?? 0))", role: .destructive) {
        if let s { app.change(s.lib.rows.map { Int($0) }) { $0 | Flags.gone } }
      }
    }
    .toolbarVisibility(s?.selecting ?? false ? .hidden : .automatic, for: .tabBar)
    .modifier(ZoomIn(route: .grid(surface)))
    .onAppear {
      let x = s ?? SurfaceState(app, surface)
      s = x
      x.refresh()
      if !(app.grids[tab] ?? []).contains(where: { $0 === x }) { app.grids[tab, default: []].append(x) }
    }
    .onDisappear { app.grids[tab]?.removeAll { $0 === s } }
  }

  /// Without day headings this is where the time on screen can be read.
  private var under: String {
    guard let s, !s.selecting, s.mode == 2, let r = s.titleRange, !title.isEmpty else { return "" }
    return s.titleUnder.isEmpty ? r : "\(r) \(s.titleUnder)"
  }

  private var title: String {
    if let s, s.selecting { return "\(s.selected) selected" }
    if surface.hero, (s?.scrollY ?? 0) < 190, s?.mode == 2 { return "" }
    return surface.title
  }
}

private struct ZoomIn: ViewModifier {
  let route: Route
  @State private var ns = Zoom.ns
  func body(content: Content) -> some View {
    if let ns { content.navigationTransition(.zoom(sourceID: route, in: ns)) } else { content }
  }
}

struct HeroHeader: View {
  let app: Model, s: SurfaceState, height: CGFloat

  var body: some View {
    if s.lib.size > 0 {
      let src = cover
      let dark = shade(Fixtures.colors[src])
      let y = CGFloat(s.mode == 2 ? s.scrollY : 0)
      // Stretches when pulled, drifts when pushed.
      Cover(src: src)
        .frame(height: height + max(0, -y))
        .offset(y: max(0, y) * 0.35)
        .frame(height: height + max(0, -y))
        .clipped()
        .overlay {
          LinearGradient(stops: [.init(color: .black.opacity(0.3), location: 0), .init(color: .clear, location: 0.3), .init(color: .clear, location: 0.5), .init(color: dark.opacity(0.92), location: 1)], startPoint: .top, endPoint: .bottom)
        }
        .overlay(alignment: .bottomLeading) {
          VStack(alignment: .leading, spacing: 3) {
            Text(s.surface.title).font(.system(size: 36, weight: .bold)).kerning(-0.8)
            Text(line).font(.subheadline.weight(.medium)).opacity(0.88)
            if case .album(let k) = s.surface, !Fixtures.albums[k].desc.isEmpty { Text(Fixtures.albums[k].desc).font(.subheadline).opacity(0.75).lineLimit(2) }
            if case .space(let k) = s.surface { Members(names: Fixtures.spaces[k].members).padding(.top, 8) }
          }
          .foregroundStyle(.white)
          .padding(20)
        }
        .offset(y: -max(0, y))
        .opacity(s.mode == 2 || s.live.count > 1 ? 1 : 1)
    }
  }

  private var cover: Int {
    let sh = Shelves.of(app.store)
    switch s.surface {
    case .album(let k): return sh.albums.first { $0.album.k == k }?.cover ?? s.lib.src(0)
    case .space(let k): return sh.spaces[k].covers.first ?? s.lib.src(0)
    case .memory(let t, let a, _): return sh.memories.first { $0.title == t && $0.from == a }?.cover ?? s.lib.src(0)
    case .place(let c): return sh.places.first { $0.id == c }?.cover ?? s.lib.src(0)
    default: return s.lib.src(0)
    }
  }

  private var line: String {
    let n = s.lib.size
    switch s.surface {
    case .album, .memory:
      let a = Int(s.lib.day[n - 1]), b = Int(s.lib.day[0])
      let x = Day.civil(a), y = Day.civil(b)
      let from = x.y == y.y && x.m == y.m ? "\(x.d)" : x.y == y.y ? "\(x.d) \(Day.months[x.m - 1])" : Day.plain(a)
      return photosText(n) + ", " + (a == b ? Day.plain(a) : "\(from) to \(Day.plain(b))")
    case .space(let k): return "\(photosText(n)), \(Fixtures.spaces[k].members.count) members"
    default: return photosText(n)
    }
  }
}

/// A stand-in: the search design is settled elsewhere, its screens come later.
struct SearchTab: View {
  @Bindable var app: Model
  @Namespace private var ns
  var body: some View {
    let s = Shelves.of(app.store)
    let q = app.query
    List {
      if app.offline { Section { Label("Search needs the server.", systemImage: "icloud.slash").foregroundStyle(.secondary) } }
      Section("People") {
        ScrollView(.horizontal, showsIndicators: false) {
          HStack { ForEach(s.people.filter { q.isEmpty || $0.face.name.localizedCaseInsensitiveContains(q) }, id: \.face.k) { PersonDot(app: app, p: $0, size: 60) } }
        }
      }
      Section("Places") {
        ForEach(s.places.filter { q.isEmpty || $0.id.localizedCaseInsensitiveContains(q) }.prefix(6)) { p in
          Button { app.push(.grid(.place(p.id))) } label: {
            HStack {
              Cover(src: p.cover, big: false).frame(width: 44, height: 44).clipShape(.rect(cornerRadius: 11))
              Text(p.id)
              Spacer()
              Text(p.count.formatted()).foregroundStyle(.secondary)
            }
          }
          .tint(.primary)
        }
      }
    }
    .environment(\.zoom, ns)
    .modifier(Zooms(ns: ns))
    .navigationTitle("Search")
    .searchable(text: $app.query, prompt: "Photos, people, places")
  }
}
