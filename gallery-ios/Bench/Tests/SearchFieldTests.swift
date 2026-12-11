@testable import FeatureSearch
import UIKit
import XCTest

/// The search field's magnifying glass (B16, U14): the system's field drops its own at accessibility text sizes, so the field
/// draws one beside it, which stays at every text size and stands at the leading edge, mirrored, when the language reads from
/// right to left.
@MainActor final class SearchFieldTests: XCTestCase {
  private var window: UIWindow!

  override func setUp() async throws {
    let scene = try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
    window = UIWindow(windowScene: scene)
    window.frame = CGRect(x: 0, y: 0, width: 402, height: 200)
    window.isHidden = false
  }

  override func tearDown() async throws {
    window.isHidden = true
    window = nil
  }

  /// A field as the search layer lays it out, at `size`, reading in `direction`, with a token or without.
  private func field(_ size: UIContentSizeCategory, _ direction: UITraitEnvironmentLayoutDirection = .leftToRight, token: Bool) -> SearchFieldBox {
    let host = UIViewController()
    host.traitOverrides.preferredContentSizeCategory = size
    host.traitOverrides.layoutDirection = direction
    window.rootViewController = host
    let box = SearchFieldBox(frame: CGRect(x: 10, y: 20, width: 330, height: 48))
    box.semanticContentAttribute = direction == .rightToLeft ? .forceRightToLeft : .forceLeftToRight
    for view in box.subviews { view.semanticContentAttribute = box.semanticContentAttribute }
    box.field.font = .preferredFont(forTextStyle: .body)
    box.field.adjustsFontForContentSizeCategory = true
    box.setPlaceholder("Search in Library")
    if token { box.field.tokens = [UISearchToken(icon: UIImage(systemName: "person.crop.circle"), text: "Anna")] }
    host.view.addSubview(box)
    box.setNeedsLayout()
    box.layoutIfNeeded()
    return box
  }

  /// A magnifying glass is there and drawn, at the leading edge, with no other in the field: at the default size and at every
  /// accessibility size, with a token or without.
  func testTheGlassStaysAtEverySize() {
    let sizes: [UIContentSizeCategory] = [
      .large, .accessibilityMedium, .accessibilityLarge, .accessibilityExtraLarge, .accessibilityExtraExtraLarge, .accessibilityExtraExtraExtraLarge,
    ]
    var widths: [CGFloat] = []
    for size in sizes {
      for token in [false, true] {
        let box = field(size, token: token)
        let glass = box.glass.convert(box.glass.bounds, to: box), text = box.field.convert(box.field.bounds, to: box)
        XCTAssertTrue(box.glass.window != nil && !box.glass.isHidden && box.glass.alpha > 0.5, "\(size) \(token): the glass is shown")
        XCTAssertGreaterThan(glass.width, 10, "\(size) \(token): the glass has a size")
        XCTAssertTrue(box.bounds.contains(glass), "\(size) \(token): within the field")
        XCTAssertLessThanOrEqual(box.glass.intrinsicContentSize.height, box.bounds.height - 8, "\(size) \(token): drawn within the field's height")
        XCTAssertLessThanOrEqual(glass.maxX, text.minX + 0.5, "\(size) \(token): before the text")
        XCTAssertNil(box.field.leftView, "\(size) \(token): the system's own glass is not drawn as well")
        XCTAssertLessThanOrEqual(box.field.placeholderRect(forBounds: box.field.bounds).minX, 4, "\(size) \(token): no room left for a glass")
        if !token { widths.append(glass.width) }
      }
    }
    XCTAssertGreaterThan(widths.last ?? 0, widths.first ?? 0, "the glass grows with the text")
  }

  /// Right to left: the glass stands at the right, before the text, and is mirrored (U14).
  func testRightToLeftMirrorsTheGlass() {
    let box = field(.large, .rightToLeft, token: true)
    let glass = box.glass.convert(box.glass.bounds, to: box), text = box.field.convert(box.field.bounds, to: box)
    XCTAssertGreaterThanOrEqual(glass.minX, text.maxX - 0.5, "the glass at the right of the text")
    XCTAssertEqual(box.glass.image?.flipsForRightToLeftLayoutDirection, true, "the glass is mirrored")
    XCTAssertEqual(box.glass.effectiveUserInterfaceLayoutDirection, .rightToLeft)
  }

  /// The placeholder is in the glass's ink, not the system's grey (U9).
  func testThePlaceholderTakesTheInk() {
    let box = field(.large, token: false)
    let ink = box.field.attributedPlaceholder?.attribute(.foregroundColor, at: 0, effectiveRange: nil) as? UIColor
    XCTAssertEqual(ink, SearchFieldBox.ink)
    XCTAssertEqual(box.field.placeholder, "Search in Library")
  }
}
