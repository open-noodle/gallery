#if canImport(UIKit)
import CoreAPI
import CoreModel
import Foundation
import GalleryStrings
import Observation
import SwiftUI
import UIDesign
import UIKit
import UIMotion
import UITimeline

/// What is selected in one grid, and what is done with it.
@MainActor @Observable public final class SelectionModel: ActionStage {
  public let grid: TimelineModel
  public let actions: PhotoActions
  public let facts: SelectionFacts
  @ObservationIgnored public let flights: Flights
  public var place: ActionPlace {
    didSet {
      guard place != oldValue else { return }
      facts.refresh()
      facts.prime()
    }
  }
  /// Asked for and not answered: the heart is what it will be.
  public private(set) var pendingHeart: Bool?

  public init(_ grid: TimelineModel, _ actions: PhotoActions, _ flights: Flights, place: ActionPlace) {
    self.grid = grid
    self.actions = actions
    self.flights = flights
    self.place = place
    facts = SelectionFacts(actions.ports.library)
    facts.initial = { [weak self] in self.map { SelectionOffer(usual: $0.place, $0.actions.can) } ?? SelectionOffer() }
    facts.offers = { [weak self] in self?.offers() ?? { _ in SelectionOffer() } }
    facts.prime()
    listen()
  }

  private func offers() -> @Sendable ([ViewerRow]) -> SelectionOffer {
    let place = place, policy = actions.policy(place), user = actions.ports.user()
    let can = Set((PhotoAction.allCases.map { SelectionItem.action($0) } + [.addTo]).filter { actions.can($0) })
    return { rows in
      let photos = rows.map { ActionPhoto($0, viewer: user, isDeviceRow: place.surface == .deviceAlbum && $0.ref.device != nil) }
      return SelectionOffer(photos, in: place, policy) { can.contains($0) }
    }
  }

  private func listen() {
    withObservationTracking {
      _ = grid.selected
    } onChange: { [weak self] in
      DispatchQueue.main.async {
        MainActor.assumeIsolated {
          self?.changed()
          self?.listen()
        }
      }
    }
  }

  private func changed() {
    let chosen = grid.view?.chosen ?? []
    pendingHeart = nil
    facts.select(chosen)
  }

  /// Wire it to the grid's `onVanished`.
  public func vanished(_ gone: Vanished) {
    if !gone.selected.isEmpty { actions.vanished(gone.selected) }
    changed()
  }

  // MARK: Doing it

  public func perform(_ item: SelectionItem, asksQuality: Bool = false) {
    guard !actions.isDisabled(item), let view = grid.view, !view.chosen.isEmpty else { return }
    let chosen = view.chosen
    if item != .action(.delete), let rows = facts.known(chosen) { return run(item, rows, asksQuality) }
    Task {
      let rows = await facts.all(chosen)
      if item == .action(.delete) {
        guard view.chosen == chosen else { return }
        guard rows.count == chosen.count else { return actions.toasts.say(actions.strings(S.scaffold_body_error_occurred)) }
      }
      run(item, rows, asksQuality)
    }
  }

  /// What another slice added to More, on the selected photos as they are now.
  public func perform(_ more: SelectionMore) {
    guard !(more.needsServer && actions.ports.isOffline()), let view = grid.view, !view.chosen.isEmpty else { return }
    let chosen = view.chosen
    Task {
      let rows = await facts.all(chosen)
      if !rows.isEmpty { more.perform(rows) { [weak self] in self?.clear() } }
    }
  }

  /// On one photo, whatever is selected: what VoiceOver offers on a tile.
  public func perform(_ item: SelectionItem, on key: RowKey) {
    Task { run(item, await facts.all([key]), false) }
  }

  private func run(_ item: SelectionItem, _ rows: [ViewerRow], _ asksQuality: Bool) {
    guard !rows.isEmpty else { return }
    let done: @MainActor () -> Void = { [weak self] in self?.clear() }
    guard case let .action(action) = item else {
      actions.hooks.addTo?(rows, facts.offer.picker, place, done)
      return
    }
    switch action {
    case .share: Task { await actions.share(rows, asks: asksQuality) }
    case .download: Task { if await actions.download(rows) { clear() } }
    case .upload: Task { if await actions.upload(rows) { clear() } }
    default:
      if let plan = actions.plan(action, rows, in: place) {
        if action == .favorite, case let .favorite(_, on) = plan.mutation { pendingHeart = on }
        Task {
          // Until the photos say it themselves; a refused one is at once what it was.
          if await actions.perform(plan, item, on: self) { await facts.reread() } else { facts.refresh() }
          pendingHeart = nil
        }
      } else {
        actions.hooks.others[action]?(rows, place, done)
      }
    }
  }

