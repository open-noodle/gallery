import AppIntents
import CoreModel
import HomeWidgets
import SwiftUI
import WidgetKit

// Space pulse (`specs/2026-12-15-native-widgets-design.md`, "3. Space pulse"): what is new in one Space, or in all of them.

/// One Space, or All Spaces, as the app listed them. Nothing here asks the server.
struct PulseSpace: AppEntity {
  static let all = WidgetSource.spaces.identity

  /// `spaces`, or a Space's identity.
  let id: String
  let name: String

  static var typeDisplayRepresentation: TypeDisplayRepresentation { TypeDisplayRepresentation(name: "widget_space") }
  static var defaultQuery: PulseSpaceQuery { PulseSpaceQuery() }
  var displayRepresentation: DisplayRepresentation { DisplayRepresentation(title: "\(name)") }

  var source: WidgetSource { WidgetSource(identity: id) }
}

struct PulseSpaceQuery: EntityStringQuery {
  func entities(for identifiers: [String]) async throws -> [PulseSpace] {
    let known = Self.spaces()
    // One that is gone stays chosen; the widget says it is not found.
    return identifiers.map { id in
      id == PulseSpace.all ? Self.allSpaces : known.first { $0.id == id } ?? PulseSpace(id: id, name: Shelves.text("widget_space_missing"))
    }
  }

  /// Unset is All Spaces.
  func defaultResult() async -> PulseSpace? { Self.allSpaces }

  /// All Spaces, then each Space.
  func suggestedEntities() async throws -> IntentItemCollection<PulseSpace> { Self.collection(Self.spaces()) }

  func entities(matching string: String) async throws -> IntentItemCollection<PulseSpace> {
    let words = string.trimmingCharacters(in: .whitespaces)
    guard !words.isEmpty else { return Self.collection(Self.spaces()) }
    return Self.collection(Self.spaces().filter { $0.name.localizedStandardContains(words) }, all: false)
  }

  static var allSpaces: PulseSpace { PulseSpace(id: PulseSpace.all, name: Shelves.text("widget_all_spaces")) }

  static func spaces() -> [PulseSpace] {
    (Shelves.folder?.shelf()?.collections ?? []).filter { $0.family == .space }.map { PulseSpace(id: $0.identity, name: $0.name) }
  }

  static func collection(_ spaces: [PulseSpace], all: Bool = true) -> IntentItemCollection<PulseSpace> {
    var sections: [IntentItemSection<PulseSpace>] = []
    if all { sections.append(IntentItemSection(items: [IntentItem(allSpaces)])) }
    if !spaces.isEmpty {
      sections.append(IntentItemSection(LocalizedStringResource(stringLiteral: Shelves.text("spaces")), items: spaces.map { IntentItem($0) }))
    }
    return IntentItemCollection(sections: sections)
  }
}

struct PulseIntent: WidgetConfigurationIntent {
  static var title: LocalizedStringResource { "widget_pulse_title" }
  static var description: IntentDescription { IntentDescription("widget_pulse_description") }

  @Parameter(title: "widget_space")
  var space: PulseSpace?
}

struct PulseEntry: TimelineEntry {
  let date: Date
  let plan: PulsePlan?
  var family = ""
  /// The widget gallery's: drawn, never the shelf.
  var isSample = false

  var relevance: TimelineEntryRelevance? { plan?.relevance.map { TimelineEntryRelevance(score: $0) } }
}

struct PulseProvider: AppIntentTimelineProvider {
  func placeholder(in context: Context) -> PulseEntry { PulseEntry(date: Date(), plan: nil, family: Shelves.name(context.family), isSample: true) }

  func snapshot(for configuration: PulseIntent, in context: Context) async -> PulseEntry {
    guard case .ready = Shelves.contents() else { return placeholder(in: context) }
    return timeline(configuration, context).entries.first ?? placeholder(in: context)
  }

  func timeline(for configuration: PulseIntent, in context: Context) async -> Timeline<PulseEntry> { timeline(configuration, context) }

