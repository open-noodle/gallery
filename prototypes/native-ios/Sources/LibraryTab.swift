import MapKit
import SwiftUI

struct Memory: Hashable { let title: String, from: Int, until: Int, cover: Int }
struct AlbumInfo { let album: Album, count: Int, cover: Int }
struct SpaceInfo { let space: Space, count: Int, covers: [Int] }
struct PersonInfo { let face: Face, count: Int }
struct PinInfo: Identifiable { let id: String, lat: Double, lon: Double, cover: Int, count: Int }

/// What the Library, Albums and Spaces screens show. Server-fed parts keep their last content while offline.
final class Shelves {
  var albums: [AlbumInfo] = [], spaces: [SpaceInfo] = [], people: [PersonInfo] = [], places: [PinInfo] = [], memories: [Memory] = []
  var favorites = 0, favoriteCover = -1, videos = 0, videoCover = -1, recentCover = -1, device = 0, archive = 0, trash = 0, locked = 0

  private static var last: (ObjectIdentifier, Int, Shelves)?

  static func of(_ st: Store) -> Shelves {
    if let l = last, l.0 == ObjectIdentifier(st), l.1 == st.version { return l.2 }
    let s = Shelves(st)
    last = (ObjectIdentifier(st), st.version, s)
    return s
  }

  private init(_ st: Store) {
    let fx = Fixtures.photos
    var perPerson = [Int](repeating: 0, count: Fixtures.people.count), perCity: [String: Int] = [:]
    var perAlbum = [Int](repeating: 0, count: Fixtures.albums.count), albumCover = [Int](repeating: -1, count: Fixtures.albums.count)
    var perSpace = [Int](repeating: 0, count: Fixtures.spaces.count), spaceCovers = [[Int]](repeating: [], count: Fixtures.spaces.count)
    var events: [(id: Int, from: Int, until: Int, cover: Int)] = []
    func wide(_ k: Int) -> Bool { fx[k].ratio > 1.1 && !fx[k].video }
    for r in 0..<st.size {
      let f = Int(st.flags[r])
      if f & Flags.gone != 0 { continue }
      if f & Flags.trashed != 0 { trash += 1; continue }
      if f & Flags.locked != 0 { locked += 1; continue }
      if f & Flags.archived != 0 { archive += 1; continue }
      let k = Int(st.src[r]), p = fx[k]
      if recentCover < 0 && r >= HEAD { recentCover = k }
      if f & Flags.favorite != 0 { favorites += 1; if favoriteCover < 0 && wide(k) { favoriteCover = k } }
      if p.video { videos += 1; if videoCover < 0 { videoCover = k } }
      if f & Flags.local != 0 { device += 1 }
      for x in p.people { perPerson[x] += 1 }
      if let c = p.city { perCity[c, default: 0] += 1 }
      let s = Int(st.space[r])
      if s >= 0 {
        perSpace[s] += 1
        if spaceCovers[s].count < 5 && !spaceCovers[s].contains(k) && (wide(k) || !spaceCovers[s].isEmpty) { spaceCovers[s].append(k) }
      }
      if r < 30_000 {
        for a in Fixtures.albums where st.inAlbum(r, a.k) {
          perAlbum[a.k] += 1
          if albumCover[a.k] < 0 && wide(k) { albumCover[a.k] = k }
        }
        let e = Int(st.event[r])
        if e >= 0 {
          if let n = events.indices.last, events[n].id == e {
            events[n].until = r + 1
            if wide(k) && !wide(events[n].cover) { events[n].cover = k }
          } else { events.append((e, r, r + 1, k)) }
        }
      }
    }
    let today = Day.today, c = Day.civil(today)
    for y in 1...7 {
      let d = Day.from(c.y - y, c.m, min(c.d, 28))
      let rows = (HEAD..<min(st.size, 30_000)).filter { abs(Int(st.day[$0]) - d) <= 5 && !st.has($0, Flags.trashed | Flags.locked | Flags.archived) }
      if rows.count >= 4 {
        let best = rows.first { wide(Int(st.src[$0])) } ?? rows[0]
        memories.append(Memory(title: y == 1 ? "1 year ago" : "\(y) years ago", from: rows[0], until: rows.last! + 1, cover: Int(st.src[best])))
      }
    }
    for e in events.dropFirst().prefix(6) {
      let n = Dictionary(grouping: e.from..<e.until) { fx[Int(st.src[$0])].cluster }.max { $0.value.count < $1.value.count }!.key
      memories.append(Memory(title: "\(Fixtures.clusters[n]) \(Day.civil(Int(st.day[e.from])).y)", from: e.from, until: e.until, cover: e.cover))
    }
    albums = Fixtures.albums.filter { perAlbum[$0.k] > 0 }.map { AlbumInfo(album: $0, count: perAlbum[$0.k], cover: max(0, albumCover[$0.k])) }
    spaces = Fixtures.spaces.map { SpaceInfo(space: $0, count: perSpace[$0.k], covers: spaceCovers[$0.k]) }
    people = Fixtures.people.map { PersonInfo(face: $0, count: perPerson[$0.k]) }.filter { $0.count > 0 }.sorted { $0.count > $1.count }
    places = Dictionary(grouping: fx.filter { $0.lat != nil && $0.city != nil && !$0.extra }) { $0.city! }.map { city, l in
      PinInfo(id: city, lat: l[0].lat!, lon: l[0].lon!, cover: l.max { $0.ratio < $1.ratio }!.k, count: perCity[city] ?? 0)
    }.filter { $0.count > 0 }.sorted { $0.count != $1.count ? $0.count > $1.count : $0.id < $1.id }
  }
}

