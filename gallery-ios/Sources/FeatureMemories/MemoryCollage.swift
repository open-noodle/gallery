import CoreAPI
import CoreGraphics
import CoreModel
import Foundation
import UIMotion

// Which photos of a memory share a slide. The web and Android have the same rules and run the same cases:
// gallery-android/fixtures/memory_collage.

/// What the rules know of a photo.
struct CollagePhoto: Equatable {
  /// Width by height. 0 where it is not known.
  let ratio: Double
  let isVideo: Bool
  /// The wall clock where it was taken, in milliseconds.
  let at: Int64

  init(width: Int?, height: Int?, isVideo: Bool, at: Int64) {
    let width = Double(width ?? 0), height = Double(height ?? 0)
    ratio = width > 0 && height > 0 ? width / height : 0
    self.isVideo = isVideo
    self.at = at
  }

  init(_ photo: MemoryPhoto) {
    self.init(width: photo.facts.width, height: photo.facts.height, isVideo: photo.facts.kind == .video, at: photo.localDateTime ?? photo.facts.createdAt)
  }
}

/// A photo by its number, or parts beside or below each other.
private indirect enum CollageLayout: Sendable {
  case photo(Int)
  case across([CollageLayout])
  case down([CollageLayout])

  static let all: [Int: [CollageLayout]] = [
    2: [.down([.photo(0), .photo(1)]), .across([.photo(0), .photo(1)])],
    3: [
      .down([.photo(0), .across([.photo(1), .photo(2)])]),
      .down([.across([.photo(0), .photo(1)]), .photo(2)]),
      .across([.photo(0), .down([.photo(1), .photo(2)])]),
      .across([.down([.photo(0), .photo(1)]), .photo(2)]),
      .down([.photo(0), .photo(1), .photo(2)]),
      .across([.photo(0), .photo(1), .photo(2)]),
    ],
  ]

  /// How much of every photo a collage shows at least.
  private static let leastKept = 0.8

  /// The shape (width by height) in which it shows all of its photos.
  func shape(_ ratios: [Double]) -> Double {
    switch self {
    case let .photo(k): ratios[k]
    case let .across(parts): parts.reduce(0) { $0 + $1.shape(ratios) }
    case let .down(parts): 1 / parts.reduce(0) { $0 + 1 / $1.shape(ratios) }
    }
  }

  /// The one that cuts the least, and none if that is too much. Stretched to the slide, it cuts the same share off every photo.
  static func best(_ ratios: [Double], shape: Double) -> CollageLayout? {
    var best: CollageLayout?, most = leastKept
    for layout in all[ratios.count] ?? [] {
      let own = layout.shape(ratios), kept = min(own / shape, shape / own)
      // A little better is not better, so rounding does not decide.
      if kept > most + 0.001 { (best, most) = (layout, kept) }
    }
    return best
  }

  func put(_ ratios: [Double], in place: CollagePlace, _ places: inout [CollagePlace]) {
    var place = place
    let own = shape(ratios)
    switch self {
    case let .photo(k): places[k] = place
    case let .across(parts):
      for part in parts {
        let width = place.width * part.shape(ratios) / own
        part.put(ratios, in: CollagePlace(x: place.x, y: place.y, width: width, height: place.height), &places)
        place.x += width
      }
    case let .down(parts):
      for part in parts {
        let height = place.height * own / part.shape(ratios)
        part.put(ratios, in: CollagePlace(x: place.x, y: place.y, width: place.width, height: height), &places)
        place.y += height
      }
    }
  }
}

/// One slide: a photo, or two or three that are seen together.
struct CollagePage: Equatable {
  let start: Int, count: Int
  var photos: Range<Int> { start..<start + count }
  var isShared: Bool { count > 1 }

  /// So many photos come one at a time before the next collage, the one of the card among them.
  private static let aloneBetween = 3
  /// Photos taken this close to each other look alike, and are not put beside each other.
  private static let moment: Int64 = 20_000
  /// Wider or taller than this, a photo has a slide of its own.
  private static let widest = 2.4

  /// The slides of a memory on a screen of this shape (width by height). Every photo is on exactly one, in its order.
  static func pages(_ photos: [CollagePhoto], shape: Double) -> [CollagePage] {
    var pages: [CollagePage] = [], alone = 0, start = 0
    func fits(_ count: Int) -> Bool {
      guard start + count <= photos.count else { return false }
      let some = photos[start..<start + count]
      return some.allSatisfy { !$0.isVideo && $0.ratio >= 1 / widest && $0.ratio <= widest }
        && zip(some, some.dropFirst()).allSatisfy { abs($1.at - $0.at) > moment }
        && CollageLayout.best(some.map(\.ratio), shape: shape) != nil
    }
    while start < photos.count {
      let count = alone >= aloneBetween && shape > 0 ? [3, 2].first(where: fits) ?? 1 : 1
      pages.append(CollagePage(start: start, count: count))
      alone = count == 1 ? alone + 1 : 0
      start += count
    }
    return pages
  }
}

extension CGSize {
  /// Width by height.
  var shape: Double { width / max(1, height) }
}

/// A photo's place in the part of the slide that is shared, in shares of it, from where reading begins.
struct CollagePlace: Equatable {
  var x, y, width, height: Double

  static let whole = CollagePlace(x: 0, y: 0, width: 1, height: 1)

  static func places(_ photos: [CollagePhoto], shape: Double) -> [CollagePlace] {
    let ratios = photos.map(\.ratio)
    var places = [CollagePlace](repeating: .whole, count: photos.count)
    CollageLayout.best(ratios, shape: shape)?.put(ratios, in: .whole, &places)
    return places
  }

  /// With half a seam to each neighbour, and none at the edge of the slide.
  func frame(in size: CGSize, isRightToLeft: Bool) -> CGRect {
    let x = isRightToLeft ? 1 - x - width : x, half = MemoryShape.seam / 2
    let left = x * size.width + (x > 0.001 ? half : 0), top = y * size.height + (y > 0.001 ? half : 0)
    let right = (x + width) * size.width - (x + width < 0.999 ? half : 0), bottom = (y + height) * size.height - (y + height < 0.999 ? half : 0)
    return CGRect(x: left, y: top, width: max(0, right - left), height: max(0, bottom - top))
  }
}
