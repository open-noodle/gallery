import CoreGraphics
import CoreModel
import Foundation
import Testing
@testable import HomeWidgets

/// The app writes a format 2 shelf for the sources placed widgets wished for, the widget reads it back from the folder and plans
/// its timeline: what the app may show is what the widget shows, and nothing else.
@Suite(.timeLimit(.minutes(1)))
struct WidgetEndToEndTests {
  private let start: Int64 = 1_800_000_000_000
  private var now: Date { Date(timeIntervalSince1970: Double(start) / 1000) }
  private let space = id(70), person = id(80), other = id(71)

  @Test func whatTheAppWritesForASpaceAndAPersonIsWhatTheirWidgetsShow() async throws {
    try await withFolder { folder in
      let library = FakeLibrary()
      library.state.withLock { state in
        state.albums = [ShelfAlbum(id: id(50), name: "Holidays")]
        state.collections = [
          ShelfCollection(identity: "album:\(id(50))", name: "Holidays", family: .album, section: "albums"),
          ShelfCollection(identity: "space:\(space)", name: "Family", family: .space, section: "spaces"),
          ShelfCollection(identity: "person:\(person)", name: "Mia", family: .person, section: "people"),
        ]
        state.account = "account-1"
      }
      library.set(.all, (1...3).map { ShelfCandidate(id: id($0)) })
      library.set(.space(space), [
        ShelfCandidate(id: id(10)),
        ShelfCandidate(id: id(11), isOwn: false, ownerName: "Ana", takenAt: "2024-06-01", place: "Lisbon"),
        ShelfCandidate(id: id(12), visibility: .archive, isOwn: false),
        ShelfCandidate(id: id(13), visibility: .locked), ShelfCandidate(id: id(14), isImage: false), ShelfCandidate(id: id(15), isTrashed: true),
      ])
      library.set(.person(person), [ShelfCandidate(id: id(20)), ShelfCandidate(id: id(21), visibility: .archive)])
      // Placed widgets asked for them.
      try folder.wish(.space(space), now: start)
      try folder.wish(.person(person), now: start - 1)

      let keeper = ShelfKeeper(folder) { [start] in start }
      try await keeper.commit(keeper.prepare(library), language: "en")

      let raw = try #require(
        try JSONSerialization.jsonObject(with: Data(contentsOf: folder.url.appendingPathComponent(ShelfFolder.shelfName))) as? [String: Any])
      #expect(raw["format"] as? Int == 2 && raw["account"] as? String == "account-1")

      let contents = folder.contents()
      let state = WidgetState(seed: 3, start: start)
      let pixels = CGSize(width: 510, height: 510)
      let frame = WidgetPlanner.random(
        WidgetSource(entity: "space:\(space)"), showAlbumName: true, shelf: contents, pixels: pixels, now: now, state: state)
      #expect(Set(frame.entries.compactMap(\.photo?.id)) == [id(10), id(11), id(12)] && frame.entries.count == 3)
      #expect(frame.entries.map(\.date) == (0..<3).map { now.addingTimeInterval(Double($0) * 20 * 60) })
      #expect(frame.entries.allSatisfy { $0.caption == "Family" && $0.photo.flatMap(folder.picture).map { FileManager.default.fileExists(atPath: $0.path) } == true })
      #expect(frame.reload == .atEnd && frame.wish == .space(space))
      let ana = try #require(frame.entries.first { $0.photo?.id == id(11) }?.photo)
      #expect(ana.ownerName == "Ana" && ana.takenAt == "2024-06-01" && ana.place == "Lisbon" && ana.link == .of(id(11), memory: nil, in: .space(space)))
      // Built again, the same timeline.
      #expect(WidgetPlanner.random(.space(space), showAlbumName: true, shelf: contents, pixels: pixels, now: now, state: state) == frame)

      let mia = WidgetPlanner.random(.person(person), showAlbumName: false, shelf: contents, pixels: pixels, now: now, state: state)
      #expect(mia.entries.map(\.photo?.id) == [id(20)] && mia.wish == .person(person))
      // A Space this account does not have, and a source this build does not know: not found, never all photos.
      for unknown in [WidgetSource.space(other), WidgetSource(entity: "foo:\(space)")] {
        #expect(WidgetPlanner.random(unknown, showAlbumName: false, shelf: contents, pixels: pixels, now: now, state: state).entries.map(\.message) == [.albumMissing])
      }
      // The album no widget asked for is listed, not prepared.
      #expect(WidgetPlanner.random(.album(id(50)), showAlbumName: false, shelf: contents, pixels: pixels, now: now, state: state).entries.map(\.message) == [.albumWaiting])
    }
  }
}
