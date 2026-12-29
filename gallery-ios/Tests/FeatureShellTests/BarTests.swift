import CoreModel
import Foundation
import Testing
@testable import FeatureShell

private let everything = Set(ShellPlace.allCases)

/// The bar as the user arranges it: never arranged, it is as it came; arranged, Photos first and Search last. A phone's and a
/// tablet's are arranged apart.
struct ChosenBarTests {
  @Test func neverArrangedTheBarIsAsItCame() {
    // A phone's has both Albums and Spaces, as a tablet's does.
    #expect(ShellBar(registered: everything).places == [.photos, .albums, .spaces, .library, .search])
    #expect(ShellBar(registered: everything, isWide: true).places == [.photos, .albums, .spaces, .library, .search])
    // The pages that may be added are not in it until they are chosen, even with a page and the server's cleanup.
    #expect(ShellBar(registered: everything, hasCleanup: true).places == [.photos, .albums, .spaces, .library, .search])
  }

  @Test func arrangingStartsFromWhatTheBarShows() {
    #expect(ShellBar(registered: everything).arrangement == [.photos, .albums, .spaces, .library, .search])
    #expect(BarArrangement(ShellBar(registered: everything)).places == [.photos, .albums, .spaces, .library, .search])
    #expect(BarArrangement(ShellBar(registered: everything, hasSpaces: false)).places == [.photos, .albums, .library, .search])
    #expect(BarArrangement(ShellBar(registered: everything, isWide: true)).places == [.photos, .albums, .spaces, .library, .search])
  }

  @Test func aPhonesArrangementAndATabletsAreApart() {
    let phone: [ShellPlace] = [.photos, .people, .library, .albums, .search], tablet: [ShellPlace] = [.photos, .map, .search]
    #expect(ShellBar(registered: everything, chosen: phone, chosenWide: tablet).places == phone)
    #expect(ShellBar(registered: everything, isWide: true, chosen: phone, chosenWide: tablet).places == tablet)
    // A tablet never arranged is as it came, whatever the phone's is, and so is a phone whatever the tablet's is.
    #expect(ShellBar(registered: everything, isWide: true, chosen: phone).places == [.photos, .albums, .spaces, .library, .search])
    #expect(ShellBar(registered: everything, chosenWide: tablet).places == [.photos, .albums, .spaces, .library, .search])
    #expect(BarArrangement(ShellBar(registered: everything, isWide: true, chosen: phone)).isWide)
    #expect(!BarArrangement(ShellBar(registered: everything, chosenWide: tablet)).isWide)
  }

  @Test func photosOpensTheBarAndSearchClosesIt() {
    #expect(ShellBar(registered: everything, chosen: [.search, .people, .photos]).places == [.photos, .people, .search])
    #expect(ShellBar(registered: everything, chosen: []).places == [.photos, .search])
    #expect(ShellBar(registered: everything, chosen: [.people, .people, .library, .map]).places == [.photos, .people, .library, .map, .search])
  }

  @Test func noMoreThanTheLimitAndNeverWithoutPhotosOrSearch() {
    let many: [ShellPlace] = [.photos, .people, .places, .map, .memories, .albums, .library, .archive, .trash, .partners, .search]
    for wide in [false, true] {
      let bar = ShellBar(registered: everything, isWide: wide, chosen: wide ? nil : many, chosenWide: wide ? many : nil)
      let shown = bar.places
      #expect(bar.limit == (wide ? ShellBar.mostWide : ShellBar.most))
      #expect(shown.count == min(bar.limit, many.count))
      #expect(shown == Array(many.dropLast().prefix(bar.limit - 1)) + [.search], "the last of the others go")
    }
  }