// MARK: pieces

/// The page grows out of the card that was tapped, with the system's zoom.
enum Zoom { @MainActor static var ns: Namespace.ID? }

struct Card<V: View>: View {
  let app: Model, route: Route
  var radius: CGFloat = 26
  @ViewBuilder let content: V
  @Environment(\.zoom) private var ns
  var body: some View {
    Button { if !Fingers.several { app.push(route) } } label: { content.clipShape(.rect(cornerRadius: radius, style: .continuous)).contentShape(.rect(cornerRadius: radius)) }
      .buttonStyle(Press())
      .modifier(Source(id: route, ns: ns, radius: radius))
  }

  private struct Source: ViewModifier {
    let id: Route, ns: Namespace.ID?, radius: CGFloat
    func body(content: Content) -> some View {
      if let ns { content.matchedTransitionSource(id: id, in: ns) { $0.clipShape(.rect(cornerRadius: radius, style: .continuous)) } } else { content }
    }
  }
}

private struct ZoomKey: EnvironmentKey { static let defaultValue: Namespace.ID? = nil }
extension EnvironmentValues { var zoom: Namespace.ID? { get { self[ZoomKey.self] } set { self[ZoomKey.self] = newValue } } }

struct Captioned: View {
  let src: Int, title: String
  var sub: String?
  var icon: String?
  var size: CGFloat = 17
  var body: some View {
    let dark = shade(Fixtures.colors[src])
    Cover(src: src)
      .overlay { LinearGradient(stops: [.init(color: .clear, location: 0.2), .init(color: dark.opacity(0.62), location: 0.72), .init(color: dark.opacity(0.94), location: 1)], startPoint: .top, endPoint: .bottom) }
      .overlay(alignment: .bottomLeading) {
        HStack(spacing: 7) {
          if let icon { Image(systemName: icon).font(.system(size: size - 2, weight: .semibold)) }
          VStack(alignment: .leading, spacing: 0) {
            Text(title).font(.system(size: size, weight: .bold)).kerning(-0.2).lineLimit(2)
            if let sub { Text(sub).font(.footnote.weight(.medium)).opacity(0.85).lineLimit(1) }
          }
        }
        .foregroundStyle(.white)
        .padding(.horizontal, 14).padding(.bottom, 11)
      }
  }
}

struct ShelfTitle: View {
  let title: String
  var more: (() -> Void)?
  var body: some View {
    HStack {
      Text(title).font(.title2.weight(.bold)).kerning(-0.3)
      if let more { Button(action: more) { Image(systemName: "chevron.right").font(.body.weight(.semibold)).foregroundStyle(.secondary) }.accessibilityLabel("All \(title)") }
      Spacer()
    }
    .padding(.horizontal, 18).padding(.top, 22).padding(.bottom, 6)
  }
}

