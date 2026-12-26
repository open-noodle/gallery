import Foundation
import Testing
@testable import CoreModel

@MainActor struct StickersTests {
  @Test func everyPartHasEmojiAndEachIsOne() {
    for group in EmojiGroup.allCases {
      let all = Emoji.all(group)
      #expect(all.count > 60, "\(group)")
      #expect(all.allSatisfy { Emoji.isOne($0.emoji) && !$0.name.isEmpty && !$0.emoji.contains("+") })
    }
    let all = EmojiGroup.allCases.flatMap(Emoji.all)
    #expect(all.count > 1800 && Set(all.map(\.emoji)).count == all.count)
    #expect(all.contains { $0.isRecent } && all.contains { $0.emoji == "*\u{FE0F}\u{20E3}" && !$0.isRecent })
  }

  @Test func theyAreFoundByEveryWordOrByThemselves() {
    let dog = Emoji("🐶", name: "dog face")
    #expect(dog.matches("dog") && dog.matches(" Face DOG ") && dog.matches("🐶"))
    #expect(!dog.matches("dog cat"))
  }

  @Test func whoCanHaveATone() {
    for emoji in EmojiGroup.allCases.flatMap(Emoji.all) {
      let toned = emoji.with(tone: 3)
      #expect(emoji.hasTone == (toned != emoji.emoji), "\(emoji.emoji)")
      #expect(Emoji.isOne(toned), "\(emoji.emoji) \(toned)")
      #expect(emoji.with(tone: 9) == emoji.emoji)
    }
  }

  @Test func theLastOnesComeFirst() {
    var memory = StickerMemory()
    for scalar in 0x1F600...0x1F613 { memory.used(String(Unicode.Scalar(UInt32(scalar))!)) }
    #expect(memory.recent.count == 16 && memory.recent.first == "\u{1F613}")
    memory.used("\u{1F610}")
    #expect(memory.recent.count == 16 && memory.recent.prefix(2) == ["\u{1F610}", "\u{1F613}"])
  }

  private static let canvas = MarkupCanvas(MarkupView(width: 400, height: 300)) { _, _, size in size * 2 }

  @Test func aStickerComesInTheMiddleAndLarge() throws {
    var draft = MarkupDraft()
    draft.isPickingSticker = true
    draft.add(sticker: "🐶", in: MarkupBox(x: 0, y: 0, width: 400, height: 300), Self.canvas)
    let mark = try #require(draft.selected)
    #expect(!draft.isPickingSticker && mark.isSticker && mark.kind == .text)
    let box = Self.canvas.box(mark)
    #expect(abs(box.width - 84) < 1 && abs(box.height - 84) < 1, "\(box)")
    #expect(abs(box.x + box.width / 2 - 200) < 0.1 && abs(box.y + box.height / 2 - 150) < 0.1)
  }

  /// Pulling at the corner makes a sticker or words larger around their middle, in one step.
  @Test func theCornerMakesItLarger() throws {
    var draft = MarkupDraft()
    draft.add(sticker: "🐶", in: MarkupBox(x: 0, y: 0, width: 400, height: 300), Self.canvas)
    let before = try #require(draft.selected), corner = try #require(draft.handles(Self.canvas).first)
    #expect(corner.index == 1)
    let middle = MarkupPoint(200, 150)
    draft.press(corner.place, slack: 16, reach: 22, Self.canvas)
    for part in [1.2, 1.6, 2] {
      draft.drag(
        MarkupPoint(middle.x + (corner.place.x - middle.x) * part, middle.y + (corner.place.y - middle.y) * part), slack: 16, Self.canvas)
    }
    draft.release()
    let after = try #require(draft.selected)
    #expect(abs(after.width / before.width - 2) < 0.03 && after.points == before.points, "\(before.width) \(after.width)")
    draft.undo()
    #expect(draft.marks == [before])
    draft.redo()
    let same = try #require(draft.marks.first)
    // Never so small that it cannot be found again, nor larger than the server takes.
    draft.press(middle, slack: 16, reach: 1, Self.canvas)
    draft.release()
    let pull = try #require(draft.handles(Self.canvas).first).place
    draft.press(pull, slack: 16, reach: 22, Self.canvas)
    draft.drag(MarkupPoint(middle.x + 0.1, middle.y + 0.1), slack: 16, Self.canvas)
    #expect(try #require(draft.selected).width == MarkupMark.textSizes.lowerBound)
    draft.drag(MarkupPoint(9000, 9000), slack: 16, Self.canvas)
    #expect(try #require(draft.selected).width == MarkupMark.textSizes.upperBound)
    draft.cancel()
    #expect(draft.marks == [same])
  }
}
