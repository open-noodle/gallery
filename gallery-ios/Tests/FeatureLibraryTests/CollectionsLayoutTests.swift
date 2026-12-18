import CoreModel
import Foundation
import GalleryStrings
import Testing
@testable import FeatureLibrary

/// The Collections page's layout (#1425): its widgets, the stored `libraryLayout`, the untouched page that is today's, Albums
/// and Spaces against the bar, and the pins that leave the Pinned row. Pin texts are placeholders here (`P1`…): the layout
/// never reads them, it only compares them with `libraryPins`. `collections_layout.json` holds a case for each test.
struct CollectionsLayoutTests {
  typealias ID = CollectionsWidgetID

  /// The bar shows neither Albums nor Spaces, the server has Spaces, and Favorites is the one pin: a new user's page.
  static func context(
    pins: [String] = ["P1"], hasSpaces: Bool = true, bar: Set<CollectionsSection> = []
  ) -> CollectionsContext {
    CollectionsContext(pins: pins, hasSpaces: hasSpaces, untouchedShown: CollectionsContext.shownBesideBar(bar))
  }

  static func drawn(_ layout: CollectionsLayout, _ c: CollectionsContext) -> [String] {
    layout.drawn(c).map { "\($0.id.rawValue):\($0.size.rawValue)" }
  }

  static let today = [
    "pinned:row", "albums:medium", "spaces:medium", "favorites:tile", "videos:tile", "recentlyAdded:tile", "people:medium", "places:medium", "memories:medium",
  ]

  // MARK: The widgets