  private func clear() { grid.view?.clearSelection() }

  // MARK: Typing

  /// What the selection offers, for the search field: the bar's and its More's in their order, then what other slices added,
  /// each as typing lists it. Add to is typing's own, split into albums and spaces by `offer.picker`.
  public var typingEntries: [SelectionActionEntry] {
    let offer = facts.offer
    let own = (offer.bar + offer.menu).compactMap { item -> SelectionActionEntry? in
      guard case let .action(action) = item else { return nil }
      return SelectionActionEntry(
        action.rawValue, title: .verbatim(actions.strings(offer.title(item))), icon: offer.symbol(item),
        isDestructive: offer.isDestructive(item), needsServer: item.needsServer)
    }
    let extras = actions.hooks.more.filter { $0.shows() }.map { more in
      SelectionActionEntry("more.\(more.id)", title: .verbatim(actions.strings(more.title)), icon: more.symbol, needsServer: more.needsServer)
    }
    return own + extras
  }

  /// One of `typingEntries`, by its id: as its button or menu item does it.
  public func perform(typed id: String) {
    if let action = PhotoAction(rawValue: id) { return perform(.action(action)) }
    if id.hasPrefix("more."), let more = actions.hooks.more.first(where: { "more.\($0.id)" == id }) { perform(more) }
  }

  // MARK: How they go

  public func begin(_ plan: PlannedAction, _ item: SelectionItem) async {
    guard let view = grid.view else { return }
    switch plan.verb {
    // They stay, and stay selected: the next thing may be done with them.
    case .favorite, .unfavorite: return
    case .removeCopies, .stack, .unstack: return clear()
    default: break
    }
    guard plan.leaves else { return clear() }
    let copies = view.copies(plan.rows)
    grid.isFlying = true
    view.veil(plan.rows, true)
    clear()
    await flights.fly(copies, to: Self.anchor(item, in: facts.offer))
    grid.isFlying = false
  }

  public func end(_ plan: PlannedAction, gone: Set<RowKey>, back: Set<RowKey>) async {
    guard plan.leaves, let view = grid.view else { return }
    if !back.isEmpty { view.unveil(back) }
    // Until the list says that they went, they would flash.
    let end = ContinuousClock.now + .seconds(Approved.Selection.leaving)
    while gone.contains(where: { grid.index.find($0) != nil }), ContinuousClock.now < end {
      try? await Task.sleep(for: .milliseconds(30))
    }
    let staying = gone.filter { grid.index.find($0) != nil }
    view.veil(gone.subtracting(staying), false)
    if !staying.isEmpty { view.unveil(staying) }
  }

  public func cover(_ rows: Set<RowKey>) -> CGImage? {
    guard let first = rows.first else { return nil }
    return grid.thumbs.best(first) ?? grid.thumbs.placeholder(first)
  }

  public func celebrate() {}

  /// Where photos fly to: what is in the menu is behind its button.
  static func anchor(_ item: SelectionItem, in offer: SelectionOffer) -> String { offer.bar.contains(item) ? name(item) : more }
  static func name(_ item: SelectionItem) -> String { if case let .action(action) = item { action.rawValue } else { "addTo" } }
  static let more = "more"

  // MARK: VoiceOver

  /// Without selecting: the same actions on one photo, from its tile.
  public func tileActions(_ key: RowKey) -> [UIAccessibilityCustomAction] {
    guard !actions.ports.isReadOnly(), grid.selected == 0, grid.selectable, let i = grid.index.find(key) else { return [] }
    let flags = grid.index.tile(i)
    let items = SelectionOffer.bar(on: place.surface).filter { item in
      guard actions.can(item), !actions.isDisabled(item), item != .addTo else { return false }
      return flags.contains(.onServer) || item == .action(.share)
    }
    var shown = SelectionOffer()
    shown.favorite = !flags.contains(.favorite)
    shown.archive = place.surface != .archive
    shown.lock = place.surface != .locked
    shown.deletes = actions.policy(place).trashEnabled && place.surface != .trash && place.surface != .locked ? .trash : .forGood
    return items.map { item in
      UIAccessibilityCustomAction(name: actions.strings(shown.title(item))) { [weak self] _ in
        self?.perform(item, on: key)
        return true
      }
    }
  }
}
#endif
