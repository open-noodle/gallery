import AppIntents
import CoreModel
import HomeWidgets
import SwiftUI
import WidgetKit

// Album or Space mosaic (`specs/2026-12-15-native-widgets-design.md`, "5. Album or Space mosaic"): a collection's newest photos
// in a grid, with its name and count.

/// An album or a Space, as the app listed them, by identity. Nothing here asks the server.
struct MosaicCollection: AppEntity {
  /// `album:<id>` or `space:<id>`.
  let id: String
  let name: String

  static var typeDisplayRepresentation: TypeDisplayRepresentation { TypeDisplayRepresentation(name: "widget_mosaic_collection") }
  static var defaultQuery: MosaicCollectionQuery { MosaicCollectionQuery() }
  var displayRepresentation: DisplayRepresentation { DisplayRepresentation(title: "\(name)") }

  var source: WidgetSource { WidgetSource(identity: id) }
}

struct MosaicCollectionQuery: EntityStringQuery {
  func entities(for identifiers: [String]) async throws -> [MosaicCollection] {
    let known = Self.listed()
    // One that is gone stays chosen; the widget says it is not found.
    return identifiers.map { id in
      known.first { $0.id == id } ?? MosaicCollection(id: id, name: Shelves.text(id.hasPrefix("space:") ? "widget_space_missing" : "widget_album_missing"))
    }
  }

  /// A widget just placed shows the first album (else the first Space) rather than a message.
  func defaultResult() async -> MosaicCollection? { Self.listed().first }

  /// Albums, then Spaces, each a section.
  func suggestedEntities() async throws -> IntentItemCollection<MosaicCollection> { Self.collection(Self.listed()) }

  func entities(matching string: String) async throws -> IntentItemCollection<MosaicCollection> {
    let words = string.trimmingCharacters(in: .whitespaces)
    guard !words.isEmpty else { return Self.collection(Self.listed()) }
    return Self.collection(Self.listed().filter { $0.name.localizedStandardContains(words) })
  }

  static func listed() -> [MosaicCollection] {
    let all = Shelves.folder?.shelf()?.collections ?? []
    return [ShelfCollection.Family.album, .space].flatMap { family in
      all.filter { $0.family == family }.map { MosaicCollection(id: $0.identity, name: $0.name) }
    }
  }

  static func collection(_ listed: [MosaicCollection]) -> IntentItemCollection<MosaicCollection> {
    let sections = [("albums", "album:"), ("spaces", "space:")].compactMap { title, prefix -> IntentItemSection<MosaicCollection>? in
      let items = listed.filter { $0.id.hasPrefix(prefix) }
      return items.isEmpty ? nil : IntentItemSection(LocalizedStringResource(stringLiteral: Shelves.text(title)), items: items.map { IntentItem($0) })
    }
    return IntentItemCollection(sections: sections)
  }
}

struct MosaicIntent: WidgetConfigurationIntent {
  static var title: LocalizedStringResource { "widget_mosaic_title" }
  static var description: IntentDescription { IntentDescription("widget_mosaic_description") }

  @Parameter(title: "widget_mosaic_collection")
  var collection: MosaicCollection?
}

struct MosaicEntry: TimelineEntry {
  let date: Date
  let plan: MosaicPlan?
  var family = ""
  /// The widget gallery's: drawn, never the shelf.
  var isSample = false
}

struct MosaicProvider: AppIntentTimelineProvider {
  func placeholder(in context: Context) -> MosaicEntry { MosaicEntry(date: Date(), plan: nil, family: Shelves.name(context.family), isSample: true) }

  func snapshot(for configuration: MosaicIntent, in context: Context) async -> MosaicEntry {
    guard case .ready = Shelves.contents() else { return placeholder(in: context) }
    // The gallery shows the sample until the app has written this collection's photos (it does once a mosaic is placed).
    guard let entry = timeline(configuration, context).entries.first, !(context.isPreview && entry.plan?.message != nil) else {
      return placeholder(in: context)
    }
    return entry
  }

  func timeline(for configuration: MosaicIntent, in context: Context) async -> Timeline<MosaicEntry> { timeline(configuration, context) }

  private func timeline(_ configuration: MosaicIntent, _ context: Context) -> Timeline<MosaicEntry> {
    let now = Date(), family = Shelves.name(context.family)
    let plan = WidgetPlanner.mosaic(configuration.collection?.source, family: family, shelf: Shelves.contents(), now: now)
    if let wish = plan.wish { try? Shelves.folder?.wish(wish, now: Shelves.millis(now)) }
    // An entry an hour until the reload, so that the day in the header is named again past midnight.
    let hours = plan.message == nil ? Int(WidgetPlanner.mosaicReload / 3600) : 1
    let entries = (0..<hours).map { MosaicEntry(date: now.addingTimeInterval(Double($0) * 3600), plan: plan, family: family) }
    return Timeline(entries: entries, policy: Shelves.policy(plan.reload))
  }
}

