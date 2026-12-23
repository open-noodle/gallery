import CoreModel
import Foundation

/// The sizes Space pulse draws, by the system's name of the family: the home screen's three and the lock screen's three.
public enum PulseSize: String, Hashable, Sendable, CaseIterable {
  case small, medium, large, circular, rectangular, inline

  public init(family: String) {
    switch family {
    case "systemMedium": self = .medium
    case "systemLarge", "systemExtraLarge": self = .large
    case "accessoryCircular": self = .circular
    case "accessoryRectangular": self = .rectangular
    case "accessoryInline": self = .inline
    default: self = .small
    }
  }

  var isHome: Bool { self == .small || self == .medium || self == .large }
  var hasPhotos: Bool { self == .medium || self == .large }
}

/// One Space as the pulse draws it. What a size does not show is nil.
public struct PulseCard: Hashable, Sendable {
  public var id: RemoteId
  public var name: String
  public var color: String?
  public var link: ShelfLink
  /// New photos, said large; nil where there are none, the Space was never opened, or the server does not count them.
  public var count: Int?
  public var caption: WidgetSaying?
  public var detail: WidgetSaying?
  /// Who added last, while there is something new.
  public var contributor: ShelfContributor?
  public var cover: ShelfPhoto?
  /// The newest, up to four.
  public var photos: [ShelfPhoto] = []
  /// New photos past those shown, on the last cell.
  public var more: Int?
  /// The lock screen's rectangle.
  public var row: WidgetSaying?
  /// The lock screen's line above the clock.
  public var inline: WidgetSaying?

  public init(id: RemoteId, name: String, color: String? = nil, link: ShelfLink) {
    self.id = id
    self.name = name
    self.color = color
    self.link = link
  }
}

/// A Space of the large All Spaces list.
public struct PulseRow: Hashable, Sendable {
  public var id: RemoteId
  public var name: String
  public var color: String?
  public var cover: ShelfPhoto?
  /// The badge, in the Space's colour.
  public var count: Int?
  public var text: WidgetSaying?
  public var link: ShelfLink
}

public struct PulsePlan: Hashable, Sendable {
  public var message: WidgetMessage?
  public var space: PulseCard?
  public var title: WidgetSaying?
  public var subtitle: WidgetSaying?
  public var rows: [PulseRow] = []
  /// Where a tap outside a row goes.
  public var link: ShelfLink?
  public var reload: WidgetTimelinePlan.Reload
  public var wish: WidgetSource?
  public var relevance: Float?

  public init(message: WidgetMessage? = nil, reload: WidgetTimelinePlan.Reload, wish: WidgetSource? = nil) {
    self.message = message
    self.reload = reload
    self.wish = wish
  }
}

extension WidgetPlanner {
  /// Space pulse's content is looked at again after this; the app reloads it whenever the Spaces' facts change.
  public static let pulseReload: TimeInterval = 6 * 60 * 60
  /// Rows of the large All Spaces list.
  public static let pulseRows = 5

  /// What is new in one Space, or in all of them (`nil`: All Spaces) (`specs/2026-12-15-native-widgets-design.md`, "3. Space
  /// pulse"; the shared cases are `fixtures/widgets/pulse.json`'s). Any other source is not found, never another Space.
  public static func pulse(_ source: WidgetSource?, family: String, shelf contents: ShelfContents, now: Date) -> PulsePlan {
    let size = PulseSize(family: family), retry = WidgetTimelinePlan.Reload.after(now.addingTimeInterval(Self.retry))
    let source = source ?? .spaces
    let shelf: Shelf
    switch contents {
    case .signedOut: return PulsePlan(message: .signedOut, reload: .never)
    case .waiting: return PulsePlan(message: .waiting, reload: .never, wish: source)
    case let .ready(ready): shelf = ready
    }
    let later = WidgetTimelinePlan.Reload.after(now.addingTimeInterval(pulseReload))
    switch source {
    case let .space(id):
      guard shelf.collections.contains(where: { $0.identity == source.identity && $0.family == .space }) else {
        return PulsePlan(message: .spaceMissing, reload: retry)
      }
      guard let facts = shelf.facts[source.identity] else { return PulsePlan(message: .waiting, reload: .never, wish: source) }
      var plan = PulsePlan(reload: later, wish: source)
      plan.space = card(id, facts, size)
      plan.link = .space(id)
      plan.relevance = (facts.newCount ?? 0) > 0 ? 0.5 : nil
      return plan
    case .spaces:
      let listed = shelf.collections.filter { $0.family == .space }
      guard !listed.isEmpty else { return PulsePlan(message: .noSpaces, reload: retry) }
      let ordered = pulseOrder(listed.compactMap { one in
        guard case let .space(id) = WidgetSource(identity: one.identity), let facts = shelf.facts[one.identity] else { return nil }
        return (id, facts)
      })
      guard let first = ordered.first else { return PulsePlan(message: .waiting, reload: .never, wish: source) }
      var plan = PulsePlan(reload: later, wish: source)
      if size == .large {
        let rows = Array(ordered.prefix(pulseRows))
        let fresh = ordered.count { ($0.facts.newCount ?? 0) > 0 }
        plan.title = WidgetSaying("widget_pulse_spaces")
        plan.subtitle = fresh > 0 ? WidgetSaying("widget_pulse_spaces_with_new", ["count": .number(fresh)]) : WidgetSaying("widget_pulse_up_to_date")
        plan.rows = rows.map { id, facts in
          PulseRow(
            id: id, name: facts.name ?? "", color: facts.color, cover: facts.cover, count: freshCount(facts), text: row(facts), link: .space(id)
          )
        }
        plan.link = .spaces
        plan.relevance = fresh > 0 ? 0.5 : nil
      } else {
        plan.space = card(first.id, first.facts, size)
        plan.link = .space(first.id)
        plan.relevance = (first.facts.newCount ?? 0) > 0 ? 0.5 : nil
      }
      return plan
    default:
      return PulsePlan(message: .spaceMissing, reload: retry)
    }
  }

