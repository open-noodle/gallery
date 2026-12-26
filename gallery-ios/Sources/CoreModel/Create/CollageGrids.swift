/// How a page is cut for the three grids, by number of photos: x, y, width and height in parts of the page.
enum CollageGrids {
  private static let third = 1.0 / 3

  static func parts(_ count: Int, _ index: Int) -> [[Double]] {
    switch count {
    case 2: two[index]
    case 3: three[index]
    case 4: four[index]
    case 5: five[index]
    case 6: six[index]
    default: []
    }
  }

  private static let two: [[[Double]]] = [
    [
      [0, 0, 0.5, 1], [0.5, 0, 0.5, 1],
    ],
    [
      [0, 0, 1, 0.5], [0, 0.5, 1, 0.5],
    ],
    [
      [0, 0, 1, 0.66], [0, 0.66, 1, 0.34],
    ],
  ]

  private static let three: [[[Double]]] = [
    [
      [0, 0, 1, 0.6], [0, 0.6, 0.5, 0.4], [0.5, 0.6, 0.5, 0.4],
    ],
    [
      [0, 0, 0.62, 1], [0.62, 0, 0.38, 0.5], [0.62, 0.5, 0.38, 0.5],
    ],
    [
      [0, 0, 1, third], [0, third, 1, third], [0, 2 * third, 1, third],
    ],
  ]

  private static let four: [[[Double]]] = [
    [
      [0, 0, 0.5, 0.5], [0.5, 0, 0.5, 0.5], [0, 0.5, 0.5, 0.5], [0.5, 0.5, 0.5, 0.5],
    ],
    [
      [0, 0, 1, 0.56], [0, 0.56, third, 0.44], [third, 0.56, third, 0.44], [2 * third, 0.56, third, 0.44],
    ],
    [
      [0, 0, 0.6, 0.6], [0.6, 0, 0.4, 0.4], [0.6, 0.4, 0.4, 0.6], [0, 0.6, 0.6, 0.4],
    ],
  ]

  private static let five: [[[Double]]] = [
    [
      [0, 0, 0.5, 0.55], [0.5, 0, 0.5, 0.55], [0, 0.55, third, 0.45], [third, 0.55, third, 0.45],
      [2 * third, 0.55, third, 0.45],
    ],
    [
      [0, 0, 0.64, 0.5], [0, 0.5, 0.64, 0.5], [0.64, 0, 0.36, third], [0.64, third, 0.36, third],
      [0.64, 2 * third, 0.36, third],
    ],
    [
      [0, 0, 1, 0.4], [0, 0.4, 0.5, 0.3], [0.5, 0.4, 0.5, 0.3], [0, 0.7, 0.5, 0.3], [0.5, 0.7, 0.5, 0.3],
    ],
  ]

  private static let six: [[[Double]]] = [
    [
      [0, 0, 0.5, third], [0.5, 0, 0.5, third], [0, third, 0.5, third], [0.5, third, 0.5, third],
      [0, 2 * third, 0.5, third], [0.5, 2 * third, 0.5, third],
    ],
    [
      [0, 0, 2 * third, 2 * third], [2 * third, 0, third, third], [2 * third, third, third, third],
      [0, 2 * third, third, third], [third, 2 * third, third, third], [2 * third, 2 * third, third, third],
    ],
    [
      [0, 0, third, 0.42], [third, 0, third, 0.58], [2 * third, 0, third, 0.42], [0, 0.42, third, 0.58],
      [third, 0.58, third, 0.42], [2 * third, 0.42, third, 0.58],
    ],
  ]
}