struct MosaicWidget: Widget {
  var body: some WidgetConfiguration {
    AppIntentConfiguration(kind: WidgetKinds.mosaic, intent: MosaicIntent.self, provider: MosaicProvider()) { entry in
      MosaicView(entry: entry).containerBackground(.background, for: .widget)
    }
    .contentMarginsDisabled()
    .supportedFamilies([.systemSmall, .systemMedium, .systemLarge])
    .configurationDisplayName("widget_mosaic_title")
    .description("widget_mosaic_description")
  }
}

// MARK: Drawing

struct MosaicView: View {
  let entry: MosaicEntry
  @Environment(\.widgetFamily) private var family

  var body: some View {
    Group {
      if let plan = entry.isSample ? MosaicSample.plan(entry.family) : entry.plan {
        if let message = plan.message {
          MosaicMessage(message: message)
        } else {
          switch family {
          case .systemSmall: small(plan)
          case .systemMedium: medium(plan)
          default: large(plan)
          }
        }
      } else {
        MessageView(message: nil)
      }
    }
    .environment(\.locale, Shelves.locale)
    .environment(\.widgetNow, entry.date)
    .widgetURL(entry.plan?.link?.url)
  }

  /// Two by two, with the name and count bottom-left.
  private func small(_ plan: MosaicPlan) -> some View {
    ZStack(alignment: .bottomLeading) {
      MosaicGrid(cells: plan.cells, columns: 2, rows: 2, side: 85, isSample: entry.isSample)
      Shade()
      VStack(alignment: .leading, spacing: 1) {
        Text(plan.name).font(.system(size: 13, weight: .semibold)).lineLimit(2)
        if let count = plan.countText { SaidText(count).font(.system(size: 12, weight: .medium)).opacity(0.85).lineLimit(1) }
      }
      .foregroundStyle(.white)
      .shadow(color: .black.opacity(0.5), radius: 1.5, y: 1)
      .privacySensitive()
      .padding(12)
    }
  }

  /// One large photo left, two by two right, and the name and count on a badge.
  private func medium(_ plan: MosaicPlan) -> some View {
    ZStack(alignment: .topLeading) {
      GeometryReader { box in
        HStack(spacing: 3) {
          MosaicCellView(cell: plan.cells.first, side: box.size.height, isSample: entry.isSample, at: 0)
            .frame(width: (box.size.width - 6) / 2)
          MosaicGrid(cells: Array(plan.cells.dropFirst()), columns: 2, rows: 2, side: 80, isSample: entry.isSample, first: 1)
        }
      }
      HStack(spacing: 6) {
        if plan.family == .space {
          Circle().fill(BadgeView.color(plan.color)).frame(width: 8, height: 8)
        } else {
          Image(systemName: "rectangle.stack").font(.system(size: 11, weight: .semibold))
        }
        Text([plan.name, plan.count.map { $0.formatted(.number.locale(Shelves.locale)) }].compactMap(\.self).joined(separator: " · ")).lineLimit(1)
      }
      .font(.system(size: 12, weight: .semibold))
      .foregroundStyle(.white)
      .padding(.horizontal, 9)
      .padding(.vertical, 4)
      .background(Capsule().fill(.black.opacity(0.35)))
      .privacySensitive()
      .padding(10)
    }
  }

  /// A header (the Space's dot or an album's icon, the name, the count and who added when), then three by three.
  private func large(_ plan: MosaicPlan) -> some View {
    VStack(spacing: 0) {
      HStack(spacing: 10) {
        if plan.family == .space {
          Circle().fill(BadgeView.color(plan.color)).frame(width: 12, height: 12)
        } else {
          Image(systemName: "rectangle.stack").font(.system(size: 15, weight: .semibold)).foregroundStyle(.tint).widgetAccentable()
        }
        VStack(alignment: .leading, spacing: 1) {
          Text(plan.name).font(.system(size: 17, weight: .bold)).lineLimit(1)
          let line = [plan.countText, plan.detail].compactMap(\.self)
          if !line.isEmpty { MosaicLine(sayings: line).font(.system(size: 12)).foregroundStyle(.secondary).lineLimit(1) }
        }
        .privacySensitive()
        Spacer(minLength: 0)
      }
      .padding(.horizontal, 14)
      .frame(height: 60)
      MosaicGrid(cells: plan.cells, columns: 3, rows: 3, side: 110, isSample: entry.isSample, rounded: true)
        .padding([.horizontal, .bottom], 3)
    }
  }
}