  private func timeline(_ configuration: PulseIntent, _ context: Context) -> Timeline<PulseEntry> {
    let now = Date(), family = Shelves.name(context.family)
    let plan = WidgetPlanner.pulse(configuration.space?.source, family: family, shelf: Shelves.contents(), now: now)
    if let wish = plan.wish { try? Shelves.folder?.wish(wish, now: Shelves.millis(now)) }
    // An entry an hour until the reload, so that "2 hours ago" is said again as time goes.
    let hours = plan.message == nil ? Int(WidgetPlanner.pulseReload / 3600) : 1
    let entries = (0..<hours).map { PulseEntry(date: now.addingTimeInterval(Double($0) * 3600), plan: plan, family: family) }
    return Timeline(entries: entries, policy: Shelves.policy(plan.reload))
  }
}

struct PulseWidget: Widget {
  var body: some WidgetConfiguration {
    AppIntentConfiguration(kind: WidgetKinds.pulse, intent: PulseIntent.self, provider: PulseProvider()) { entry in
      PulseView(entry: entry).containerBackground(.background, for: .widget)
    }
    .contentMarginsDisabled()
    .supportedFamilies([.systemSmall, .systemMedium, .systemLarge, .accessoryCircular, .accessoryRectangular, .accessoryInline])
    .configurationDisplayName("widget_pulse_title")
    .description("widget_pulse_description")
  }
}

// MARK: Drawing

struct PulseView: View {
  let entry: PulseEntry
  @Environment(\.widgetFamily) private var family

  var body: some View {
    Group {
      if let plan = entry.isSample ? PulseSample.plan(entry.family) : entry.plan {
        content(plan)
      } else {
        MessageView(message: nil)
      }
    }
    .environment(\.locale, Shelves.locale)
    .environment(\.widgetNow, entry.date)
  }

  @ViewBuilder
  private func content(_ plan: PulsePlan) -> some View {
    let isSample = entry.isSample
    switch family {
    case .accessoryCircular, .accessoryRectangular, .accessoryInline:
      PulseLock(plan: plan, family: family).widgetURL(plan.link?.url)
    default:
      if let message = plan.message {
        PulseMessage(message: message).widgetURL(plan.link?.url)
      } else if !plan.rows.isEmpty {
        PulseList(plan: plan, isSample: isSample).widgetURL(plan.link?.url)
      } else if let card = plan.space {
        PulseCardView(card: card, family: family, isSample: isSample).widgetURL(card.link.url)
      }
    }
  }
}

/// What is the matter: a Space not found, not written yet, or none at all.
struct PulseMessage: View {
  let message: WidgetMessage

  var body: some View {
    VStack(spacing: 8) {
      Image(systemName: "person.2").font(.title2).widgetAccentable()
      Text(Shelves.text(message.rawValue)).font(.footnote).multilineTextAlignment(.center).foregroundStyle(.secondary).minimumScaleFactor(0.6)
    }
    .padding()
  }
}

/// The Space's colour dot and its name.
struct PulseName: View {
  let name: String
  let color: String?
  var white = false

  var body: some View {
    HStack(spacing: 6) {
      Circle().fill(BadgeView.color(color)).frame(width: 8, height: 8)
      Text(name).font(.system(size: 13, weight: .semibold)).lineLimit(1)
    }
    .foregroundStyle(white ? AnyShapeStyle(.white) : AnyShapeStyle(.primary))
  }
}

/// One Space: small, medium, or large set to it.
struct PulseCardView: View {
  let card: PulseCard
  let family: WidgetFamily
  let isSample: Bool

  var body: some View {
    switch family {
    case .systemSmall: small
    case .systemMedium: medium
    default: large
    }
  }

  /// Up to date or an older server: the cover under the name, as a frame shows it.
  private var quiet: Bool { card.count == nil && card.caption?.key != "widget_pulse_new_to_you" }

