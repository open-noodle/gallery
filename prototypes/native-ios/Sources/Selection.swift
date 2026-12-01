import SwiftUI

struct SelectionHeader: View {
  let app: Model, s: SurfaceState
  var body: some View {
    HStack {
      Button { s.view?.clearSelection() } label: { Image(systemName: "xmark").font(.body.weight(.semibold)).frame(width: 44, height: 44) }
        .glassEffect(.regular.interactive(), in: .circle)
        .accessibilityLabel("Cancel selection")
      Spacer()
      Text("\(s.selected) selected").font(.headline).monospacedDigit().contentTransition(.numericText(value: Double(s.selected)))
        .animation(Policy.move(Motion.snappy), value: s.selected)
        .padding(.horizontal, 18).frame(height: 44).glassEffect(.regular, in: .capsule)
      Spacer()
      Button { s.view?.selectAll() } label: { Text("All").font(.body.weight(.semibold)).frame(minWidth: 28).padding(.horizontal, 10).frame(height: 44) }
        .glassEffect(.regular.interactive(), in: .capsule)
        .accessibilityLabel("Select all")
    }
    .padding(.horizontal, 16)
    .padding(.top, 4)
  }
}

/// What can be done with the photos, where the tab bar was.
struct SelectionBar: View {
  let app: Model, s: SurfaceState
  @State private var sharing = false

  private var rows: Set<Int> { s.view?.chosen ?? [] }

  var body: some View {
    VStack {
      Spacer()
      if s.selecting {
        HStack(spacing: 0) {
          if s.surface == .trash {
            item("Restore", "arrow.uturn.backward") { app.send(s, rows, to: "Restore", text: "\(app.count(rows.count)) restored") { $0 & ~Flags.trashed } }
            item("Delete", "trash.slash", .red) { app.send(s, rows, to: "Delete", text: "\(app.count(rows.count)) deleted") { $0 | Flags.gone } }
          } else {
            item("Share", "square.and.arrow.up", server: false) { sharing = true }
            item("Favorite", allFavorite ? "heart.fill" : "heart") { app.favorite(rows) }
            item("Add to", "plus.rectangle.on.rectangle") { app.picker = Picking(rows: rows, from: s) }
            if s.surface == .archive {
              item("Unarchive", "tray.and.arrow.up") { app.send(s, rows, to: "Unarchive", text: "\(app.count(rows.count)) unarchived") { $0 & ~Flags.archived } }
            } else {
              item("Archive", "archivebox") { app.send(s, rows, to: "Archive", text: "\(app.count(rows.count)) archived") { $0 | Flags.archived } }
            }
            item("Trash", "trash", .red) { app.send(s, rows, to: "Trash", text: "\(app.count(rows.count)) moved to trash") { ($0 | Flags.trashed) & ~Flags.favorite } }
          }
        }
        .padding(.horizontal, 8)
        .frame(height: 62)
        .glassEffect(.regular, in: .capsule)
        .padding(.horizontal, 20)
        .padding(.bottom, 4)
        .frame(maxWidth: 560)
        .transition(Policy.reduced ? .opacity : .move(edge: .bottom).combined(with: .opacity))
        .sheet(isPresented: $sharing) {
          ShareSheet(items: rows.prefix(20).map { Fixtures.url(Int(app.store.src[$0]), big: true) }).presentationDetents([.medium, .large])
        }
      }
    }
  }

  private var allFavorite: Bool {
    _ = s.selected
    return !rows.isEmpty && rows.allSatisfy { app.store.has($0, Flags.favorite) }
  }

  private func item(_ label: String, _ icon: String, _ tint: Color = .primary, server: Bool = true, _ act: @escaping () -> Void) -> some View {
    Button(action: act) {
      VStack(spacing: 4) {
        Image(systemName: icon).font(.system(size: 20, weight: .medium)).frame(height: 24).contentTransition(.symbolEffect(.replace))
        Text(server && app.offline ? "Offline" : label).font(.system(size: 10, weight: .medium)).lineLimit(1)
      }
      .foregroundStyle(tint)
      .frame(maxWidth: .infinity)
      .contentShape(Rectangle())
    }
    .buttonStyle(Press(scale: 0.86))
    .disabled(server && app.offline)
    .opacity(server && app.offline ? 0.4 : 1)
    .accessibilityLabel(label)
    .onGeometryChange(for: CGPoint.self) { CGPoint(x: $0.frame(in: .global).midX, y: $0.frame(in: .global).midY - 8) } action: { app.anchors[label] = $0 }
  }
}

struct ShareSheet: UIViewControllerRepresentable {
  let items: [URL]
  func makeUIViewController(context: Context) -> UIActivityViewController { UIActivityViewController(activityItems: items, applicationActivities: nil) }
  func updateUIViewController(_ c: UIActivityViewController, context: Context) {}
}

/// Albums and the spaces the user may add to.
struct PickerSheet: View {
  let app: Model, pick: Picking
  @Environment(\.dismiss) private var dismiss
  @State private var query = ""

  var body: some View {
    NavigationStack {
      List {
        Section("Spaces") {
          ForEach(Fixtures.spaces.filter { $0.role != .viewer && match($0.name) && pick.from?.surface != .space($0.k) }, id: \.k) { x in
            row(x.name, "\(x.members.count) members", app.store.view(.space(x.k)), Color(rgb: x.color)) { add(space: x.k, x.name) }
          }
        }
        Section("Albums") {
          ForEach(Fixtures.albums.filter { match($0.name) && pick.from?.surface != .album($0.k) }, id: \.k) { a in
            row(a.name, a.shared ? "Shared" : "", app.store.view(.album(a.k)), nil) { add(album: a.k, a.name) }
          }
        }
      }
      .searchable(text: $query, prompt: "Albums and spaces")
      .navigationTitle("Add \(app.count(pick.rows.count))")
      .navigationBarTitleDisplayMode(.inline)
      .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Cancel", systemImage: "xmark") { dismiss() } } }
    }
    .presentationDetents([.medium, .large])
  }

  private func match(_ n: String) -> Bool { query.isEmpty || n.localizedCaseInsensitiveContains(query) }

  private func row(_ name: String, _ sub: String, _ lib: Library, _ dot: Color?, _ act: @escaping () -> Void) -> some View {
    Button(action: act) {
      HStack(spacing: 14) {
        if lib.size > 0 { Cover(src: lib.src(0), big: false).frame(width: 48, height: 48).clipShape(.rect(cornerRadius: 12)) }
        VStack(alignment: .leading) {
          HStack(spacing: 6) {
            if let dot { Circle().fill(dot).frame(width: 9, height: 9) }
            Text(name).font(.body.weight(.medium))
          }
          Text([photosText(lib.size), sub].filter { !$0.isEmpty }.joined(separator: ", ")).font(.footnote).foregroundStyle(.secondary)
        }
      }
    }
    .tint(.primary)
  }

  private func add(album: Int? = nil, space: Int? = nil, _ name: String) {
    let cover = pick.rows.first.map { Int(app.store.src[$0]) } ?? -1
    if let a = album { app.store.albumExtra[a, default: []].formUnion(pick.rows) }
    if let x = space { app.store.spaceExtra[x, default: []].formUnion(pick.rows) }
    dismiss()
    pick.from?.view?.clearSelection()
    app.store.touch()
    app.refreshAll()
    Haptics.confirm()
    app.say("Added to \(name)", cover: cover) {
      if let a = album { app.store.albumExtra[a]?.subtract(pick.rows) }
      if let x = space { app.store.spaceExtra[x]?.subtract(pick.rows) }
      app.refreshAll()
    }
  }
}
