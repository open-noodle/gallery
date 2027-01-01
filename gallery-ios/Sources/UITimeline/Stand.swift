import CoreModel

/// Where the user is in a list, for another list of the same photos, or some of them, to open there.
public struct Stand: Hashable, Sendable {
  public let key: RowKey
  /// How far the photo's top is below the top of the view.
  public let y: Double
  public let day: Int
  /// The other photos of its day, the closest first.
  let near: [RowKey]

  /// Enough of a day to find a photo close by.
  static let most = 400

  init?(_ index: TimelineIndex, _ place: GridPlace) {
    guard let i = index.find(place.key) else { return nil }
    key = place.key
    y = place.y
    day = index.day(i)
    var near: [RowKey] = []
    var before = i - 1, after = i + 1
    func isSameDay(_ k: Int) -> Bool { k >= 0 && k < index.size && index.day(k) == index.day(i) }
    while near.count < Self.most, isSameDay(before) || isSameDay(after) {
      if isSameDay(after) { near.append(index.key(after)) }
      if isSameDay(before) { near.append(index.key(before)) }
      after += 1
      before -= 1
    }
    self.near = near
  }

  /// It is still where `other` was, but for rounding.
  public func isAt(_ other: Stand?) -> Bool { key == other?.key && abs(y - (other?.y ?? y)) <= 3 }

  /// The photo itself, or the closest in time. Nil in an empty list.
  func position(in index: TimelineIndex) -> Int? {
    guard index.size > 0 else { return nil }
    if let i = index.find(key) ?? near.lazy.compactMap(index.find).first { return i }
    let sections = index.dayStarts.indices
    guard let s = sections.min(by: { abs(index.day(index.dayStarts[$0]) - day) < abs(index.day(index.dayStarts[$1]) - day) }) else { return nil }
    let start = index.dayStarts[s], end = s + 1 < sections.count ? index.dayStarts[s + 1] : index.size
    // Of another day, the photo at its end nearer to this one.
    let isNewestFirst = index.day(0) >= index.day(index.size - 1)
    return (index.day(start) > day) == isNewestFirst && index.day(start) != day ? end - 1 : start
  }
}