  @ViewBuilder
  private var small: some View {
    if quiet, let cover = card.cover {
      ZStack(alignment: .bottomLeading) {
        PulsePicture(photo: cover, side: 170, isSample: isSample)
        Shade()
        VStack(alignment: .leading, spacing: 2) {
          PulseName(name: card.name, color: card.color, white: true)
          if let caption = card.caption { SaidText(caption).font(.system(size: 12, weight: .medium)).foregroundStyle(.white.opacity(0.85)) }
        }
        .padding(14)
      }
      .privacySensitive()
    } else {
      VStack(alignment: .leading, spacing: 0) {
        PulseName(name: card.name, color: card.color)
        Spacer(minLength: 0)
        counts(size: 34)
        HStack {
          if let who = card.contributor { PulseAvatar(name: who.name, color: who.color) }
        }
        .padding(.top, 8)
      }
      .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .leading)
      .padding(14)
      .privacySensitive()
    }
  }

  private var medium: some View {
    HStack(spacing: 0) {
      VStack(alignment: .leading, spacing: 0) {
        PulseName(name: card.name, color: card.color)
        Spacer(minLength: 0)
        counts(size: 34)
        if let detail = card.detail { SaidText(detail).font(.system(size: 12)).foregroundStyle(.secondary).lineLimit(1).padding(.top, 8) }
      }
      .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .leading)
      .padding(14)
      PulseGrid(card: card, isSample: isSample).frame(maxWidth: .infinity)
    }
    .privacySensitive()
  }

  private var large: some View {
    VStack(spacing: 0) {
      VStack(alignment: .leading, spacing: 0) {
        PulseName(name: card.name, color: card.color)
        counts(size: 40).padding(.top, 10)
        if let detail = card.detail { SaidText(detail).font(.system(size: 12)).foregroundStyle(.secondary).lineLimit(1).padding(.top, 6) }
      }
      .frame(maxWidth: .infinity, alignment: .leading)
      .padding(16)
      PulseGrid(card: card, isSample: isSample)
    }
    .privacySensitive()
  }

  /// The new count large, in the accent, and what it is.
  @ViewBuilder
  private func counts(size: CGFloat) -> some View {
    if let count = card.count {
      Text(count, format: .number).font(.system(size: size, weight: .bold)).foregroundStyle(.tint).lineLimit(1).minimumScaleFactor(0.5)
        .widgetAccentable()
    }
    if let caption = card.caption {
      SaidText(caption).font(.system(size: card.count == nil ? 15 : 13, weight: card.count == nil ? .semibold : .regular))
        .foregroundStyle(card.count == nil ? .primary : .secondary).lineLimit(2).padding(.top, 2)
    }
  }
}

/// The newest photos two by two, the new ones past them counted on the last; the cover when there are none.
struct PulseGrid: View {
  let card: PulseCard
  let isSample: Bool

  var body: some View {
    let photos = Array(card.photos.prefix(4))
    if photos.isEmpty {
      if let cover = card.cover { PulsePicture(photo: cover, side: 340, isSample: isSample) } else { Color.gray.opacity(0.15) }
    } else {
      Grid(horizontalSpacing: 2, verticalSpacing: 2) {
        ForEach(Array(stride(from: 0, to: photos.count, by: 2)), id: \.self) { start in
          GridRow {
            ForEach(start..<min(start + 2, photos.count), id: \.self) { at in
              cell(photos[at], last: at == photos.count - 1)
            }
          }
        }
      }
    }
  }

  private func cell(_ photo: ShelfPhoto, last: Bool) -> some View {
    Link(destination: photo.link.url ?? card.link.url!) {
      ZStack {
        PulsePicture(photo: photo, side: 170, isSample: isSample)
        if last, let more = card.more {
          Color.black.opacity(0.45)
          Text("+\(more)").font(.system(size: 17, weight: .bold)).foregroundStyle(.white)
        }
      }
    }
  }
}

/// All Spaces at large: how many have something new, then five rows, each opening its Space.
struct PulseList: View {
  let plan: PulsePlan
  let isSample: Bool

  var body: some View {
    VStack(alignment: .leading, spacing: 12) {
      HStack(alignment: .firstTextBaseline) {
        if let title = plan.title { SaidText(title).font(.system(size: 17, weight: .bold)) }
        Spacer()
        if let subtitle = plan.subtitle { SaidText(subtitle).font(.system(size: 12)).foregroundStyle(.secondary) }
      }
      ForEach(plan.rows, id: \.id) { row in
        Link(destination: row.link.url ?? URL(string: "about:blank")!) { line(row) }
      }
      Spacer(minLength: 0)
    }
    .padding(16)
    .privacySensitive()
  }

