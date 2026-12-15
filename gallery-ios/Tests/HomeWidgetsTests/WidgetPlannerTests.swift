import CoreGraphics
import CoreModel
import Foundation
import Testing
@testable import HomeWidgets

/// The timelines of both widgets from a shelf, in every size the system offers.
struct WidgetPlannerTests {
  /// Of an iPhone 17 Pro Max at 3x, and an iPad's extra large at 2x.
  static let families: [(String, CGSize)] = [
    ("small", CGSize(width: 510, height: 510)), ("medium", CGSize(width: 1092, height: 510)),
    ("large", CGSize(width: 1092, height: 1146)), ("extraLarge", CGSize(width: 1432, height: 680)),
  ]
  private let now = Date(timeIntervalSince1970: 1_800_000_000)

  private func photo(_ n: Int, caption: String? = nil, memory: Int? = nil) -> ShelfPhoto {
    ShelfPhoto(id: id(n), file: "\(n).jpg", caption: caption, link: memory.map { .memory(id($0)) } ?? .photo(id(n)))
  }

  private func state(_ seed: UInt64) -> WidgetState { WidgetState(seed: seed, start: Int64(now.timeIntervalSince1970 * 1000)) }

  private var shelf: Shelf {
    var shelf = Shelf(writtenAt: 1, albums: [ShelfAlbum(id: id(50), name: "Holidays"), ShelfAlbum(id: id(51), name: "Empty")])
    shelf[.all] = ShelfSet((1...20).map { photo($0) })
    shelf[.favorites] = ShelfSet([photo(30)])
    shelf[.album(id(50))] = ShelfSet([photo(40), photo(41)])
    shelf[.album(id(51))] = ShelfSet([])
    shelf[.memories] = ShelfSet([photo(60, caption: "1 year ago", memory: 100), photo(61, caption: "2 years ago", memory: 101)])
    return shelf
  }

  @Test(arguments: families)
  func randomShowsTwelveTwentyMinutesApartThenAsksAgain(_ family: String, _ pixels: CGSize) {
    let plan = WidgetPlanner.random(nil, showAlbumName: true, shelf: .ready(shelf), pixels: pixels, now: now, state: state(7))
    #expect(plan.entries.count == 12 && plan.reload == .atEnd && plan.wish == nil, "\(family)")
    #expect(plan.entries.map(\.date) == (0..<12).map { now.addingTimeInterval(Double($0) * 20 * 60) })
    #expect(Set(plan.entries.compactMap(\.photo?.id)).count == 12 && plan.entries.allSatisfy { $0.pixels == pixels && $0.caption == nil })
    // Another timeline, another order.
    let next = WidgetPlanner.random(nil, showAlbumName: false, shelf: .ready(shelf), pixels: pixels, now: now, state: state(8))
    #expect(next.entries.map(\.photo) != plan.entries.map(\.photo))
    #expect(WidgetPlanner.random(.favorites, showAlbumName: false, shelf: .ready(shelf), pixels: pixels, now: now, state: state(7)).entries.map(\.photo) == [photo(30)])
  }

  @Test(arguments: families)
  func memoriesShowTheirPhotosInOrderWithTheirTitlesAndOpenTheMemory(_ family: String, _ pixels: CGSize) {
    let plan = WidgetPlanner.memories(shelf: .ready(shelf), pixels: pixels, now: now, state: state(7))
    #expect(plan.entries.map(\.photo) == [photo(60, caption: "1 year ago", memory: 100), photo(61, caption: "2 years ago", memory: 101)])
    #expect(plan.entries.map(\.caption) == ["1 year ago", "2 years ago"] && plan.reload == .atEnd)
    #expect(plan.entries.map { DeepLinkParser.parse($0.link?.absoluteString ?? "", signedIn: true) } == [.open(.memory(id(100))), .open(.memory(id(101)))])
  }

  @Test(arguments: families)
  func withoutMemoriesTheyAreRandomPhotos(_ family: String, _ pixels: CGSize) {
    var shelf = shelf
    shelf[.memories] = ShelfSet([])
    let plan = WidgetPlanner.memories(shelf: .ready(shelf), pixels: pixels, now: now, state: state(7))
    #expect(plan == WidgetPlanner.random(.all, showAlbumName: false, shelf: .ready(shelf), pixels: pixels, now: now, state: state(7)))
    #expect(plan.entries.count == 12 && plan.entries.allSatisfy { $0.caption == nil })
  }