struct AlbumCard: View {
  let app: Model, a: AlbumInfo
  var body: some View {
    VStack(alignment: .leading, spacing: 1) {
      Card(app: app, route: .grid(.album(a.album.k))) { Cover(src: a.cover).aspectRatio(1, contentMode: .fit) }
      Text(a.album.name).font(.subheadline.weight(.semibold)).lineLimit(1).padding(.top, 6)
      Text(a.album.shared ? "\(a.count), shared" : "\(a.count)").font(.footnote).foregroundStyle(.secondary)
    }
  }
}

struct SpaceCard: View {
  let app: Model, x: SpaceInfo
  var body: some View {
    if let cover = x.covers.first {
      let dark = shade(Fixtures.colors[cover])
      Card(app: app, route: .grid(.space(x.space.k)), radius: 28) {
        Cover(src: cover)
          .overlay { LinearGradient(stops: [.init(color: .clear, location: 0.25), .init(color: dark.opacity(0.62), location: 0.7), .init(color: dark.opacity(0.95), location: 1)], startPoint: .top, endPoint: .bottom) }
          .overlay(alignment: .bottom) {
            HStack(alignment: .bottom) {
              VStack(alignment: .leading, spacing: 1) {
                HStack(spacing: 8) {
                  Circle().fill(Color(rgb: x.space.color)).frame(width: 10, height: 10).overlay { Circle().strokeBorder(.white, lineWidth: 1.5).padding(-1.5) }
                  Text(x.space.name).font(.title3.weight(.bold)).lineLimit(1)
                }
                Text(photosText(x.count)).font(.subheadline.weight(.medium)).opacity(0.85)
              }
              Spacer()
              Members(names: x.space.members)
            }
            .foregroundStyle(.white).padding(16)
          }
      }
    }
  }
}

struct Members: View {
  let names: [String]
  var body: some View {
    HStack(spacing: -9) {
      ForEach(Array(names.prefix(4).enumerated()), id: \.0) { k, n in
        Text(String(n.prefix(1))).font(.footnote.weight(.bold)).foregroundStyle(.white).frame(width: 30, height: 30)
          .background([Color.indigo, .teal, .orange, .pink][k % 4].gradient, in: .circle)
          .overlay { Circle().strokeBorder(.white.opacity(0.9), lineWidth: 1.5) }
      }
      if names.count > 4 { Text("+\(names.count - 4)").font(.caption.weight(.semibold)).padding(.leading, 13) }
    }
    .accessibilityLabel("\(names.count) members")
  }
}

struct PersonDot: View {
  let app: Model, p: PersonInfo
  var size: CGFloat = 72
  var body: some View {
    VStack(spacing: 6) {
      Card(app: app, route: .grid(.person(p.face.k)), radius: size / 2) { FaceImage(k: p.face.k).frame(width: size, height: size) }
      Text(p.face.name).font(.footnote.weight(.medium)).lineLimit(1)
    }
    .frame(width: size + 10)
  }
}

/// The system's map, centred on the user's own photos.
struct PlacesMap: View {
  let app: Model, pins: [PinInfo]
  var live = false

  var body: some View {
    let near = pins.filter { (6...22).contains($0.lon) && (36.5...49).contains($0.lat) }
    let c = CLLocationCoordinate2D(latitude: near.isEmpty ? 46 : near.map(\.lat).reduce(0, +) / Double(near.count), longitude: near.isEmpty ? 12 : near.map(\.lon).reduce(0, +) / Double(near.count))
    Map(initialPosition: .region(MKCoordinateRegion(center: c, span: MKCoordinateSpan(latitudeDelta: 13, longitudeDelta: 16))), interactionModes: live ? .all : []) {
      ForEach(live ? pins : spread(near)) { p in
        Annotation(p.id, coordinate: CLLocationCoordinate2D(latitude: p.lat, longitude: p.lon), anchor: .center) {
          Button { app.push(.grid(.place(p.id))) } label: {
            Cover(src: p.cover, big: false).frame(width: 46, height: 46).clipShape(.circle)
              .overlay { Circle().strokeBorder(.white, lineWidth: 2.5) }
              .overlay(alignment: .bottomTrailing) { Text("\(p.count)").font(.system(size: 10.5, weight: .bold)).foregroundStyle(.white).padding(.horizontal, 6).padding(.vertical, 1).background(.tint, in: .capsule).offset(x: 6, y: 2) }
              .shadow(color: .black.opacity(0.25), radius: 4, y: 2)
          }
          .buttonStyle(Press(scale: 0.9))
        }
        .annotationTitles(.hidden)
      }
    }
    .mapStyle(.standard(elevation: .flat, pointsOfInterest: .excludingAll))
  }

