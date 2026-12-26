import CoreAPI
import CoreGraphics
import CoreModel
import Foundation

// How a memory's photos share pages. The web and Android have the same rules and run the same cases:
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

  fileprivate var canShare: Bool { !isVideo && ratio >= 1 / 2.4 && ratio <= 2.4 }

  /// Of the same moment.
  fileprivate func isAlike(_ other: CollagePhoto) -> Bool { abs(other.at - at) <= 20_000 && (ratio >= 1) == (other.ratio >= 1) }
}

struct CollagePage: Equatable {
  enum Kind: String { case single, collage, pile }

  let kind: Kind, start: Int, count: Int
  var photos: Range<Int> { start..<start + count }

  /// Every photo is on exactly one page, in its order. The first is alone: it is the one the card shows.
  static func pages(_ photos: [CollagePhoto]) -> [CollagePage] {
    var pages: [CollagePage] = [], index = 0, turn = 0
    /// How many photos of one moment begin here.
    func alike(_ start: Int) -> Int {
      var count = 1
      while count < 4, start + count < photos.count, photos[start + count].canShare, photos[start + count - 1].isAlike(photos[start + count]) { count += 1 }
      return count
    }
    while index < photos.count {
      var count = 1, kind = Kind.single
      if index > 0, photos[index].canShare {
        let pile = alike(index)
        if pile > 1 {
          (kind, count) = (.pile, pile)
        } else {
          let wanted = [3, 2, 1][turn % 3]
          turn += 1
          while count < wanted, index + count < photos.count, photos[index + count].canShare, alike(index + count) == 1 { count += 1 }
          if count > 1 { kind = .collage }
        }
      }
      pages.append(CollagePage(kind: kind, start: index, count: count))
      index += count
    }
    return pages
  }

  /// The share of a photo's time it takes: those that are joined by another on their page are quick.
  func stay(_ photo: Int) -> Double { photo < start + count - 1 ? 0.5 : 1 }
}

/// A photo's place on its page, in shares of it, from where reading begins.
struct CollagePlace: Equatable {
  var x, y, width, height: Double
  /// In degrees.
  var turn = 0.0

  static let whole = CollagePlace(x: 0, y: 0, width: 1, height: 1)

  func frame(in size: CGSize, isRightToLeft: Bool) -> CGRect {
    CGRect(x: (isRightToLeft ? 1 - x - width : x) * size.width, y: y * size.height, width: width * size.width, height: height * size.height)
  }

  private static let layouts: [Int: [[CollagePlace]]] = {
    let big = 0.56, rest = 1 - big, third = 1.0 / 3
    func at(_ x: Double, _ y: Double, _ width: Double, _ height: Double) -> CollagePlace { CollagePlace(x: x, y: y, width: width, height: height) }
    return [
      2: [[at(0, 0, 1, 0.5), at(0, 0.5, 1, 0.5)], [at(0, 0, 0.5, 1), at(0.5, 0, 0.5, 1)]],
      3: [
        [at(0, 0, 1, big), at(0, big, 0.5, rest), at(0.5, big, 0.5, rest)],
        [at(0, 0, 0.5, rest), at(0.5, 0, 0.5, rest), at(0, rest, 1, big)],
        [at(0, 0, big, 1), at(big, 0, rest, 0.5), at(big, 0.5, rest, 0.5)],
        [at(0, 0, 1, third), at(0, third, 1, third), at(0, 2 * third, 1, third)],
        [at(0, 0, third, 1), at(third, 0, third, 1), at(2 * third, 0, third, 1)],
      ],
    ]
  }()

  /// Where the photos of a page go on a page of this shape (width by height): the layout that cuts the least off the photo it cuts the most.
  static func places(_ kind: CollagePage.Kind, _ photos: [CollagePhoto], shape: Double) -> [CollagePlace] {
    let ratios = photos.map { $0.ratio > 0 ? $0.ratio : shape }
    if kind == .pile {
      let share = 0.72, middle = Double(ratios.count - 1) / 2, turns = [-5.0, 4, -2, 6]
      return ratios.enumerated().map { k, ratio in
        let width = min(share, share * ratio / shape), height = min(share, share * shape / ratio)
        return CollagePlace(
          x: (1 - width) / 2 + (k % 2 == 0 ? -0.03 : 0.03), y: (1 - height) / 2 + (Double(k) - middle) * 0.07, width: width, height: height, turn: turns[k % 4])
      }
    }
    func kept(_ places: [CollagePlace]) -> Double {
      zip(places, ratios).map { place, ratio in
        let cell = place.width / place.height * shape
        return min(cell / ratio, ratio / cell)
      }.min() ?? 0
    }
    var best = [whole], most = 0.0
    // A little better is not better, so rounding does not decide.
    for places in layouts[photos.count] ?? [] where kept(places) > most + 0.001 { (best, most) = (places, kept(places)) }
    return best
  }
}