  /// All Spaces' order: those with new photos first, then by last activity (none last), then by name ignoring case, then by id.
  public static func pulseOrder(_ spaces: [(id: RemoteId, facts: ShelfFacts)]) -> [(id: RemoteId, facts: ShelfFacts)] {
    spaces.sorted { a, b in
      let newA = (a.facts.newCount ?? 0) > 0, newB = (b.facts.newCount ?? 0) > 0
      if newA != newB { return newA }
      if a.facts.lastActivityAt != b.facts.lastActivityAt {
        guard let atA = a.facts.lastActivityAt else { return false }
        guard let atB = b.facts.lastActivityAt else { return true }
        return atA > atB
      }
      let nameA = (a.facts.name ?? "").lowercased(), nameB = (b.facts.name ?? "").lowercased()
      if nameA != nameB { return nameA < nameB }
      return a.id.description < b.id.description
    }
  }

  /// The new count said large: none where there is nothing new, or for a Space never opened (all of it is new to them).
  private static func freshCount(_ facts: ShelfFacts) -> Int? {
    guard let count = facts.newCount, count > 0, facts.neverOpened != true else { return nil }
    return count
  }

  private static func card(_ id: RemoteId, _ facts: ShelfFacts, _ size: PulseSize) -> PulseCard {
    var card = PulseCard(id: id, name: facts.name ?? "", color: facts.color, link: .space(id))
    let fresh = freshCount(facts)
    if size.isHome || size == .circular { card.count = fresh }
    if size.isHome {
      if let count = facts.newCount {
        if facts.neverOpened == true {
          card.caption = WidgetSaying("widget_pulse_new_to_you", ["count": .number(count)])
        } else if count == 0 {
          card.caption = WidgetSaying("widget_pulse_up_to_date")
        } else if let who = facts.lastContributor, size != .small {
          card.caption = WidgetSaying("widget_pulse_new_from", ["name": .text(who.name)])
        } else {
          card.caption = WidgetSaying("widget_pulse_new_photos")
        }
      }
      if fresh != nil { card.contributor = facts.lastContributor }
      card.cover = facts.cover
    }
    if size.hasPhotos {
      if facts.newCount != nil, let at = facts.lastActivityAt { card.detail = WidgetSaying("widget_pulse_last_added", ["time": .time(at)]) }
      card.photos = Array((facts.recent ?? []).prefix(4))
      if let fresh, !card.photos.isEmpty, fresh > card.photos.count { card.more = fresh - card.photos.count }
    }
    if size == .rectangular { card.row = row(facts) }
    if size == .inline, let count = facts.newCount {
      if facts.neverOpened == true {
        card.inline = WidgetSaying("widget_pulse_new_to_you", ["count": .number(count)])
      } else if count == 0 {
        card.inline = WidgetSaying("widget_pulse_up_to_date")
      } else {
        card.inline = WidgetSaying("widget_pulse_inline", ["count": .number(count), "space": .text(facts.name ?? "")])
      }
    }
    return card
  }

  /// One line of a Space: the lock screen's rectangle, and a row of All Spaces.
  private static func row(_ facts: ShelfFacts) -> WidgetSaying? {
    guard let count = facts.newCount else { return nil }
    if facts.neverOpened == true { return WidgetSaying("widget_pulse_new_to_you", ["count": .number(count)]) }
    if count == 0 { return WidgetSaying("widget_pulse_up_to_date") }
    switch (facts.lastActivityAt, facts.lastContributor) {
    case let (at?, who?): return WidgetSaying("widget_pulse_row", ["count": .number(count), "name": .text(who.name), "time": .time(at)])
    case let (at?, nil): return WidgetSaying("widget_pulse_row_time", ["count": .number(count), "time": .time(at)])
    default: return WidgetSaying("widget_pulse_count_new", ["count": .number(count)])
    }
  }
}
