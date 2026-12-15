import CoreModel
import Foundation
import Testing
@testable import HomeWidgets

/// Quick actions and the app's shortcuts (`specs/2026-12-15-native-widgets-design.md`, "8. Quick actions", "iOS app
/// shortcuts"). What each size shows and which Space a shortcut names are the shared cases' (`fixtures/widgets/quick.json`); here,
/// where each link goes in the app, and a shortcut handed back by the system, warm or on a cold launch.
@MainActor
struct QuickActionsTests {
  private func route(_ link: ShelfLink, signedIn: Bool = true) -> DeepLink {
    DeepLinkParser.parse("noodle-gallery-preview://\(link.path)", signedIn: signedIn)
  }

  /// Each tile opens its own screen: search with the keyboard up, the Spaces tab, the backup sheet, today's memories.
  @Test func eachTileOpensItsScreen() {
    let plan = WidgetPlanner.quick(family: "systemSmall")
    let routes = plan.tiles.map { route($0.link) }
    #expect(plan.tiles.map(\.id) == ["search", "spaces", "backup", "memories"])
    #expect(routes == [.open(.search), .open(.spaces), .open(.backup), .open(.memory())])
    #expect(plan.field == nil)
  }

  /// The medium size's field searches too.
  @Test func theFieldSearches() throws {
    let field = try #require(WidgetPlanner.quick(family: "systemMedium").field)
    #expect(route(field.link) == .open(.search))
    #expect(field.title == WidgetSaying("search_your_photos"))
  }

  private func space(_ n: Int, _ name: String, new: Int?, at: Int64? = nil, neverOpened: Bool = false) -> (id: RemoteId, facts: ShelfFacts) {
    (id(n), ShelfFacts(name: name, newCount: new, lastActivityAt: at, neverOpened: neverOpened ? true : nil))
  }

  /// Search, the busiest Space, Back up now, On this day; each goes where its tile or control goes.
  @Test func shortcutsOpenTheirScreens() throws {
    let items = WidgetPlanner.shortcuts(spaces: [space(1, "Family", new: 23), space(2, "Work", new: 5)])
    #expect(items.map(\.kind) == [.search, .space, .backup, .memories])
    #expect(items.map { route($0.link) } == [.open(.search), .open(.space(id(1))), .open(.backUpNow), .open(.memory())])
    #expect(items[1].title == WidgetSaying(said: "Family"))
    #expect(items[1].subtitle == WidgetSaying("widget_quick_space_new", ["count": .number(23)]))
  }

  /// No Spaces or none with new photos: no Space item. Signed out: none at all. One never opened counts all its photos.
  @Test func withoutABusySpaceThereIsNoSpaceItem() {
    #expect(WidgetPlanner.shortcuts(spaces: []).map(\.kind) == [.search, .backup, .memories])
    #expect(WidgetPlanner.shortcuts(spaces: [space(1, "Family", new: 0), space(2, "Work", new: nil)]).map(\.kind) == [.search, .backup, .memories])
    let never = WidgetPlanner.shortcuts(spaces: [space(1, "Family", new: 23), space(2, "Trip", new: 612, neverOpened: true)])
    #expect(never.first { $0.kind == .space }?.link == .space(id(2)))
    #expect(WidgetPlanner.shortcuts(spaces: nil).isEmpty)
  }

  /// A tie goes to the latest activity, then the name ignoring case, then the id.
  @Test func tiesAreBrokenTheSameWayEachTime() {
    let pick = { (spaces: [(id: RemoteId, facts: ShelfFacts)]) in WidgetPlanner.shortcuts(spaces: spaces).first { $0.kind == .space }?.link }
    #expect(pick([space(1, "alpha", new: 7, at: 1), space(2, "Beta", new: 7, at: 2)]) == .space(id(2)))
    #expect(pick([space(1, "alpha", new: 7), space(2, "Beta", new: 7, at: 1)]) == .space(id(2)))
    #expect(pick([space(2, "Beta", new: 7, at: 1), space(1, "alpha", new: 7, at: 1)]) == .space(id(1)))
    #expect(pick([space(2, "Family", new: 7, at: 1), space(1, "Family", new: 7, at: 1)]) == .space(id(1)))
  }

  /// What the system hands back opens what was put in it; a type or link this build does not know opens nothing, never another
  /// screen.
  @Test func aShortcutHandedBackOpensItsLink() throws {
    let items = WidgetPlanner.shortcuts(spaces: [space(1, "Family", new: 23)])
    for item in items {
      let back = QuickShortcut.link(type: item.type(prefix: "app.id"), userInfo: item.userInfo)
      #expect(back == item.link)
    }
    // Without what was put in it, those that need nothing more still open.
    #expect(QuickShortcut.link(type: "app.id.search", userInfo: nil) == .search)
    #expect(QuickShortcut.link(type: "app.id.memories", userInfo: nil) == ShelfLink(path: "memory"))
    #expect(QuickShortcut.link(type: "app.id.backup", userInfo: [:]) == .backUpNow)
    // A Space needs its id, and only a Space's link.
    #expect(QuickShortcut.link(type: "app.id.space", userInfo: nil) == nil)
    #expect(QuickShortcut.link(type: "app.id.space", userInfo: ["link": "backup?now=1"]) == nil)
    #expect(QuickShortcut.link(type: "app.id.space", userInfo: ["link": "space?id=nope"]) == nil)
    #expect(QuickShortcut.link(type: "app.id.later", userInfo: ["link": "search"]) == nil)
  }

  /// On a cold launch the scene hands the shortcut over before any screen is up: it waits, is taken once, and a signed-out app
  /// signs in first. Warm, whoever listens is told.
  @Test func aColdLaunchShortcutWaitsForTheScreen() throws {
    let inbox = LinkInbox()
    let item = try #require(WidgetPlanner.shortcuts(spaces: [space(1, "Family", new: 3)]).first { $0.kind == .space })
    let url = try #require(item.link.url(scheme: "noodle-gallery-preview"))
    inbox.open(url)
    let taken = try #require(inbox.take())
    #expect(inbox.take() == nil)
    #expect(DeepLinkParser.parse(taken.absoluteString, signedIn: false) == .needsSession(.space(id(1))))
    var told = 0
    let watch = NotificationCenter.default.addObserver(forName: inbox.notification, object: inbox, queue: nil) { _ in told += 1 }
    defer { NotificationCenter.default.removeObserver(watch) }
    inbox.open(url)
    #expect(told == 1 && inbox.take() == url)
  }
}