  @Test func anAlbumWithItsNameAndItsStates() throws {
    let pixels = CGSize(width: 510, height: 510)
    let plan = WidgetPlanner.random(.album(id(50)), showAlbumName: true, shelf: .ready(shelf), pixels: pixels, now: now, state: state(1))
    #expect(Set(plan.entries.compactMap(\.photo?.id)) == [id(40), id(41)] && plan.entries.allSatisfy { $0.caption == "Holidays" })
    #expect(plan.wish == .album(id(50)))
    let unnamed = WidgetPlanner.random(.album(id(50)), showAlbumName: false, shelf: .ready(shelf), pixels: pixels, now: now, state: state(1))
    #expect(unnamed.entries.allSatisfy { $0.caption == nil })
    func says(_ choice: WidgetSource, _ shelf: Shelf?) -> WidgetMessage? {
      let plan = WidgetPlanner.random(choice, showAlbumName: false, shelf: ShelfContents(shelf), pixels: pixels, now: now, state: state(1))
      #expect(plan.entries.count == 1 && plan.entries[0].photo == nil && plan.entries[0].link == nil)
      return plan.entries.first?.message
    }
    // An empty album says so; one that is gone, or whose photos the app has not prepared yet, too.
    #expect(says(.album(id(51)), shelf) == .albumEmpty)
    #expect(says(.album(id(52)), shelf) == .albumMissing)
    var waiting = shelf
    waiting.collections.append(ShelfCollection(album: ShelfAlbum(id: id(52), name: "New")))
    #expect(says(.album(id(52)), waiting) == .albumWaiting)
    #expect(WidgetPlanner.random(.album(id(52)), showAlbumName: false, shelf: .ready(waiting), pixels: pixels, now: now, state: state(1)).wish == .album(id(52)))
    var unreachable = shelf
    unreachable[.album(id(51))] = ShelfSet([], isIncomplete: true)
    unreachable[.all] = ShelfSet([], isIncomplete: true)
    #expect(says(.album(id(51)), unreachable) == .unreachable && says(.all, unreachable) == .unreachable)
    #expect(says(.favorites, Shelf(writtenAt: 1)) == .noPhotos)
  }

  /// Signed out, or never opened: a tap opens the app, which is the sign-in.
  @Test func signedOutSaysSoAndWaitsForTheApp() {
    for plan in [
      WidgetPlanner.random(nil, showAlbumName: false, shelf: .signedOut, pixels: .zero, now: now, state: state(1)),
      WidgetPlanner.memories(shelf: .signedOut, pixels: .zero, now: now, state: state(1)),
    ] {
      #expect(plan.entries.map(\.message) == [.signedOut] && plan.reload == .never && plan.entries[0].link == nil)
    }
  }

  /// A photo's link opens it; signed out, the app signs in first and then opens it.
  @Test func aPhotoOpensInTheApp() throws {
    let link = try #require(ShelfLink.photo(id(7)).url?.absoluteString)
    #expect(DeepLinkParser.parse(link, signedIn: true) == .open(.asset(id(7))))
    #expect(DeepLinkParser.parse(link, signedIn: false) == .needsSession(.asset(id(7))))
    #expect(DeepLinkParser.parse(try #require(ShelfLink.memory(id(8)).url?.absoluteString), signedIn: false) == .needsSession(.memory(id(8))))
  }

  /// The widget links with the scheme its app registers: the preview's own, or the real app's public one.
  @Test func theLinkUsesTheSchemeTheAppRegisters() throws {
    #expect(ShelfLink.scheme(info: [:]) == "noodle-gallery-preview", "a bundle that names none is the preview")
    #expect(ShelfLink.scheme(info: ["DeepLinkScheme": "noodle-gallery"]) == "noodle-gallery")
    #expect(ShelfLink.scheme(info: ["DeepLinkScheme": ""]) == "noodle-gallery-preview", "an empty setting is none")
    let link = try #require(ShelfLink.photo(id(7)).url(scheme: "noodle-gallery")?.absoluteString)
    #expect(link.hasPrefix("noodle-gallery://asset?"))
    #expect(DeepLinkParser.parse(link, signedIn: true) == .open(.asset(id(7))))
    let memory = try #require(ShelfLink.memory(id(8)).url(scheme: "noodle-gallery")?.absoluteString)
    #expect(DeepLinkParser.parse(memory, signedIn: false) == .needsSession(.memory(id(8))))
  }
}
