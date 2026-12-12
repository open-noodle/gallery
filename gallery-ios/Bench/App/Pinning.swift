import CoreAPI
import CoreModel
import FeatureLibrary
import GalleryStrings
import SwiftUI

/// The Library's pinned row and its sheet of what may be pinned (20.5), over the bundled library: `-page pins`. Every list
/// is the whole library; the albums, spaces and partners are made up.
struct PinsStandIn: View {
  let t: Timeline
  @State private var model: LibraryModel?

  var body: some View {
    NavigationStack {
      List {
        if let model { PinnedRow(model, thumbs: t.model.thumbs) { _ in }.listRowSeparator(.hidden).listRowInsets(EdgeInsets()) }
      }
      .listStyle(.plain)
      .navigationTitle("Library")
    }
    .task {
      let model = model ?? make()
      self.model = model
      await model.run()
    }
  }

  private func make() -> LibraryModel {
    let snapshot = t.index.snapshot
    var s = LibraryServices(open: { _ in Whole(snapshot: snapshot) }, strings: t.model.strings)
    let albums = ["Été à Nice", "Berlin 2024", "Grandma's birthday", "Hiking in the Alps", "Kitchen renovation", "Wedding"]
    let spaces = ["Family", "Climbing club", "Flatmates"]
    func cover(_ n: Int) -> (RowKey?, UInt32) {
      snapshot.count > n ? (snapshot.key(n), snapshot.colors[n] & 0xFF_FFFF) : (nil, 0)
    }
    s.faces = { route in
      switch route {
      case let .album(id):
        let n = Int(id.low), c = cover(n * 7)
        return PinFace(albums[n], cover: c.0, color: c.1, symbol: "rectangle.stack")
      case let .space(id):
        let n = Int(id.low), c = cover(n * 11 + 3)
        return PinFace(spaces[n], cover: c.0, color: c.1, symbol: "person.2")
      default: return nil
      }
    }
    s.candidates = {
      albums.indices.map { (Route.album(RemoteId(high: 1, low: UInt64($0))), albums[$0]) }
        + spaces.indices.map { (Route.space(RemoteId(high: 2, low: UInt64($0))), spaces[$0]) }
    }
    s.partners = {
      [Partner(SharingUser(id: RemoteId(high: 3, low: 1), name: "Sam", email: "sam@example.com", avatarColor: "primary"), inTimeline: true)]
    }
    s.capabilities = { Capabilities([.trash], loaded: true) }
    return LibraryModel(s)
  }

  private struct Whole: TimelineSource {
    let snapshot: IndexSnapshot
    var scope: TimelineScope { .main(.both) }
    func states() -> AsyncStream<TimelineState> { AsyncStream { $0.yield(.ready(snapshot)) } }
    func refresh() {}
  }
}
