#if canImport(UIKit)
import SwiftUI
import UIKit

/// The timeline's scrubbers drawn over what a page lays on top of its photos: a space's cover and albums, an album's cover.
/// Under them the scrubber was hidden where it now starts, as high as in Photos (owner's request 2026-12-05). A page with
/// such things puts this above them; the grid's scrubber moves here, and Months and Years draw theirs here too.
public struct TimelineScrubbers: View {
  let s: TimelineModel

  public init(_ s: TimelineModel) {
    s.scrubbersAbove = true
    self.s = s
  }

  public var body: some View {
    ZStack {
      GridScrubberHost(s: s)
      if s.mode != .all, s.cardsChanged >= 0, let owner = s.cards as? CardOwner {
        CardScrubber(owner: owner).id(ObjectIdentifier(owner))
      }
    }
    .ignoresSafeArea()
  }
}

private struct GridScrubberHost: UIViewRepresentable {
  let s: TimelineModel

  func makeUIView(context: Context) -> ScrubberHostView {
    let v = ScrubberHostView()
    s.scrubberHost = v
    if let g = s.view { v.take(g.scrubber) }
    return v
  }

  func updateUIView(_ v: ScrubberHostView, context: Context) {
    if let g = s.view { v.take(g.scrubber) }
    // Months and Years have their own; the grid's went with the grid when it faded.
    v.isHidden = s.mode != .all
  }
}

/// Holds the grid's scrubber over the page. Only the handle takes touches; everything else belongs to what is underneath.
final class ScrubberHostView: UIView {
  private weak var held: Scrubber?

  func take(_ scrubber: Scrubber) {
    guard scrubber.superview !== self else { return }
    held = scrubber
    addSubview(scrubber)
    setNeedsLayout()
  }

  override func layoutSubviews() {
    super.layoutSubviews()
    if let h = held, h.superview === self, h.frame != bounds {
      h.frame = bounds
      h.reset()
    }
  }

  override func point(inside p: CGPoint, with e: UIEvent?) -> Bool {
    guard !isHidden, let h = held, h.superview === self else { return false }
    return h.point(inside: convert(p, to: h), with: e)
  }
}
#endif