  @Test func aPlaceTheServerDoesNotHaveIsLeftOutNeverAnEmptyTab() {
    let chosen: [ShellPlace] = [.photos, .cleanup, .spaces, .library, .search]
    #expect(ShellBar(registered: everything, hasSpaces: false, chosen: chosen).places == [.photos, .library, .search])
    #expect(ShellBar(registered: everything, hasSpaces: true, hasCleanup: true, chosen: chosen).places == chosen)
    let trash: [ShellPlace] = [.photos, .trash, .search]
    #expect(ShellBar(registered: everything, hasTrash: false, chosen: trash).places == [.photos, .search])
    #expect(ShellBar(registered: everything, hasTrash: true, chosen: trash).places == trash)
    // Nor one without a page yet.
    #expect(ShellBar(registered: [.photos, .library, .search], chosen: [.photos, .people, .library, .search]).places == [.photos, .library, .search])
  }
}

@MainActor
struct ChosenBarModelTests {
  @Test func whoWasInAPlaceThatLeftTheBarGoesToPhotos() {
    let model = ShellModel(ShellBar(registered: everything, chosen: [.photos, .people, .library, .search]))
    model.select(.people)
    #expect(model.place == .people)
    var bar = model.bar
    bar.chosen = [.photos, .library, .search]
    model.set(bar)
    #expect(model.place == .photos)
  }

  @Test func whatOpensFromCleanupsOwnStackGoesOverTheLibrary() {
    let model = ShellModel(ShellBar(registered: everything, hasCleanup: true, chosen: [.photos, .cleanup, .library, .search]))
    model.select(.cleanup)
    model.open(.memories)
    #expect(model.place == .library && model.paths[.library] == [.memories] && model.paths[.cleanup] == nil)
    // Without the Library in the bar, over Photos.
    let bare = ShellModel(ShellBar(registered: everything, hasCleanup: true, chosen: [.photos, .cleanup, .search]))
    bare.select(.cleanup)
    bare.open(.library)
    #expect(bare.place == .photos && bare.paths[.photos] == [.library])
  }

  @Test func theLibraryOpensInTheTabThatIsOpenWhenTheBarHasNone() {
    let model = ShellModel(ShellBar(registered: everything, chosen: [.photos, .people, .search]))
    model.select(.people)
    model.open(.library)
    model.open(.lockedFolder)
    #expect(model.place == .people && model.paths[.people] == [.library, .lockedFolder])
  }
}

struct BarArrangementTests {
  private func arrangement(
    _ chosen: [ShellPlace]? = nil, hasSpaces: Bool = true, hasCleanup: Bool = false, hasTrash: Bool = true
  ) -> BarArrangement {
    BarArrangement(ShellBar(registered: everything, hasSpaces: hasSpaces, hasCleanup: hasCleanup, hasTrash: hasTrash, chosen: chosen))
  }

  @Test func onlyWhatTheServerHasIsOffered() {
    let pages: [ShellPlace] = [.people, .places, .map, .memories, .favorites, .folders, .archive, .trash, .sharedLinks, .partners]
    #expect(arrangement(hasSpaces: false).offered == [.albums, .library] + pages)
    #expect(arrangement(hasCleanup: true).offered.contains(.cleanup))
    #expect(!arrangement(hasTrash: false).offered.contains(.trash))
    #expect(arrangement().others == pages, "Albums and Spaces are in the bar as it came")
    #expect(arrangement([.photos, .spaces, .library, .search]).others == [.albums] + pages)
  }

  @Test func addingGoesBeforeSearchOrWhereItWasDroppedAndStopsWhenFull() {
    // As it came, a phone's bar is full already.
    var full = arrangement()
    #expect(full.isFull == (ShellBar.most == 5))
    if ShellBar.most == 5 {
      let more = full.add(.map)
      #expect(!more, "full")
      #expect(full.places == [.photos, .albums, .spaces, .library, .search])
    }
    let room: [ShellPlace] = [.photos, .spaces, .library, .search]
    var bar = arrangement(room)
    let r1 = bar.add(.people)
    #expect(r1)
    #expect(bar.places == [.photos, .spaces, .library, .people, .search])
    #expect(bar.isFull == (ShellBar.most == 5))
    if ShellBar.most == 5 {
      let more = bar.add(.map)
      #expect(!more, "full")
      #expect(bar.places.count == 5)
    }
    var dropped = arrangement(room)
    let r2 = dropped.add(.map, at: 0)
    #expect(r2)
    #expect(dropped.places == [.photos, .map, .spaces, .library, .search], "never before Photos")
    var late = arrangement(room)
    let r3 = late.add(.map, at: 99)
    #expect(r3)
    #expect(late.places == [.photos, .spaces, .library, .map, .search], "never after Search")
    var notOffered = arrangement([.photos, .library, .search], hasSpaces: false)
    let r4 = notOffered.add(.spaces)
    #expect(!r4)
    let r5 = notOffered.add(.photos)
    let r6 = notOffered.add(.search)
    #expect(!r5 && !r6)
  }

