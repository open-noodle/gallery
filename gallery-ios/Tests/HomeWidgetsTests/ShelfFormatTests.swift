import CoreGraphics
import CoreModel
import Foundation
import Testing
@testable import HomeWidgets

/// The shelf a widget reads: format 1 as the first widgets wrote it, format 2 with its optional sections, and anything newer as
/// "waiting", never as "signed out". The cases both apps share are `fixtures/widgets/shelf.json`'s.
struct ShelfFormatTests {
  private let now = Date(timeIntervalSince1970: 1_800_000_000)

  private func folder(_ text: String?) throws -> ShelfFolder {
    let url = FileManager.default.temporaryDirectory.appendingPathComponent("shelf-\(UUID().uuidString)")
    try FileManager.default.createDirectory(at: url, withIntermediateDirectories: true)
    if let text { try Data(text.utf8).write(to: url.appendingPathComponent(ShelfFolder.shelfName)) }
    return ShelfFolder(url)
  }

  /// As the app before format 2 wrote it, links in Swift's own encoding.
  private var formatOne: String {
    """
    {"format":1,"writtenAt":1,"albums":[{"id":"\(id(50))","name":"Holidays"}],
     "sets":{"album:\(id(50))":{"isIncomplete":false,"photos":[{"id":"\(id(40))","file":"40.jpg","link":{"photo":{"_0":"\(id(40))"}}}]},
             "memories":{"isIncomplete":false,"photos":[{"id":"\(id(60))","file":"60.jpg","caption":"1 year ago","link":{"memory":{"_0":"\(id(100))"}}}]}}}
    """
  }

  @Test func formatOneReadsAsBeforeAndShowsItsAlbum() throws {
    let folder = try folder(formatOne)
    defer { try? FileManager.default.removeItem(at: folder.url) }
    guard case let .ready(shelf) = folder.contents() else { Issue.record("not read"); return }
    #expect(shelf.collections == [ShelfCollection(identity: "album:\(id(50))", name: "Holidays", family: .album)])
    #expect(shelf[.memories]?.photos.first?.link == .memory(id(100)))
    let plan = WidgetPlanner.random(
      .album(id(50)), showAlbumName: true, shelf: .ready(shelf), pixels: .zero, now: now, state: WidgetState(seed: 1, start: 0)
    )
    #expect(plan.entries.map(\.photo?.id) == [id(40)] && plan.entries[0].caption == "Holidays" && plan.wish == .album(id(50)))
    #expect(plan.entries[0].photo?.link == .photo(id(40)))
  }

  @Test func formatTwoKeepsWhatItsOptionalSectionsSay() throws {
    var shelf = Shelf(writtenAt: 1, account: "account-1")
    shelf[.space(id(2))] = ShelfSet([
      ShelfPhoto(
        id: id(1), file: "1.jpg", link: .photo(id(1)), takenAt: "2024-06-01", place: "Lisbon, Portugal", ownerName: "Ana",
        memory: ShelfMemory(id: id(100), title: "Snow day", yearsAgo: 3, count: 12)
      )
    ])
    shelf.collections = [ShelfCollection(identity: "space:\(id(2))", name: "Family", family: .space, section: "spaces")]
    shelf.facts["space:\(id(2))"] = ShelfFacts(
      name: "Family", color: "blue", count: 612, newCount: 23, lastContributor: ShelfContributor(id: id(7), name: "Ana", color: "pink"),
      lastActivityAt: 5, recent: [ShelfPhoto(id: id(1), file: "1.jpg", link: .photo(id(1)))], neverOpened: false
    )
    shelf.backup = ShelfBackup(total: 10, done: 4, waiting: 6, state: .paused, reason: "wifi", lastUploadAt: 9)
    let folder = try folder(nil)
    defer { try? FileManager.default.removeItem(at: folder.url) }
    try folder.write(shelf)
    #expect(folder.contents() == .ready(shelf))
    let raw = try #require(try JSONSerialization.jsonObject(with: Data(contentsOf: folder.url.appendingPathComponent(ShelfFolder.shelfName))) as? [String: Any])
    #expect(raw["format"] as? Int == 2 && raw["albums"] == nil)
    // Without them, they are absent.
    try folder.write(Shelf(writtenAt: 1))
    guard case let .ready(bare) = folder.contents() else { Issue.record("not read"); return }
    #expect(bare.account == nil && bare.collections.isEmpty && bare.facts.isEmpty && bare.backup == nil)
  }

  @Test func aNewerFormatIsWaitingNeverSignedOut() throws {
    for text in [#"{"format":3,"writtenAt":1,"sets":{},"more":{"a":1}}"#, #"{"writtenAt":1}"#, "{not json", "[]"] {
      let folder = try folder(text)
      defer { try? FileManager.default.removeItem(at: folder.url) }
      #expect(folder.contents() == .waiting, "\(text)")
      #expect(folder.shelf() == nil)
      for plan in [
        WidgetPlanner.random(nil, showAlbumName: false, shelf: folder.contents(), pixels: .zero, now: now, state: WidgetState(seed: 1, start: 0)),
        WidgetPlanner.memories(shelf: folder.contents(), pixels: .zero, now: now, state: WidgetState(seed: 1, start: 0)),
      ] {
        #expect(plan.entries.map(\.message) == [.albumWaiting])
      }
    }
    let none = try folder(nil)
    defer { try? FileManager.default.removeItem(at: none.url) }
    #expect(none.contents() == .signedOut)
  }

  /// One item a reader does not know is skipped; the rest of the file is read.
  @Test func anUnknownCaseInAnItemSkipsThatItemOnly() throws {
    let text = """
      {"format":2,"writtenAt":1,
       "sets":{"all":{"isIncomplete":false,"photos":[
          {"id":"\(id(1))","file":"1.jpg","link":"asset?id=\(id(1))"},
          {"id":"\(id(2))","file":"2.jpg","link":{"place":{"_0":"Lisbon"}}},
          {"id":"\(id(3))","file":"3.jpg","link":"asset?id=\(id(3))","later":{"a":1}}]}},
       "collections":[{"identity":"album:\(id(50))","name":"Holidays","family":"album"},{"identity":"trip:1","name":"Trip","family":"trip"}],
       "backup":{"total":1,"done":0,"waiting":1,"state":"sleeping"},
       "feed":[{"v":9}]}
      """
    let folder = try folder(text)
    defer { try? FileManager.default.removeItem(at: folder.url) }
    guard case let .ready(shelf) = folder.contents() else { Issue.record("not read"); return }
    #expect(shelf[.all]?.photos.map(\.id) == [id(1), id(3)])
    #expect(shelf.collections.map(\.identity) == ["album:\(id(50))"])
    #expect(shelf.backup?.state == .unknown("sleeping"))
  }
}
