import UIMotion

/// The time on screen: a line, what stands under it, and which way it rolls.
public struct TimeRange: Hashable, Sendable {
  public let main: String, under: String
  /// Both as one line, in the language's order, where they stand together: "Jan 12, 2024 – Jan 21, 2026", never the line
  /// and the years one after the other.
  public let whole: String
  /// The newest day on screen.
  public let day: Int
  public init(main: String, under: String, whole: String? = nil, day: Int) {
    self.main = main
    self.under = under
    self.whole = whole ?? [main, under].filter { !$0.isEmpty }.joined(separator: " ")
    self.day = day
  }
}

/// Decides when the title rolls to the time on screen: once it has held still for a moment, never twice within a second,
/// and in a long scroll now and then. The clock is handed in, so it is tested without waiting.
final class TitleRoller {
  private let now: () -> Double
  private let after: (Double, @escaping () -> Void) -> Void
  private let show: (TimeRange?) -> Void
  private let read: () -> TimeRange?
  private(set) var shown: TimeRange?
  private var at = -1e9
  private var turn = 0
  private var seen: String?

  init(
    now: @escaping () -> Double, after: @escaping (Double, @escaping () -> Void) -> Void, read: @escaping () -> TimeRange?,
    show: @escaping (TimeRange?) -> Void
  ) {
    self.now = now
    self.after = after
    self.read = read
    self.show = show
  }

  func update(force: Bool) {
    let r = read()
    let text = r.map { $0.main + $0.under }
    if !force && text == seen { return } // the same as a moment ago: whatever is due stays due
    seen = text
    turn += 1
    if r?.main == shown?.main && r?.under == shown?.under { return }
    if force || shown == nil || r == nil || now() - at > GridTimes.titleLong { return set(r) }
    let mine = turn
    after(max(GridTimes.titleRest, GridTimes.titleApart - (now() - at))) { [weak self] in
      guard let self, turn == mine else { return }
      set(read())
    }
  }

  private func set(_ r: TimeRange?) {
    at = now()
    shown = r
    show(r)
  }
}

/// At most eight titles a second, or a scrub stacks up dozens of running title animations.
final class MonthRoller {
  private let now: () -> Double
  private let after: (Double, @escaping () -> Void) -> Void
  private let show: (Int) -> Void
  private let read: () -> Int
  private(set) var shown = -1
  private var at = -1e9

  init(
    now: @escaping () -> Double, after: @escaping (Double, @escaping () -> Void) -> Void, read: @escaping () -> Int,
    show: @escaping (Int) -> Void
  ) {
    self.now = now
    self.after = after
    self.read = read
    self.show = show
  }

  func update(force: Bool) {
    let m = read()
    if m == shown { return }
    if m >= 0 && !force && now() - at < GridTimes.monthEvery {
      after(GridTimes.monthEvery + 0.01) { [weak self] in self?.update(force: false) }
      return
    }
    at = now()
    shown = m
    show(m)
  }
}
