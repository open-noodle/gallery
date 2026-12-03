import Foundation

/// The bar as the user arranges it in the settings: the places in it, Photos first and Search last, and those that could be.
/// A place chosen earlier that the server does not have now is not shown here, and is saved again, before Search.
public struct BarArrangement: Equatable, Sendable {
  /// What the bar shows, in its order.
  public private(set) var places: [ShellPlace]
  /// Chosen, and not offered now.
  private let kept: [ShellPlace]
  /// What may be put in the bar.
  public let offered: [ShellPlace]
  /// The bar of a wide window (a tablet's), arranged apart from a narrow one's.
  public let isWide: Bool
  /// The most places it has, Search with them.
  public let limit: Int

  public init(_ bar: ShellBar) {
    let all = bar.arrangement
    isWide = bar.isWide
    limit = bar.limit
    places = ShellBar.fitted(all.filter(bar.offers), bar.limit)
    kept = all.filter { !bar.offers($0) && !$0.isFixed }
    offered = ShellPlace.allCases.filter { !$0.isFixed && bar.offers($0) }
  }

  public var isFull: Bool { places.count >= limit }

  /// Offered, and not in the bar.
  public var others: [ShellPlace] { offered.filter { !places.contains($0) } }

  /// Its position among the places that can move: those between Photos and Search.
  public var movable: Range<Int> { 1..<max(1, places.count - 1) }

  /// Into the bar at `index` (clamped between Photos and Search), or before Search. False when the bar is full or it may not.
  @discardableResult
  public mutating func add(_ place: ShellPlace, at index: Int? = nil) -> Bool {
    guard !places.contains(place), offered.contains(place), !isFull else { return false }
    places.insert(place, at: clamp(index ?? places.count - 1))
    return true
  }

  /// Out of the bar. False for Photos and Search.
  @discardableResult
  public mutating func remove(_ place: ShellPlace) -> Bool {
    guard !place.isFixed, let at = places.firstIndex(of: place) else { return false }
    places.remove(at: at)
    return true
  }

  /// To `index` of the bar, as it is after the move. Photos and Search stay where they are.
  @discardableResult
  public mutating func move(_ place: ShellPlace, to index: Int) -> Bool {
    guard place != .photos, place != .search, let from = places.firstIndex(of: place) else { return false }
    places.remove(at: from)
    let to = clamp(index)
    places.insert(place, at: to)
    return to != from
  }

  /// One place earlier (-1) or later (+1), for VoiceOver.
  @discardableResult
  public mutating func shift(_ place: ShellPlace, by step: Int) -> Bool {
    guard let from = places.firstIndex(of: place), movable.contains(from), movable.contains(from + step) else { return false }
    return move(place, to: from + step)
  }

  /// As a list's `onMove` gives it, over the places that can move.
  public mutating func move(fromOffsets source: IndexSet, toOffset destination: Int) {
    guard places.count >= 2 else { return }
    var middle = Array(places.dropFirst().dropLast())
    middle.move(fromOffsets: source, toOffset: destination)
    places = [places[0]] + middle + [places[places.count - 1]]
  }

  /// What is saved: the bar, with the places kept for when the server has them again before Search.
  public var chosen: [ShellPlace] { places.filter { $0 != .search } + kept + [.search] }

  /// Where a place may go in: after Photos, before Search.
  private func clamp(_ index: Int) -> Int { max(min(index, places.count - 1), 1) }
}