  @Test func photosAndSearchCannotBeRemovedNorMovedAndTheLibraryCan() {
    var bar = arrangement()
    let r7 = bar.remove(.photos)
    let r8 = bar.remove(.search)
    #expect(!r7 && !r8)
    let r10 = bar.remove(.spaces)
    #expect(r10)
    #expect(bar.places == [.photos, .albums, .library, .search])
    let r10b = bar.remove(.albums)
    #expect(r10b)
    #expect(bar.places == [.photos, .library, .search])
    let r9 = bar.remove(.library)
    #expect(r9)
    #expect(bar.places == [.photos, .search] && bar.chosen == [.photos, .search])
    var moving = arrangement([.photos, .albums, .library, .search])
    let r11 = moving.move(.photos, to: 2)
    let r12 = moving.move(.search, to: 1)
    #expect(!r11 && !r12)
    let r13 = moving.move(.library, to: 1)
    #expect(r13)
    #expect(moving.places == [.photos, .library, .albums, .search])
    let last = moving.move(.albums, to: 3)
    #expect(!last, "Search stays last")
    let r14 = moving.move(.albums, to: 0)
    #expect(r14)
    #expect(moving.places == [.photos, .albums, .library, .search], "Photos stays first")
  }

  @Test func earlierAndLaterStopAtTheFixedEnds() {
    var bar = arrangement([.photos, .albums, .library, .search])
    let r15 = bar.shift(.albums, by: -1)
    #expect(!r15)
    let r16 = bar.shift(.albums, by: 1)
    #expect(r16)
    #expect(bar.places == [.photos, .library, .albums, .search])
    let r17 = bar.shift(.albums, by: 1)
    #expect(!r17)
    let r18 = bar.shift(.photos, by: 1)
    let r19 = bar.shift(.search, by: -1)
    #expect(!r18 && !r19)
  }

  @Test func aListsMoveIsAmongTheMiddleOnes() {
    var bar = arrangement([.photos, .albums, .people, .library, .search])
    bar.move(fromOffsets: IndexSet(integer: 2), toOffset: 0)
    #expect(bar.places == [.photos, .library, .albums, .people, .search])
  }

  @Test func whatTheServerDoesNotHaveNowIsKeptWhenTheRestIsSaved() {
    var bar = arrangement([.photos, .cleanup, .people, .library, .search])
    #expect(bar.places == [.photos, .people, .library, .search])
    #expect(!bar.offered.contains(.cleanup))
    bar.remove(.people)
    #expect(bar.chosen == [.photos, .library, .cleanup, .search])
    #expect(ShellBar(registered: everything, hasCleanup: true, chosen: bar.chosen).places == [.photos, .library, .cleanup, .search])
  }

  /// Somebody was merged into somebody else: Back leads to who stayed, never to the page of who is gone, in any place.
  @MainActor @Test func aPageOfWhatIsGoneBecomesThatOfWhatStayed() {
    let gone = Route.person(RemoteId(high: 1, low: 1)), stays = Route.person(RemoteId(high: 2, low: 2)), other = Route.person(RemoteId(high: 3, low: 3))
    let model = ShellModel(ShellBar(registered: everything))
    model.paths = [.library: [.people(), gone, other, gone], .photos: [stays, gone], .search: [other]]
    model.replace(gone, with: stays)
    #expect(model.paths[.library] == [.people(), stays, other, stays])
    #expect(model.paths[.photos] == [stays], "not once more over itself")
    #expect(model.paths[.search] == [other])
  }
}
