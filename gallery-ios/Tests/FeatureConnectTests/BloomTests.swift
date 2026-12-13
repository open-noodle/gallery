@testable import FeatureConnect
import Foundation
import SwiftUI
import Testing
import UIDesign
import UIMotion

/// The sign-in intro: the logo's shapes, and its clock.
@MainActor struct BloomTests {
  /// Each petal lies on the SVG's 35 × 35 grid, in its own part of it, and the five together fill the mark's box.
  @Test func thePetalsAreTheMarksOnItsGrid() throws {
    var all = CGRect.null
    let quarters: [(CGFloat, CGFloat)] = [(17.5, 27), (8, 18), (14, 7), (27, 9), (27, 23)]
    for i in 0..<GalleryMarkPetal.count {
      let box = GalleryMarkPetal.outline(i).cgPath.boundingBoxOfPath
      #expect(!box.isEmpty)
      #expect(box.minX >= -0.01 && box.minY >= -0.01 && box.maxX <= 35.01 && box.maxY <= 35.01, "petal \(i): \(box)")
      #expect(box.contains(CGPoint(x: quarters[i].0, y: quarters[i].1)), "petal \(i) is not where the mark has it: \(box)")
      all = all.union(box)
    }
    #expect(all.minX < 1 && all.minY < 1 && all.maxX > 34 && all.maxY > 34)
    #expect(GalleryMarkPetal.outline(GalleryMarkPetal.count).isEmpty)
    // Fitted into a rectangle, the grid becomes its centred square.
    let placed = GalleryMarkPetal(0).path(in: CGRect(x: 0, y: 0, width: 140, height: 70)).cgPath.boundingBoxOfPath
    let alone = GalleryMarkPetal.outline(0).cgPath.boundingBoxOfPath
    #expect(abs(placed.minX - (35 + alone.minX * 2)) < 0.01 && abs(placed.maxY - alone.maxY * 2) < 0.01)
  }

  /// The prototype's timeline: petals locked by 1.65 s and later, the rise over at 3.5 s, the name after; the form at once.
  @Test func theClockIsThePrototypes() {
    #expect(BloomMotion.petal(0, at: 0.15) == 0 && BloomMotion.petal(4, at: 0.15 + 0.36 + 1.5) == 1)
    #expect(BloomMotion.turn(at: 2.25) == 1 && BloomMotion.rising(at: 2.3) == 0 && BloomMotion.rising(at: 3.5) == 1)
    #expect(BloomMotion.form(0, at: 0.15) == 0 && BloomMotion.form(2, at: 0.15 + 0.22 + 0.9) == 1)
    // Fourteen letters at 55 ms, all in by 2.9 + 13 × 0.055 + 1 s.
    #expect(BloomMotion.letter(13, of: 14, at: 2.9 + 13 * 0.055) == 0 && BloomMotion.letter(13, of: 14, at: 2.9 + 13 * 0.055 + 1) == 1)
    #expect(abs(BloomMotion.spin(at: 3.6 + 15, reduced: false) - 90) < 1e-9 && BloomMotion.spin(at: 100, reduced: true) == 0)
    #expect(BloomMotion.ring(at: 1.39) == nil && BloomMotion.ring(at: 3.01) == nil)
    // Up to 55% at 40% of its (eased) time, then out.
    let ring = stride(from: 1.41, to: 3, by: 0.01).compactMap { BloomMotion.ring(at: $0)?.opacity }
    #expect(abs((ring.max() ?? 0) - 0.55) < 0.02 && (ring.last ?? 1) < 0.05)
    // The drift starts at 4.1 s.
    // The light rests where the prototype has it, and drifts only without reduced motion.
    let rest = BloomMotion.light(1, at: 4.7, ambient: 4.1, reduced: false)
    #expect(abs(rest.x - cos(2 * .pi / 5) * 150) < 1e-6 && abs(rest.y - sin(2 * .pi / 5) * 230) < 1e-6)
    let later = BloomMotion.light(1, at: 4.7, ambient: 12, reduced: false)
    #expect(later.x != rest.x && BloomMotion.light(1, at: 4.7, ambient: 12, reduced: true).x == rest.x)
    #expect(BloomMotion.sheen(at: 3.5) == nil && BloomMotion.sheen(at: 3.6) == -1.2 && BloomMotion.sheen(at: 3.6 + 2) == nil)
  }

  /// Once while the screen is up: coming back to it does not start it again. Reduced motion has it over at once; a session that
  /// ended starts with the logo in place.
  @Test func theIntroPlaysOnce() {
    let now = Date(timeIntervalSinceReferenceDate: 1000)
    let intro = Intro()
    intro.begin(expired: false, still: false, now: now)
    #expect(intro.at(now) == 0 && !intro.isOver)
    intro.begin(expired: false, still: false, now: now.addingTimeInterval(3))
    #expect(abs(intro.at(now.addingTimeInterval(3)) - 3) < 1e-6)
    intro.finish(now: now.addingTimeInterval(1))
    #expect(intro.isOver && intro.at(now.addingTimeInterval(1)) == BloomMotion.end)

    let still = Intro()
    still.begin(expired: false, still: true, now: now)
    #expect(still.isOver && still.at(now) == BloomMotion.end)

    let again = Intro()
    again.begin(expired: true, still: false, now: now)
    #expect(abs(again.at(now) - BloomMotion.shortAt) < 1e-6 && again.logoAt(now) == BloomMotion.end && !again.isOver)
  }
}