  private func spread(_ l: [PinInfo]) -> [PinInfo] {
    var out: [PinInfo] = []
    for p in l where !out.contains(where: { hypot($0.lat - p.lat, ($0.lon - p.lon) * 0.7) < 1.9 }) { out.append(p) }
    return out
  }
}

// MARK: Library

struct LibraryTab: View {
  let app: Model
  @Namespace private var ns

  var body: some View {
    _ = app.store.version
    let s = Shelves.of(app.store)
    let mode = Proto.shared.mode
    return ScrollView {
      VStack(spacing: 0) {
        if mode == .empty {
          EmptyState(app: app, surface: .recent).padding(.top, 120)
        } else {
          switch Proto.shared.look {
          case .shelves: Shelf(app: app, s: s, pinned: false)
          case .both: Shelf(app: app, s: s, pinned: true)
          case .mosaic: MosaicLook(app: app, s: s)
          case .index: IndexLook(app: app, s: s)
          }
        }
      }
      .redacted(reason: mode == .loading || mode == .firstRun ? .placeholder : [])
      .padding(.bottom, 30)
    }
    .environment(\.zoom, ns)
    .navigationTitle("Library")
    .toolbar { HeaderItems(app: app) }
    .modifier(Zooms(ns: ns))
  }
}

/// Pages in this stack zoom out of their card.
struct Zooms: ViewModifier {
  let ns: Namespace.ID
  func body(content: Content) -> some View {
    content.onAppear { Zoom.ns = ns }
  }
}

struct HeaderItems: ToolbarContent {
  let app: Model
  var body: some ToolbarContent {
    if Proto.shared.mode == .offline { ToolbarItem(placement: .topBarTrailing) { Image(systemName: "icloud.slash").accessibilityLabel("Offline") } }
    ToolbarItem(placement: .topBarTrailing) {
      Menu {
        Button("Account", systemImage: "person.crop.circle") { app.account = true }
        Button("Prototype panel", systemImage: "slider.horizontal.3") { app.panel = true }
      } label: { Image(systemName: "person.crop.circle.fill") } primaryAction: { app.account = true }
    }
  }
}

private struct Shelf: View {
  let app: Model, s: Shelves, pinned: Bool
  @Environment(\.horizontalSizeClass) private var width
  var body: some View {
    LazyVStack(alignment: .leading, spacing: 0) {
      if pinned { PinnedRow(app: app, s: s) }
      // What the tab bar holds is not repeated; a wide one holds both.
      if width == .regular {
        EmptyView()
      } else if Proto.shared.albumsInDock {
        ShelfTitle(title: "Spaces")
        row { ForEach(s.spaces, id: \.space.k) { SpaceCard(app: app, x: $0).frame(width: 290, height: 190) } }
      } else {
        ShelfTitle(title: "Albums") { app.push(.albums) }
        row { ForEach(s.albums, id: \.album.k) { AlbumCard(app: app, a: $0).frame(width: 156) } }
      }
      if !pinned {
        HStack(spacing: 10) {
          tile("Favorites", "heart.fill", s.favoriteCover, s.favorites, .favorites)
          tile("Videos", "play.fill", s.videoCover, s.videos, .videos)
          tile("Recent", "clock.fill", s.recentCover, nil, .recent)
        }
        .padding(.horizontal, 18).padding(.top, 18)
      }
      ShelfTitle(title: "People") { app.push(.people) }
      row { ForEach(s.people.prefix(12), id: \.face.k) { PersonDot(app: app, p: $0) } }
      ShelfTitle(title: "Places") { app.push(.places) }
      PlacesMap(app: app, pins: s.places).frame(height: 230).clipShape(.rect(cornerRadius: 28, style: .continuous)).padding(.horizontal, 18)
      ShelfTitle(title: "Memories") { app.push(.memories) }
      row { ForEach(s.memories.indices, id: \.self) { k in MemoryButton(app: app, list: s.memories, k: k).frame(width: 160, height: 220) } }
      More(app: app, s: s)
    }
  }

