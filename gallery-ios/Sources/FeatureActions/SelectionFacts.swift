import CoreAPI
import CoreModel
import Foundation
import Observation

/// What is known of the selected photos. They are read as they are selected, so an action at the tap has them; a selection of a
/// whole library is read in the background, and an action waits for what is missing.
@MainActor @Observable public final class SelectionFacts {
  /// What the selection offers now. Of the last one that was read whole.
  public private(set) var offer = SelectionOffer()
  public private(set) var isRead = true
  @ObservationIgnored private let library: any SelectionLibrary
  /// What it offers is worked out away from the screen, from what holds now.
  @ObservationIgnored public var offers: @MainActor () -> @Sendable ([ViewerRow]) -> SelectionOffer = { { _ in SelectionOffer() } }
  /// Until the first photo was read.
  @ObservationIgnored public var initial: @MainActor () -> SelectionOffer = { SelectionOffer() }
  @ObservationIgnored private var rows: [RowKey: ViewerRow] = [:]
  @ObservationIgnored private var keys: Set<RowKey> = []
  @ObservationIgnored private var task: Task<Void, Never>?
  @ObservationIgnored private var watch: Task<Void, Never>?
  @ObservationIgnored private var turn = 0

  public init(_ library: any SelectionLibrary) { self.library = library }

  isolated deinit {
    task?.cancel()
    watch?.cancel()
  }

  public func select(_ keys: Set<RowKey>) {
    if keys == self.keys { return }
    if self.keys.isEmpty { offer = initial() }
    self.keys = keys
    if keys.isEmpty {
      turn += 1
      task?.cancel()
      watch?.cancel()
      (task, watch) = (nil, nil)
      rows = [:]
      // What it offered stays: the bar is there until photos have flown into it.
      isRead = true
      return
    }
    for key in rows.keys where !keys.contains(key) { rows[key] = nil }
    read()
    if watch == nil { follow() }
  }

  /// Nothing selected: the usual offer, ready for the bar. The bar shows as the grid starts selecting, a turn of the main queue
  /// before `select` hears of it; an empty offer then drew one button across the whole bar, and accessibility kept that frame
  /// for it after the others came (B22).
  public func prime() { if keys.isEmpty { offer = initial() } }

  /// Something else that decides what is offered has changed.
  public func refresh() { if !keys.isEmpty { read() } }

  /// Something was done with the photos. Returns when what they offer now is known.
  public func reread() async {
    guard !keys.isEmpty else { return }
    read(again: true)
    await task?.value
  }

  /// All of `keys` that are still there, read again: what is shown may be a moment old.
  public func all(_ keys: Set<RowKey>) async -> [ViewerRow] {
    let known = keys.compactMap { rows[$0] }
    if known.count == keys.count { return known }
    return (try? await library.rows(of: Array(keys))) ?? known
  }

  /// At once, when everything is known.
  public func known(_ keys: Set<RowKey>) -> [ViewerRow]? {
    let known = keys.compactMap { rows[$0] }
    return known.count == keys.count ? known : nil
  }

  private func read(again: Bool = false) {
    turn += 1
    let turn = turn, keys = keys
    if again { rows = [:] }
    let missing = keys.filter { rows[$0] == nil }
    isRead = missing.isEmpty && isRead
    // What was read for a selection that has grown meanwhile is not read again.
    task = Task { [weak self, library] in
      let found = missing.isEmpty ? [] : (try? await library.rows(of: Array(missing))) ?? []
      guard let self, !Task.isCancelled else { return }
      for row in found where self.keys.contains(row.ref.row) && rows[row.ref.row] == nil { rows[row.ref.row] = row }
      guard turn == self.turn else { return }
      let all = keys.compactMap { self.rows[$0] }, work = offers()
      let offer = await Task.detached { work(all) }.value
      guard turn == self.turn else { return }
      self.offer = offer
      isRead = true
    }
  }

  /// A photo may have been changed elsewhere while it is selected. A large selection is not read with every commit.
  private func follow() {
    watch = Task { [weak self, library] in
      var isFirst = true
      do {
        for try await _ in library.rowChanges() {
          if isFirst {
            isFirst = false
            continue
          }
          guard let self, !Task.isCancelled else { return }
          read(again: true)
          try await Task.sleep(for: .milliseconds(keys.count > 2_000 ? 5_000 : 300))
        }
      } catch {}
    }
  }
}