  /// Given the catalogue, then it lists the sections in today's order, each with the spec's sizes, default and bands, and
  /// every pin shares one descriptor: five sizes, all cells, removed rather than hidden.
  @Test func theCatalogueIsTodaysSectionsWithTheirSizes() {
    #expect(CollectionsSection.allCases == [
      .pinned, .albums, .spaces, .favorites, .videos, .recentlyAdded, .people, .places, .memories,
    ])
    func facts(_ id: ID) -> String {
      let g = id.grid
      let sizes = g.sizes.map { "\($0.rawValue)\(g.height($0) == .band ? "=" : "")" }.joined(separator: " ")
      return "\(sizes) *\(g.defaultSize.rawValue) \(g.removal == .hide ? "hide" : "remove") \(g.introduced == .shown ? "shown" : "hidden")"
    }
    #expect(CollectionsSection.allCases.map { facts(.section($0)) } == [
      "row= medium= *row hide shown",
      "small medium= large xlarge *medium hide shown",
      "small medium= large xlarge *medium hide shown",
      "tile strip small medium *tile hide shown",
      "tile strip small medium *tile hide shown",
      "tile strip small medium *tile hide shown",
      "small medium= large xlarge *medium hide shown",
      "small medium= large xlarge *medium hide shown",
      "small medium= large xlarge *medium hide shown",
    ])
    #expect(facts(.pin("P1")) == "tile strip small medium large *tile remove shown")
    #expect(ID.pin("P1").grid == ID.pin("anything else").grid)
    #expect(CollectionsCatalogue.widgets.map(\.id) == CollectionsSection.allCases.map { .section($0) })
  }

  /// Given the catalogue, then every widget has a name the strings know and an icon.
  @Test func everyWidgetHasANameAndAnIcon() {
    for id in CollectionsSection.allCases.map({ ID.section($0) }) + [.pin("P1")] {
      #expect(S.named(id.grid.name) != nil, "\(id.rawValue): \(id.grid.name)")
      #expect(!id.grid.icon.isEmpty, "\(id.rawValue)")
    }
  }

  /// Given stored ids, then a section's name and `pin:` with the pin's text, exactly, read back as themselves; `pin:` alone
  /// and an id this version does not know give nil.
  @Test func idsAreTheSectionNameOrPinAndItsText() {
    let text = #"{"photoList":{"_0":"favorites"}}"#
    #expect(ID(rawValue: "albums") == .section(.albums))
    #expect(ID(rawValue: "pin:\(text)") == .pin(text))
    #expect(ID.pin(text).rawValue == "pin:\(text)")
    #expect(ID(rawValue: "pin:a:b") == .pin("a:b"))
    for id in CollectionsSection.allCases.map({ ID.section($0) }) + [.pin("P1")] { #expect(ID(rawValue: id.rawValue) == id) }
    #expect(ID(rawValue: "pin:") == nil)
    #expect(ID(rawValue: "lens") == nil)
    #expect(ID(rawValue: "Albums") == nil)
  }

  // MARK: The untouched page

  /// Given nothing stored, then the page is today's: every section at its default size in today's order, Hidden empty,
  /// nothing touched and nothing to store; packed, each is a band on a row of its own, one under the other.
  @Test func theUntouchedPageIsTodays() {
    let layout = CollectionsLayout.read(nil, pins: ["P1"]), c = Self.context()
    #expect(Self.drawn(layout, c) == Self.today)
    #expect(layout.hiddenIds(c).isEmpty)
    #expect(layout.touched.isEmpty)
    #expect(layout.toStore == nil)
    #expect(layout.isReadable)
    #expect(layout.rowPins(c) == ["P1"])
    let packed = CollectionsLayout.pack(layout.drawn(c))
    let rows = packed.map { "\($0.id.rawValue) \($0.row)" }
    #expect(rows == [
      "pinned 0", "albums 1", "spaces 2", "favorites 3", "videos 3", "recentlyAdded 3", "people 4", "places 5", "memories 6",
    ])
    // The three lists are tiles side by side, the fourth place free; the shelves are bands.
    #expect(packed.filter { !$0.isBand }.map { "\($0.id.rawValue) \($0.column) \($0.columns)x\($0.rows)" } == [
      "favorites 0 1x1", "videos 1 1x1", "recentlyAdded 2 1x1",
    ])
  }

  /// Given a server without Spaces, then Spaces is neither drawn nor in Hidden and leaves no gap, and its entry keeps its place
  /// in what is stored after an edit.
  @Test func spacesWithoutTheCapabilityLeavesNoGapAndKeepsItsPlace() {
    var layout = CollectionsLayout.read(nil, pins: ["P1"])
    let c = Self.context(hasSpaces: false)
    #expect(Self.drawn(layout, c) == Self.today.filter { $0 != "spaces:medium" })
    #expect(layout.hiddenIds(c).isEmpty)
    #expect(CollectionsLayout.pack(layout.drawn(c)).map(\.row) == [0, 1, 2, 2, 2, 3, 4, 5])
    layout.hide(.section(.places), c)
    #expect(layout.grid.widgets.map(\.id) == ["pinned", "albums", "spaces", "favorites", "videos", "recentlyAdded", "people", "memories"])
  }

  // MARK: Albums and Spaces against the bar

  /// Given untouched Albums and Spaces, then each is drawn only while the bar does not show it, and while it does, it is
  /// listed in Hidden, to be added: decided on every draw.
  @Test func untouchedAlbumsAndSpacesFollowTheBar() {
    let layout = CollectionsLayout.read(nil, pins: ["P1"])
    let barAlbums = Self.context(bar: [.albums])
    #expect(Self.drawn(layout, barAlbums) == Self.today.filter { $0 != "albums:medium" })
    #expect(layout.hiddenIds(barAlbums) == [.section(.albums)])
    let barBoth = Self.context(bar: [.albums, .spaces])
    #expect(Self.drawn(layout, barBoth) == ["pinned:row", "favorites:tile", "videos:tile", "recentlyAdded:tile", "people:medium", "places:medium", "memories:medium"])
    #expect(Self.drawn(layout, Self.context()) == Self.today)
  }

  /// Given untouched Albums and Spaces while the bar has both tabs, then Hidden lists them, to be added. Added, Albums is
  /// touched and drawn where it was; hidden again it stays touched and listed; Reset gives it back to the bar. Spaces on a
  /// server without them is neither drawn nor listed. Added through the editor's restore, the same.
  @Test func albumsAndSpacesTheBarHoldsCanBeAdded() {
    let bar = Self.context(bar: [.albums, .spaces])
    var layout = CollectionsLayout.read(nil, pins: ["P1"])
    #expect(layout.hiddenIds(bar) == [.section(.albums), .section(.spaces)])
    layout.restore(.section(.albums), bar)
    #expect(layout.touched == ["albums"])
    #expect(Self.drawn(layout, bar) == ["pinned:row", "albums:medium", "favorites:tile", "videos:tile", "recentlyAdded:tile", "people:medium", "places:medium", "memories:medium"], "where it was")
    #expect(layout.hiddenIds(bar) == [.section(.spaces)])
    #expect(layout.isEdited, "written, so that it is still there at the next launch")
    let read = CollectionsLayout.read(layout.text, pins: ["P1"])
    #expect(Self.drawn(read, bar).contains("albums:medium"), "read back")
    layout.hide(.section(.albums), bar)
    #expect(layout.touched == ["albums"])
    #expect(!Self.drawn(layout, bar).contains("albums:medium"))
    #expect(Set(layout.hiddenIds(bar)) == [.section(.albums), .section(.spaces)])
    layout.reset()
    #expect(layout.touched.isEmpty)
    #expect(Self.drawn(layout, bar).count == 7, "the bar's again")
    #expect(layout.hiddenIds(bar) == [.section(.albums), .section(.spaces)])

    let noSpaces = Self.context(hasSpaces: false, bar: [.albums, .spaces])
    #expect(CollectionsLayout.read(nil, pins: ["P1"]).hiddenIds(noSpaces) == [.section(.albums)], "Spaces not offered: not listed")

    var edited = CollectionsLayout.read(nil, pins: ["P1"])
    let shown = Set(edited.drawn(bar).map(\.id))
    edited.restore(.section(.spaces), columns: 4) { shown.contains($0) }
    #expect(edited.touched == ["spaces"])
    #expect(Self.drawn(edited, bar).contains("spaces:medium"))
  }

  /// Given untouched Albums, when it is hidden, then it is touched: it is in Hidden even while the bar shows Albums, and once
  /// shown again it is drawn whatever the bar shows.
  @Test func hidingOrShowingAlbumsTouchesIt() {
    var layout = CollectionsLayout.read(nil, pins: ["P1"])
    layout.hide(.section(.albums), Self.context())
    #expect(layout.touched == ["albums"])
    #expect(layout.hiddenIds(Self.context(bar: [.albums])) == [.section(.albums)])
    layout.restore(.section(.albums), Self.context(bar: [.albums]))
    #expect(Self.drawn(layout, Self.context(bar: [.albums])).contains("albums:medium"))
    #expect(layout.touched == ["albums"])
  }

  /// Given untouched Spaces, when it is resized, then it is touched and stays drawn while the bar shows Spaces; a move touches
  /// nothing.
  @Test func resizingTouchesAndMovingDoesNot() {
    var layout = CollectionsLayout.read(nil, pins: ["P1"])
    layout.move(.section(.albums), to: 4, Self.context())
    #expect(layout.touched.isEmpty)
    layout.resize(.section(.spaces), to: .small, Self.context())
    #expect(layout.touched == ["spaces"])
    #expect(Self.drawn(layout, Self.context(bar: [.spaces])).contains("spaces:small"))
    #expect(!Self.drawn(layout, Self.context(bar: [.albums])).contains("albums:medium"), "Albums is still the bar's")
  }

  /// Given touched Albums and Spaces, when the layout is reset, then nothing is touched and the bar decides again.
  @Test func resetClearsTouched() {
    var layout = CollectionsLayout.read(nil, pins: ["P1"])
    layout.hide(.section(.albums), Self.context())
    layout.resize(.section(.spaces), to: .large, Self.context())
    layout.reset()
    #expect(layout.touched.isEmpty)
    #expect(Self.drawn(layout, Self.context()) == Self.today)
    #expect(Self.drawn(layout, Self.context(bar: [.albums, .spaces])).count == 7)
  }

  // MARK: Reading and writing

  /// Given an edited layout, then its text is `{v, widgets, hidden, touched}` with sorted keys and slashes as they are, and
  /// reading it back gives the same layout.
  @Test func whatIsWrittenIsReadBack() {
    let pins = ["P1", #"{"album":{"_0":"a/b"}}"#]
    let c = Self.context(pins: pins)
    var layout = CollectionsLayout.read(nil, pins: pins)
    layout.hide(.section(.places), c)
    layout.place(pins[1], at: 1, c)
    let text = layout.text
    #expect(text == #"{"hidden":["places"],"touched":[],"v":1,"widgets":[{"id":"pinned","size":"row"},{"id":"pin:{\"album\":{\"_0\":\"a/b\"}}","size":"tile"},{"id":"albums","size":"medium"},{"id":"spaces","size":"medium"},{"id":"favorites","size":"tile"},{"id":"videos","size":"tile"},{"id":"recentlyAdded","size":"tile"},{"id":"people","size":"medium"},{"id":"memories","size":"medium"}]}"#)
    #expect(layout.toStore == text)
    let again = CollectionsLayout.read(text, pins: pins)
    #expect(again.grid.widgets == layout.grid.widgets && again.grid.hidden == layout.grid.hidden && again.touched == layout.touched)
    #expect(again.toStore == text, "read and not changed: the text it came from")
  }

  /// Given damaged text, or text of another `v`, then the untouched page stands in, and the text is kept until the user
  /// changes the layout.
  @Test func unreadableTextIsTheDefaultAndKeptUntilAnEdit() {
    for text in [#"{"v":1,"widgets":[{"id":"people""#, #"{"v":2,"widgets":[],"hidden":[],"touched":[]}"#] {
      var layout = CollectionsLayout.read(text, pins: ["P1"])
      #expect(!layout.isReadable)
      #expect(Self.drawn(layout, Self.context()) == Self.today)
      #expect(layout.toStore == text)
      layout.hide(.section(.memories), Self.context())
      #expect(layout.toStore == layout.text)
      #expect(CollectionsLayout.read(layout.toStore, pins: ["P1"]).isReadable)
    }
  }

  /// Given ids this version does not know, then they stay where they are, undrawn and not in Hidden, and are written back.
  @Test func unknownIdsStayWhereTheyAre() {
    let text = #"{"hidden":["weather"],"touched":["albums","lens"],"v":1,"widgets":[{"id":"pinned","size":"row"},{"id":"lens","size":"giant"},{"id":"albums","size":"medium"},{"id":"spaces","size":"medium"},{"id":"quick","size":"row"},{"id":"people","size":"medium"},{"id":"places","size":"medium"},{"id":"memories","size":"medium"}]}"#
    var layout = CollectionsLayout.read(text, pins: ["P1"])
    #expect(Self.drawn(layout, Self.context()) == Self.today)
    #expect(layout.hiddenIds(Self.context()).isEmpty)
    layout.move(.section(.memories), to: 0, Self.context())
    #expect(layout.grid.widgets.map(\.id) == [
      "memories", "pinned", "lens", "albums", "spaces", "favorites", "videos", "recentlyAdded", "people", "places",
    ])
    #expect(layout.grid.hidden == ["weather"])
    #expect(layout.touched == ["albums", "lens"])
    #expect(layout.text.contains(#"{"id":"lens","size":"giant"}"#))
  }

  /// Given a layout stored while Favorites, Videos and Recently added were one quick row, then where the row stood they stand
  /// as three tiles, hidden where it was; the text is kept until an edit, which writes them in its place.
  @Test func aStoredQuickRowBecomesItsThreeLists() {
    let shown = #"{"hidden":[],"touched":[],"v":1,"widgets":[{"id":"pinned","size":"row"},{"id":"quick","size":"row"},{"id":"albums","size":"medium"}]}"#
    var layout = CollectionsLayout.read(shown, pins: ["P1"])
    #expect(Array(Self.drawn(layout, Self.context()).prefix(5)) == [
      "pinned:row", "favorites:tile", "videos:tile", "recentlyAdded:tile", "albums:medium",
    ])
    #expect(layout.toStore == shown)
    layout.hide(.section(.videos), Self.context())
    #expect(layout.text.contains(#"{"id":"favorites","size":"tile"},{"id":"recentlyAdded","size":"tile"}"#))
    #expect(!layout.text.contains("quick"))

    let hidden = #"{"hidden":["quick"],"touched":[],"v":1,"widgets":[{"id":"pinned","size":"row"},{"id":"albums","size":"medium"}]}"#
    let gone = CollectionsLayout.read(hidden, pins: ["P1"])
    #expect(gone.hiddenIds(Self.context()) == [.section(.favorites), .section(.videos), .section(.recentlyAdded)])
    #expect(gone.isNew.isEmpty)
  }

  /// Given a stored text without a section this version has, then it follows its `introduced` rule: shown, it is appended at
  /// its default size; hidden, it goes to Hidden marked new.
  @Test func aSectionTheTextLacksFollowsIntroduced() {
    let text = #"{"hidden":[],"touched":[],"v":1,"widgets":[{"id":"people","size":"small"},{"id":"pinned","size":"row"}]}"#
    let layout = CollectionsLayout.read(text, pins: ["P1"])
    #expect(Self.drawn(layout, Self.context()) == [
      "people:small", "pinned:row", "albums:medium", "spaces:medium", "favorites:tile", "videos:tile", "recentlyAdded:tile", "places:medium", "memories:medium",
    ])
    #expect(layout.isNew.isEmpty)
    var catalogue = CollectionsCatalogue.widgets
    catalogue[catalogue.count - 1].widget.introduced = .hidden
    let later = CollectionsLayout.read(text, pins: ["P1"], catalogue: catalogue)
    #expect(!Self.drawn(later, Self.context()).contains("memories:medium"))
    #expect(later.hiddenIds(Self.context()) == [.section(.memories)])
    #expect(later.isNew == [.section(.memories)])
  }

  /// Given a section introduced hidden, then it stays off the default page: a new user finds it in Hidden (not marked new),
  /// and Reset puts it back there, as the spec's "Reset restores the default layout" and "the default layout is today's
  /// page" say.
  @Test func aSectionIntroducedHiddenStaysOffTheDefaultPage() {
    var catalogue = CollectionsCatalogue.widgets
    catalogue[catalogue.count - 1].widget.introduced = .hidden
    let c = Self.context()
    let fresh = CollectionsLayout.read(nil, pins: ["P1"], catalogue: catalogue)
    #expect(!Self.drawn(fresh, c).contains("memories:medium"), "a new user's page")
    #expect(fresh.hiddenIds(c) == [.section(.memories)])
    #expect(fresh.isNew.isEmpty, "nothing is new to a new user")
    var shown = fresh
    shown.restore(.section(.memories), c)
    #expect(Self.drawn(shown, c).contains("memories:medium"))
    shown.reset(catalogue: catalogue)
    #expect(!Self.drawn(shown, c).contains("memories:medium"), "Reset: the default page")
    #expect(shown.hiddenIds(c) == [.section(.memories)])
  }

  // MARK: Pins

  /// Given three pins of which one has a widget, then the other two sit in the row in `libraryPins`' order, and the widget is
  /// drawn where it is stored.
  @Test func aPinWithoutAWidgetSitsInTheRow() {
    let c = Self.context(pins: ["P1", "P2", "P3"])
    let text = #"{"hidden":[],"touched":[],"v":1,"widgets":[{"id":"pinned","size":"row"},{"id":"pin:P2","size":"small"},{"id":"albums","size":"medium"}]}"#
    let layout = CollectionsLayout.read(text, pins: c.pins)
    #expect(layout.rowPins(c) == ["P1", "P3"])
    #expect(Array(Self.drawn(layout, c).prefix(3)) == ["pinned:row", "pin:P2:small", "albums:medium"])
  }

  /// Given a pin widget whose pin is no longer in `libraryPins`, then it is not drawn, the text is kept as it is while nothing
  /// changes, and the next write drops it.
  @Test func aWidgetOfAPinThatIsGoneIsDroppedAtTheNextWrite() {
    let text = #"{"hidden":[],"touched":[],"v":1,"widgets":[{"id":"pinned","size":"row"},{"id":"pin:P9","size":"small"},{"id":"albums","size":"medium"}]}"#
    var layout = CollectionsLayout.read(text, pins: ["P1"])
    #expect(!Self.drawn(layout, Self.context()).contains { $0.hasPrefix("pin:") })
    #expect(layout.toStore == text)
    layout.hide(.section(.videos), Self.context())
    #expect(!(layout.toStore ?? "").contains("P9"))
  }

  /// Given pins in the row, when one is placed on the page at an index, then it is a tile at that index among the drawn
  /// widgets and leaves the row.
  @Test func placingAPinMakesATileAtTheIndex() {
    let c = Self.context(pins: ["P1", "P2", "P3"])
    var layout = CollectionsLayout.read(nil, pins: c.pins)
    layout.place("P2", at: 2, c)
    #expect(Array(Self.drawn(layout, c).prefix(4)) == ["pinned:row", "albums:medium", "pin:P2:tile", "spaces:medium"])
    #expect(layout.rowPins(c) == ["P1", "P3"])
    #expect(layout.isEdited)
    layout.place("P7", at: 0, c)
    #expect(!layout.grid.widgets.contains { $0.id == "pin:P7" }, "only what is pinned")
  }

  /// Given a pin widget, when it is put back in the row at an index, then its widget is gone and the pin moves within
  /// `libraryPins` to that place in the row; past the row's end it goes last.
  @Test func puttingAPinBackMovesItWithinThePins() {
    let pins = ["P1", "P2", "P3", "P4"]
    var layout = CollectionsLayout.read(nil, pins: pins)
    layout.place("P3", at: 1, Self.context(pins: pins))
    layout.place("P2", at: 1, Self.context(pins: pins))
    // The row is P1, P4.
    var c = Self.context(pins: pins)
    let first = layout.putBack("P3", at: 0, c)
    #expect(first == ["P3", "P1", "P2", "P4"])
    #expect(!layout.grid.widgets.contains { $0.id == "pin:P3" })
    c = Self.context(pins: first)
    #expect(layout.rowPins(c) == ["P3", "P1", "P4"])
    let last = layout.putBack("P2", at: 9, c)
    #expect(last == ["P3", "P1", "P4", "P2"])
    #expect(layout.rowPins(Self.context(pins: last)) == last)
  }

  /// Given the Pinned row hidden, when a pin is pinned, then it lands as a tile at the start of the page; with the row shown it
  /// only joins the row.
  @Test func aPinPinnedWhileTheRowIsHiddenLandsAtTheStart() {
    var layout = CollectionsLayout.read(nil, pins: ["P1"])
    layout.pinned("P2", Self.context(pins: ["P1", "P2"]))
    #expect(!layout.isEdited)
    #expect(layout.rowPins(Self.context(pins: ["P1", "P2"])) == ["P1", "P2"])
    layout.hide(.section(.pinned), Self.context(pins: ["P1", "P2"]))
    let c = Self.context(pins: ["P1", "P2", "P3"])
    layout.pinned("P3", c)
    #expect(Self.drawn(layout, c).first == "pin:P3:tile")
    #expect(layout.rowPins(c) == ["P1", "P2"])
  }

  /// Given pin widgets and an edited page, when the layout is reset, then every pin is back in the row, in `libraryPins`'
  /// order, and nothing is unpinned.
  @Test func resetPutsEveryPinBackInTheRow() {
    let c = Self.context(pins: ["P1", "P2", "P3"])
    var layout = CollectionsLayout.read(nil, pins: c.pins)
    layout.place("P3", at: 0, c)
    layout.place("P1", at: 3, c)
    layout.resize(.pin("P1"), to: .large, c)
    layout.hide(.section(.people), c)
    layout.reset()
    #expect(Self.drawn(layout, c) == Self.today)
    #expect(layout.rowPins(c) == ["P1", "P2", "P3"])
    #expect(!layout.grid.widgets.contains { $0.id.hasPrefix("pin:") })
    #expect(layout.isEdited)
  }

  /// Given a pin with a widget, when it is unpinned, then it leaves `libraryPins` and its widget leaves the layout; a pin in
  /// the row only leaves the pins.
  @Test func unpinningRemovesThePinAndItsWidget() {
    let c = Self.context(pins: ["P1", "P2"])
    var layout = CollectionsLayout.read(nil, pins: c.pins)
    layout.place("P2", at: 1, c)
    #expect(layout.unpin("P2", c) == ["P1"])
    #expect(!layout.grid.widgets.contains { $0.id == "pin:P2" })
    #expect(layout.hiddenIds(c).isEmpty)
    var untouched = CollectionsLayout.read(nil, pins: c.pins)
    #expect(untouched.unpin("P1", c) == ["P2"])
    #expect(!untouched.isEdited)
  }

  /// The pin limit stays twelve: an older build keeps only the first twelve and writes them back.
  @Test func thePinLimitStaysTwelve() {
    #expect(Pins.most == 12)
  }
}