  private func row(@ViewBuilder _ c: () -> some View) -> some View {
    ScrollView(.horizontal, showsIndicators: false) { LazyHStack(alignment: .top, spacing: 12, content: c).padding(.horizontal, 18) }.scrollClipDisabled()
  }

  private func tile(_ t: String, _ icon: String, _ cover: Int, _ n: Int?, _ to: Surface) -> some View {
    Card(app: app, route: .grid(to), radius: 22) { Captioned(src: max(0, cover), title: t, sub: n?.formatted(), icon: nil, size: 15).frame(height: 104) }.frame(maxWidth: .infinity)
  }
}

private struct PinnedRow: View {
  let app: Model, s: Shelves
  var body: some View {
    VStack(alignment: .leading, spacing: 0) {
      ShelfTitle(title: "Pinned")
      ScrollView(.horizontal, showsIndicators: false) {
        HStack(spacing: 12) {
          pin("Favorites", max(0, s.favoriteCover), .favorites)
          if s.albums.count > 1 { pin(s.albums[1].album.name, s.albums[1].cover, .album(s.albums[1].album.k)) }
          if let x = s.spaces.first, let c = x.covers.first { pin(x.space.name, c, .space(x.space.k)) }
          pin("Videos", max(0, s.videoCover), .videos)
          pin("Recent", max(0, s.recentCover), .recent)
        }
        .padding(.horizontal, 18)
      }
      .scrollClipDisabled()
    }
  }

  private func pin(_ t: String, _ c: Int, _ to: Surface) -> some View {
    VStack(spacing: 6) {
      Card(app: app, route: .grid(to), radius: 24) { Cover(src: c).frame(width: 86, height: 86) }
      Text(t).font(.footnote.weight(.medium)).lineLimit(1)
    }
    .frame(width: 90)
  }
}

private struct MosaicLook: View {
  let app: Model, s: Shelves
  var body: some View {
    let g: CGFloat = 12
    VStack(spacing: g) {
      HStack(spacing: g) {
        Card(app: app, route: .albums) { Captioned(src: s.albums.first?.cover ?? 0, title: "Albums", sub: s.albums.count.formatted(), size: 24).frame(height: 250) }
        VStack(spacing: g) {
          Card(app: app, route: .people) {
            VStack(alignment: .leading) {
              HStack(spacing: -10) { ForEach(s.people.prefix(4), id: \.face.k) { FaceImage(k: $0.face.k).frame(width: 48, height: 48).overlay { Circle().strokeBorder(Color(.secondarySystemBackground), lineWidth: 3) } } }
              Spacer()
              Text("People").font(.headline)
            }
            .padding(14).frame(maxWidth: .infinity, alignment: .leading).frame(height: 119).background(Color(.secondarySystemBackground))
          }
          Card(app: app, route: .grid(.favorites)) { Captioned(src: max(0, s.favoriteCover), title: "Favorites", sub: s.favorites.formatted(), icon: "heart.fill").frame(height: 119) }
        }
      }
      ZStack(alignment: .bottomLeading) {
        PlacesMap(app: app, pins: s.places).frame(height: 200).clipShape(.rect(cornerRadius: 26, style: .continuous))
        Button { app.push(.places) } label: { Label("Places", systemImage: "map").font(.headline).padding(.horizontal, 14).frame(height: 40) }.glassEffect(.regular.interactive(), in: .capsule).padding(12)
      }
      HStack(spacing: g) {
        Card(app: app, route: .memories) { Captioned(src: s.memories.first?.cover ?? 0, title: "Memories", sub: s.memories.first?.title).frame(height: 150) }
        VStack(spacing: g) {
          Card(app: app, route: .grid(.videos), radius: 20) { Captioned(src: max(0, s.videoCover), title: "Videos", icon: "play.fill", size: 15).frame(height: 69) }
          Card(app: app, route: .grid(.recent), radius: 20) { Captioned(src: max(0, s.recentCover), title: "Recent", icon: "clock.fill", size: 15).frame(height: 69) }
        }
      }
    }
    .padding(.horizontal, 16)
    More(app: app, s: s)
  }
}

