import CoreModel
import Foundation

/// A photo of the mosaic's grid, and where a tap on it goes: its photo within the collection, from medium up.
public struct MosaicCell: Hashable, Sendable {
  public var photo: ShelfPhoto
  public var link: ShelfLink?
}

public struct MosaicPlan: Hashable, Sendable {
  public var message: WidgetMessage?
  public var name = ""
  public var family: ShelfCollection.Family = .album
  /// A Space's colour, for its dot.
  public var color: String?
  public var count: Int?
  public var countText: WidgetSaying?
  /// The large header's who and when, for a Space.
  public var detail: WidgetSaying?
  public var cells: [MosaicCell] = []
  /// The collection.
  public var link: ShelfLink?
  public var reload: WidgetTimelinePlan.Reload
  public var wish: WidgetSource?

  public init(message: WidgetMessage? = nil, reload: WidgetTimelinePlan.Reload, wish: WidgetSource? = nil) {
    self.message = message
    self.reload = reload
    self.wish = wish
  }
}

extension WidgetPlanner {
  /// The mosaic's content is looked at again after this; the app reloads it whenever the collection's facts change.
  public static let mosaicReload: TimeInterval = 6 * 60 * 60

  /// Cells at each size: a 2×2 grid, one large and a 2×2 grid, a 3×3 grid.
  public static func mosaicCells(_ size: HomeWidgetSize) -> Int {
    switch size {
    case .small: 4
    case .medium: 5
    case .large, .extraLarge: 9
    }
  }

  /// An album's or a Space's newest photos in a grid (`specs/2026-12-15-native-widgets-design.md`, "5. Album or Space mosaic";
  /// the shared cases are `fixtures/widgets/mosaic.json`'s). Any other source is not found, never another collection.
  public static func mosaic(_ source: WidgetSource?, family: String, shelf contents: ShelfContents, now: Date) -> MosaicPlan {
    let retry = WidgetTimelinePlan.Reload.after(now.addingTimeInterval(Self.retry))
    let size = HomeWidgetSize(family: family)
    let link: ShelfLink, missing: WidgetMessage, empty: WidgetMessage, collectionFamily: ShelfCollection.Family
    switch source {
    case let .album(id)?: (link, missing, empty, collectionFamily) = (.album(id), .albumMissing, .albumEmpty, .album)
    case let .space(id)?: (link, missing, empty, collectionFamily) = (.space(id), .spaceMissing, .spaceEmpty, .space)
    default: return MosaicPlan(message: .albumMissing, reload: retry)
    }
    let source = source!
    let shelf: Shelf
    switch contents {
    case .signedOut: return MosaicPlan(message: .signedOut, reload: .never)
    case .waiting: return MosaicPlan(message: .waiting, reload: .never, wish: source)
    case let .ready(ready): shelf = ready
    }
    guard let collection = shelf.collection(source), collection.family == collectionFamily else {
      return MosaicPlan(message: missing, reload: retry)
    }
    guard let facts = shelf.facts[source.identity], let newest = facts.newest else {
      return MosaicPlan(message: .waiting, reload: .never, wish: source)
    }
    // A Space's newest taken first, then the newest uploaded; an album's newest uploaded.
    var seen = Set<RemoteId>()
    let photos = ((collectionFamily == .space ? facts.recent ?? [] : []) + newest).filter { seen.insert($0.id).inserted }
    guard !photos.isEmpty else { return MosaicPlan(message: empty, reload: retry, wish: source) }
    var plan = MosaicPlan(reload: .after(now.addingTimeInterval(mosaicReload)), wish: source)
    plan.name = facts.name ?? collection.name
    plan.family = collectionFamily
    plan.color = facts.color
    plan.link = link
    plan.count = facts.count
    plan.countText = facts.count.map { WidgetSaying("widget_mosaic_photos", ["count": .number($0)]) }
    plan.cells = photos.prefix(mosaicCells(size)).map { MosaicCell(photo: $0, link: size == .small ? nil : $0.link) }
    if collectionFamily == .space, size == .large || size == .extraLarge, let at = facts.lastActivityAt {
      plan.detail = facts.lastContributor.map { WidgetSaying("widget_mosaic_added_by", ["name": .text($0.name), "day": .day(at)]) }
        ?? WidgetSaying("widget_pulse_last_added", ["time": .day(at)])
    }
    return plan
  }
}

/// How a day is named: today, yesterday, its weekday within the week, else its date.
public enum WidgetDay {
  public enum Name: Hashable, Sendable {
    case today, yesterday
    case weekday(Date)
    case date(Date)
  }

  /// By the local calendar's days, not 24 hours. A time ahead of the clock (another device's) is today.
  public static func name(_ at: Int64, now: Date, calendar: Calendar) -> Name {
    let date = Date(timeIntervalSince1970: Double(at) / 1000)
    let days = calendar.dateComponents([.day], from: calendar.startOfDay(for: date), to: calendar.startOfDay(for: now)).day ?? 0
    switch days {
    case ...0: return .today
    case 1: return .yesterday
    case 2...6: return .weekday(date)
    default: return .date(date)
    }
  }
}
