import CoreGraphics
import CoreModel
import Foundation
import Testing
@testable import FeatureCleanup

/// The deck's rules (`cleanup_deck_test.dart`): what a release decides, the stamp, and that a throw never waits for or
/// uncovers a blank picture (39.8).
@MainActor struct DeckTests {
  let card = CGSize(width: 400, height: 600)

  @Test func farEnoughDecidesAndAShortDragSpringsBack() {
    #expect(DeckRules.decide(CGSize(width: 113, height: 0), velocity: .zero, card: card) == .forward)
    #expect(DeckRules.decide(CGSize(width: -113, height: 0), velocity: .zero, card: card) == .back)
    #expect(DeckRules.decide(CGSize(width: 111, height: 0), velocity: .zero, card: card) == nil)
    #expect(DeckRules.decide(CGSize(width: 40, height: 0), velocity: .zero, card: card) == nil)
    #expect(DeckRules.decide(CGSize(width: 0, height: -97), velocity: .zero, card: card) == .up)
    #expect(DeckRules.decide(CGSize(width: 0, height: -95), velocity: .zero, card: card) == nil)
  }

  @Test func aShortFastFlickDecidesOnSpeedAlone() {
    #expect(DeckRules.decide(CGSize(width: 60, height: 0), velocity: CGSize(width: 2500, height: 0), card: card) == .forward)
    #expect(DeckRules.decide(CGSize(width: -60, height: 0), velocity: CGSize(width: -801, height: 0), card: card) == .back)
    #expect(DeckRules.decide(CGSize(width: 60, height: 0), velocity: CGSize(width: 799, height: 0), card: card) == nil)
    #expect(DeckRules.decide(CGSize(width: 0, height: -20), velocity: CGSize(width: 0, height: -900), card: card) == .up)
  }

  @Test func downNeverDecides() {
    #expect(DeckRules.decide(CGSize(width: 0, height: 500), velocity: CGSize(width: 0, height: 3000), card: card) == nil)
    #expect(DeckRules.decide(CGSize(width: 10, height: 300), velocity: .zero, card: card) == nil)
  }

  /// The way that leads decides: mostly up is a favorite even past the sideways line.
  @Test func theLeadingWayDecides() {
    #expect(DeckRules.decide(CGSize(width: 120, height: -200), velocity: .zero, card: card) == .up)
    #expect(DeckRules.decide(CGSize(width: 200, height: -120), velocity: .zero, card: card) == .forward)
  }

  @Test func rightToLeftMirrors() {
    #expect(DeckRules.decide(CGSize(width: -150, height: 0), velocity: .zero, card: card, rightToLeft: true) == .forward)
    #expect(DeckRules.decide(CGSize(width: 150, height: 0), velocity: .zero, card: card, rightToLeft: true) == .back)
    #expect(DeckRules.stamp(CGSize(width: -56, height: 0), card: card, rightToLeft: true)?.0 == .forward)
  }

  @Test func theStampShowsUpToTheThreshold() {
    #expect(DeckRules.stamp(.zero, card: card) == nil)
    let half = DeckRules.stamp(CGSize(width: 56, height: 0), card: card)
    #expect(half?.0 == .forward && abs((half?.1 ?? 0) - 0.5) < 0.01)
    #expect(DeckRules.stamp(CGSize(width: -300, height: 0), card: card)?.1 == 1)
    #expect(DeckRules.stamp(CGSize(width: 0, height: -48), card: card)?.0 == .up)
  }

  @Test func throwsAreMarks() {
    for mark in CleanupMark.allCases { #expect(DeckRules.mark(DeckRules.direction(mark)) == mark) }
    #expect(DeckRules.mark(.forward) == .keep && DeckRules.mark(.back) == .trash && DeckRules.mark(.up) == .favorite)
  }

  @Test func theWindowIsTheTopAndThreeAheadAndHashesOfTen() {
    let ids = (0..<20).map { "p\($0)" }
    let window = DeckRules.window(ids)
    #expect(window.previews == ["p0", "p1", "p2", "p3"])
    #expect(window.hashes.count == 11 && window.hashes.last == "p10")
    #expect(DeckRules.window([]).previews.isEmpty)
  }

  // MARK: 39.8

  @Test func theNextThreePreviewsAreAskedBeforeTheyAreOnTop() async {
    let loads = Pictures()
    let pictures = CleanupPictures { await loads.load($0, $1) }
    let deck = (0..<6).map { photo("p\($0)") }
    pictures.prepare(deck)
    await settle()
    #expect(Set(loads.asked.withLock { $0 }) == ["p0", "p1", "p2", "p3"])
    // One thrown: the fourth after it is asked, the first is not asked again.
    pictures.prepare(Array(deck.dropFirst()))
    await settle()
    #expect(loads.asked.withLock { $0 }.sorted() == ["p0", "p1", "p2", "p3", "p4"])
    loads.releaseAll()
  }

  /// Until its preview is decoded a card shows its placeholder; a failed decode shows what there is, and nothing waits.
  @Test func aCardShowsItsPreviewOnlyOnceDecoded() async {
    let loads = Pictures()
    let pictures = CleanupPictures { await loads.load($0, $1) }
    pictures.prepare([photo("a"), photo("b")])
    await settle()
    #expect(pictures.face("a") == .placeholder && pictures.face("b") == .placeholder)
    loads.release("a", CGImage.dot)
    loads.release("b", nil)
    await settle()
    #expect(pictures.face("a") == .preview && pictures.previews["a"] != nil)
    #expect(pictures.face("b") == .preview && pictures.previews["b"] == nil)
  }

  /// Marking never waits for a picture: the session moves on with every preview still on its way.
  @Test func aThrowNeverWaitsForADecode() async {
    let h = Harness()
    h.day()
    let model = h.feature.session(.rewind(monthDay: 815))!
    await model.load()
    let top = model.top!.id
    model.mark(top, .keep)
    #expect(model.top?.id != top && model.pending == 1)
  }
}

extension CGImage {
  static let dot: CGImage? = {
    let context = CGContext(
      data: nil, width: 1, height: 1, bitsPerComponent: 8, bytesPerRow: 4, space: CGColorSpaceCreateDeviceRGB(),
      bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)
    return context?.makeImage()
  }()
}