private struct IndexLook: View {
  let app: Model, s: Shelves
  @Environment(\.horizontalSizeClass) private var width
  var body: some View {
    PinnedRow(app: app, s: s)
    Rows {
      if width != .regular { RowLink(app: app, icon: "rectangle.stack", title: "Albums", n: s.albums.count, route: .albums) }
      RowLink(app: app, icon: "person.crop.circle", title: "People", n: s.people.count, route: .people)
      RowLink(app: app, icon: "map", title: "Places", n: s.places.count, route: .places)
      RowLink(app: app, icon: "sparkles", title: "Memories", n: s.memories.count, route: .memories)
      RowLink(app: app, icon: "play.circle", title: "Videos", n: s.videos, route: .grid(.videos))
      RowLink(app: app, icon: "clock", title: "Recently Added", n: nil, route: .grid(.recent), last: true)
    }
    .padding(.top, 20)
    More(app: app, s: s)
  }
}

private struct Rows<V: View>: View {
  @ViewBuilder let content: V
  var body: some View {
    VStack(spacing: 0) { content }.background(Color(.secondarySystemBackground), in: .rect(cornerRadius: 26, style: .continuous)).padding(.horizontal, 16)
  }
}

private struct RowLink: View {
  let app: Model, icon: String, title: String, n: Int?, route: Route
  var last = false
  var body: some View {
    Button { app.push(route) } label: {
      HStack(spacing: 14) {
        Image(systemName: icon).font(.body.weight(.medium)).foregroundStyle(.tint).frame(width: 28)
        Text(title)
        Spacer()
        if let n { Text(n.formatted()).foregroundStyle(.secondary).monospacedDigit() }
        Image(systemName: "chevron.right").font(.footnote.weight(.semibold)).foregroundStyle(.tertiary)
      }
      .padding(.horizontal, 16).frame(minHeight: 50).contentShape(Rectangle())
      .overlay(alignment: .bottom) { if !last { Divider().padding(.leading, 58) } }
    }
    .buttonStyle(.plain)
  }
}

/// The quiet group.
private struct More: View {
  let app: Model, s: Shelves
  var body: some View {
    Rows {
      RowLink(app: app, icon: "iphone", title: "On This Device", n: s.device, route: .grid(.device))
      RowLink(app: app, icon: "archivebox", title: "Archive", n: s.archive, route: .grid(.archive))
      RowLink(app: app, icon: "lock", title: "Locked Folder", n: nil, route: app.offline ? .soon("Locked Folder", "Opening it needs the server.") : .grid(.locked))
      RowLink(app: app, icon: "trash", title: "Trash", n: s.trash, route: .grid(.trash))
      RowLink(app: app, icon: "link", title: "Shared Links", n: nil, route: .soon("Shared Links", "Comes with the sharing screens."))
      RowLink(app: app, icon: "person.2.badge.gearshape", title: "Partners", n: nil, route: .soon("Partners", "Comes with the sharing screens."))
      RowLink(app: app, icon: "folder", title: "Folders", n: nil, route: .soon("Folders", "Comes later."))
      RowLink(app: app, icon: "wand.and.sparkles", title: "Cleanup", n: nil, route: .soon("Cleanup", "Comes later."), last: true)
    }
    .padding(.top, 28)
  }
}

/// A memory card outside the timeline; opens the same viewer.
struct MemoryButton: View {
  let app: Model, list: [Memory], k: Int
  var body: some View {
    Button {
      Haptics.tick()
      app.memory = OpenMemory(list: list, index: k, rect: { MemoryRects.all[$0] })
    } label: {
      Captioned(src: list[k].cover, title: list[k].title).clipShape(.rect(cornerRadius: 26, style: .continuous))
    }
    .buttonStyle(Press())
    .onGeometryChange(for: CGRect.self) { $0.frame(in: .global) } action: { MemoryRects.all[k] = $0 }
    .onDisappear { MemoryRects.all[k] = nil }
  }
}

enum MemoryRects { @MainActor static var all: [Int: CGRect] = [:] }
