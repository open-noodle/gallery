import CoreModel
import Testing

private extension RemoteId {
  static func number(_ n: UInt64) -> RemoteId { RemoteId(high: 0, low: n) }
}

/// `web/src/lib/gallery/create/collage-editor.spec.ts`.
struct CollageMakerTests {
  private func make(_ available: Int, _ count: Int) throws -> CollageMaker {
    try #require(CollageMaker((0..<available).map { CreatePhoto(id: .number(UInt64($0 + 1)), width: 3000, height: 4000) }, count: count))
  }

  @Test func startsWithTheFirstPhotosAndLeavesTheOthersToChooseFrom() throws {
    let maker = try make(10, 4)
    #expect(Set(maker.chosen) == [.number(1), .number(2), .number(3), .number(4)])
    #expect(maker.frames.count == 4 && maker.photos.count == 10)
  }

  @Test func addsAndRemovesPhotosWithinTheLimits() throws {
    var maker = try make(8, 5)
    maker.choose(.number(7))
    #expect(maker.chosen.contains(.number(7)) && maker.chosen.count == Collage.maxPhotos)
    maker.choose(.number(8))
    #expect(!maker.chosen.contains(.number(8)))
    for id in maker.chosen { maker.choose(id) }
    #expect(maker.chosen.count == Collage.minPhotos && maker.frames.count == Collage.minPhotos)
  }

  @Test func putsANewPhotoInTheSelectedFrameAndLeavesTheOthers() throws {
    var maker = try make(6, 3)
    let before = maker.chosen
    maker.select(1)
    maker.choose(.number(6))
    #expect(maker.chosen == [before[0], .number(6), before[2]] && maker.selected == nil)
  }

  @Test func swapsTwoPhotosThatAreBothOnThePage() throws {
    var maker = try make(3, 3)
    let before = maker.chosen
    maker.select(0)
    maker.choose(before[2])
    #expect(maker.chosen == [before[2], before[1], before[0]])
  }

  @Test func keepsTheZoomWithThePhotoNotTheFrame() throws {
    var maker = try make(3, 3)
    let before = maker.chosen
    maker.zoom(at: 0, to: 99)
    maker.select(0)
    maker.choose(before[2])
    #expect(maker.view(of: before[0]).zoom == Collage.maxZoom && maker.view(of: before[2]) == .start)
  }

  @Test func aSecondTapOnAFrameLetsGoOfItAndAPhotoCanBeDragged() throws {
    var maker = try make(3, 3)
    maker.select(1)
    maker.select(1)
    #expect(maker.selected == nil)
    maker.zoom(at: 0, to: 2)
    maker.drag(at: 0, by: 40, 0)
    #expect(maker.view(of: maker.chosen[0]).x < Collage.View.start.x)
  }

  @Test func aLineReturnsToItsPlaceAndIsHeldBeforeAPhotoGetsTooNarrow() throws {
    var maker = try make(4, 4)
    maker.setLayout(.grid1)
    let line = try #require(maker.lines.first)
    let before = maker.frames
    maker.move(line, to: 0.7)
    #expect(maker.design.cuts[line.id] == 0.7 && maker.frames != before)
    maker.move(line, to: 5)
    #expect(maker.design.cuts[line.id] == line.max)
    maker.move(line, to: line.start + 0.01)
    #expect(maker.frames == before)
  }

  @Test func movedLinesAreForgottenWithAnotherLayoutOrNumberOfPhotos() throws {
    var maker = try make(6, 4)
    maker.setLayout(.grid1)
    let line = try #require(maker.lines.first)
    maker.move(line, to: 0.7)
    let pulled = maker
    maker.select(0)
    maker.choose(.number(6))
    #expect(maker.design.cuts == [line.id: 0.7], "another photo in the same place leaves them")
    maker.choose(.number(5))
    #expect(maker.design.cuts.isEmpty && maker.chosen.count == 5)
    maker = pulled
    maker.setLayout(.grid2)
    #expect(maker.design.cuts.isEmpty)
  }

  @Test func aTitleThatIsMovedIsOnThePhotosAndCannotBeLost() throws {
    var maker = try make(3, 3)
    maker.design.title = "Oslo"
    #expect(maker.design.page.titleBox.height == 90 && maker.design.titlePlace == .below)
    maker.moveTitle(to: Collage.Point(x: 0.51, y: 3))
    #expect(maker.design.titlePlace == .free && maker.design.titleAt == Collage.Point(x: 0.5, y: 0.96))
    var untitled = maker
    untitled.design.title = " "
    #expect(maker.frames == untitled.frames, "a title on the photos takes no room from them")
  }

  @Test func aLookIsForAllPhotosOrForTheSelectedOne() throws {
    typealias Choice = CollageMaker.LookChoice
    var maker = try make(4, 3)
    #expect(maker.look == .none && maker.chosen.allSatisfy { maker.look(of: $0) == .none })
    maker.setLook(Choice(.noir))
    #expect(maker.chosen.allSatisfy { maker.look(of: $0) == Choice(.noir) })
    // One stays as it was taken, another gets its own, weaker.
    maker.select(0)
    maker.setLook(Choice(nil))
    maker.select(1)
    #expect(maker.look == Choice(.noir), "it has what all of them share")
    maker.setLook(Choice(.warm, strength: 40))
    let looks = maker.chosen.map(maker.look)
    #expect(looks == [Choice(nil), Choice(.warm, strength: 40), Choice(.noir)] && maker.look == looks[1])
    maker.deselect()
    #expect(maker.selected == nil && maker.look == Choice(.noir))
    // A photo that comes later gets the shared one, and each keeps its own in another frame.
    let second = maker.chosen[1], last = try #require(maker.photos.last).id
    maker.remove(at: 0)
    maker.choose(last)
    #expect(maker.look(of: second) == looks[1] && maker.look(of: last) == Choice(.noir))
    maker.setLook(Choice(.mono))
    #expect(maker.chosen.allSatisfy { maker.look(of: $0) == Choice(.mono) }, "for all of them means all")
  }

  @Test func worksWithPhotosWhoseSizeIsNotKnown() throws {
    let maker = try #require(CollageMaker([CreatePhoto(id: .number(1)), CreatePhoto(id: .number(2))]))
    #expect(maker.chosen == [.number(1), .number(2)])
  }

  @Test(arguments: [(24, 4, 4), (24, 99, Collage.maxPhotos), (24, 1, Collage.minPhotos), (3, 6, 3)])
  func startsWithAsManyAsAskedWithinTheLimits(available: Int, wanted: Int, count: Int) throws {
    #expect(try make(available, wanted).chosen.count == count)
  }

  @Test func isNoneOfOnePhotoOrOfTheSameOneTwice() {
    let one = CreatePhoto(id: .number(1))
    #expect(CollageMaker([one]) == nil && CollageMaker([one, one]) == nil)
  }

  @Test func whatIsNotThereChangesNothing() throws {
    var maker = try make(4, 3)
    let before = maker
    maker.choose(.number(99))
    maker.select(7)
    maker.remove(at: 7)
    maker.zoom(at: 7, to: 2)
    maker.drag(at: 7, by: 1, 1)
    #expect(maker == before)
  }
}