  private func line(_ row: PulseRow) -> some View {
    HStack(spacing: 10) {
      Group {
        if let cover = row.cover { PulsePicture(photo: cover, side: 132, isSample: isSample) } else { BadgeView.color(row.color).opacity(0.4) }
      }
      .frame(width: 44, height: 44)
      .clipShape(RoundedRectangle(cornerRadius: 10))
      VStack(alignment: .leading, spacing: 1) {
        Text(row.name).font(.system(size: 14, weight: .semibold)).lineLimit(1)
        if let text = row.text { SaidText(text).font(.system(size: 12)).foregroundStyle(.secondary).lineLimit(1) }
      }
      Spacer(minLength: 0)
      if let count = row.count {
        Text(count, format: .number).font(.system(size: 12, weight: .bold)).foregroundStyle(.white)
          .padding(.horizontal, 7).frame(minWidth: 24, minHeight: 22).background(Capsule().fill(BadgeView.color(row.color)))
      }
    }
  }
}

/// Who added last: their initial in their colour.
struct PulseAvatar: View {
  let name: String
  let color: String?

  var body: some View {
    Text(String(name.prefix(1)).uppercased())
      .font(.system(size: 10, weight: .bold)).foregroundStyle(.white)
      .frame(width: 22, height: 22)
      .background(Circle().fill(BadgeView.color(color)))
  }
}

/// A photo of the shelf, or a drawn one in the gallery.
struct PulsePicture: View {
  let photo: ShelfPhoto
  let side: CGFloat
  let isSample: Bool

  var body: some View {
    if isSample {
      SampleArt(scene: photo.file.hasPrefix("snow") ? .snow : .sunset)
    } else {
      PhotoFill(photo: photo, pixels: CGSize(width: side * 3, height: side * 3), fullColor: false)
    }
  }
}

/// The lock screen: the count in a circle, a line of text, or the line above the clock. Hidden while locked where the phone's
/// settings say so.
struct PulseLock: View {
  let plan: PulsePlan
  let family: WidgetFamily

  var body: some View {
    let card = plan.space
    switch family {
    case .accessoryCircular:
      ZStack {
        AccessoryWidgetBackground()
        VStack(spacing: 0) {
          if let count = card?.count {
            Text(count, format: .number).font(.system(size: 20, weight: .bold)).minimumScaleFactor(0.5).widgetAccentable()
          } else {
            Image(systemName: plan.message == nil ? "checkmark" : "person.2").font(.system(size: 16, weight: .semibold)).widgetAccentable()
          }
          Text(card?.name ?? "").font(.system(size: 10, weight: .medium)).lineLimit(1).minimumScaleFactor(0.7).padding(.horizontal, 6)
        }
      }
      .privacySensitive()
    case .accessoryRectangular:
      VStack(alignment: .leading, spacing: 1) {
        if let card {
          Text(card.name).font(.headline).lineLimit(1).widgetAccentable()
          if let row = card.row { SaidText(row).font(.system(size: 13)).lineLimit(2) }
        } else if let message = plan.message {
          Text(Shelves.text(message.rawValue)).font(.system(size: 13)).lineLimit(3)
        }
      }
      .frame(maxWidth: .infinity, alignment: .leading)
      .privacySensitive()
    default:
      Group {
        if let inline = card?.inline { SaidText(inline) } else { Text(card?.name ?? Shelves.text("widget_pulse_title")) }
      }
      .privacySensitive()
    }
  }
}

// MARK: Sample

/// What the widget gallery shows: Family with news from Ana, as the mockup draws it.
enum PulseSample {
  static func plan(_ family: String) -> PulsePlan {
    let space = RemoteId(high: 0, low: 1)
    var photos: [ShelfPhoto] = []
    for n in 0..<4 {
      let file = n % 2 == 0 ? "sunset" : "snow"
      photos.append(ShelfPhoto(id: RemoteId(high: 0, low: UInt64(10 + n)), file: file, link: .space(space)))
    }
    let ana = ShelfContributor(id: RemoteId(high: 0, low: 2), name: "Ana", color: "red")
    let added: Int64 = Shelves.millis(Date()) - 7_200_000
    let facts = ShelfFacts(
      name: "Family", color: "blue", count: 412, cover: photos[0], newCount: 23, lastContributor: ana, lastActivityAt: added, recent: photos
    )
    let identity = WidgetSource.space(space).identity
    var shelf = Shelf(writtenAt: 0, account: "sample")
    shelf.collections = [ShelfCollection(identity: identity, name: "Family", family: .space)]
    shelf.facts[identity] = facts
    return WidgetPlanner.pulse(.space(space), family: family, shelf: .ready(shelf), now: Date())
  }
}