/// Several texts on one line, joined by a dot.
struct MosaicLine: View {
  let sayings: [WidgetSaying]
  @Environment(\.widgetNow) private var now

  var body: some View { Text(verbatim: sayings.map { Said.text($0, now: now) }.joined(separator: " · ")) }
}

/// `columns` by `rows` cells, empty ones where there are fewer photos. With `rounded`, the outer corners follow the widget's.
struct MosaicGrid: View {
  let cells: [MosaicCell]
  let columns: Int
  let rows: Int
  /// Points of a cell's side, for the size a picture is decoded at.
  let side: CGFloat
  let isSample: Bool
  var rounded = false
  /// The index of the first cell, for the sample's art.
  var first = 0

  var body: some View {
    VStack(spacing: 3) {
      ForEach(0..<rows, id: \.self) { row in
        HStack(spacing: 3) {
          ForEach(0..<columns, id: \.self) { column in
            let at = row * columns + column
            MosaicCellView(
              cell: at < cells.count ? cells[at] : nil, side: side, isSample: isSample, at: first + at, corners: corners(row, column)
            )
          }
        }
      }
    }
  }

  private func corners(_ row: Int, _ column: Int) -> RectangleCornerRadii {
    guard rounded else { return RectangleCornerRadii() }
    // Under the header the top corners are the mockup's 10; at the bottom they follow the widget's own.
    let top: CGFloat = 10, bottom: CGFloat = 18, small: CGFloat = 3
    let isTop = row == 0, isBottom = row == rows - 1, leading = column == 0, trailing = column == columns - 1
    return RectangleCornerRadii(
      topLeading: isTop && leading ? top : small, bottomLeading: isBottom && leading ? bottom : small,
      bottomTrailing: isBottom && trailing ? bottom : small, topTrailing: isTop && trailing ? top : small
    )
  }
}

/// One photo, opening itself where it has a link (from medium up); an empty cell where there is none.
struct MosaicCellView: View {
  let cell: MosaicCell?
  let side: CGFloat
  let isSample: Bool
  let at: Int
  var corners = RectangleCornerRadii()

  var body: some View {
    if let cell {
      let picture = Group {
        if isSample {
          SampleArt(scene: at % 2 == 0 ? .sunset : .snow)
        } else {
          PhotoFill(photo: cell.photo, pixels: CGSize(width: side * 3, height: side * 3), fullColor: false)
        }
      }
      .frame(maxWidth: .infinity, maxHeight: .infinity)
      .clipShape(UnevenRoundedRectangle(cornerRadii: corners, style: .continuous))
      if let url = cell.link?.url, !isSample {
        Link(destination: url) { picture }
      } else {
        picture
      }
    } else {
      Color.gray.opacity(0.15).frame(maxWidth: .infinity, maxHeight: .infinity)
        .clipShape(UnevenRoundedRectangle(cornerRadii: corners, style: .continuous))
    }
  }
}

/// What is the matter: not found, not written yet, or empty.
struct MosaicMessage: View {
  let message: WidgetMessage

  var body: some View {
    VStack(spacing: 8) {
      Image(systemName: "square.grid.2x2").font(.title2).widgetAccentable()
      Text(Shelves.text(message.rawValue)).font(.footnote).multilineTextAlignment(.center).foregroundStyle(.secondary).minimumScaleFactor(0.6)
    }
    .padding()
  }
}

// MARK: Sample

/// What the widget gallery shows: Wedding 2026, with Ana's photos, as the mockup draws it.
enum MosaicSample {
  static func plan(_ family: String) -> MosaicPlan {
    let space = RemoteId(high: 0, low: 1), identity = WidgetSource.space(space).identity
    let photos = (0..<9).map { n in ShelfPhoto(id: RemoteId(high: 0, low: UInt64(10 + n)), file: "sample", link: .space(space)) }
    var shelf = Shelf(writtenAt: 0, account: "sample")
    shelf.collections = [ShelfCollection(identity: identity, name: "Wedding 2026", family: .space)]
    shelf.facts[identity] = ShelfFacts(
      name: "Wedding 2026", color: "purple", count: 612, lastContributor: ShelfContributor(id: RemoteId(high: 0, low: 2), name: "Ana"),
      lastActivityAt: Shelves.millis(Date()) - 2 * 86_400_000, newest: photos
    )
    return WidgetPlanner.mosaic(.space(space), family: family, shelf: .ready(shelf), now: Date())
  }
}
