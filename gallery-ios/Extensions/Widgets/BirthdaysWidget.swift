import AppIntents
import CoreModel
import HomeWidgets
import SwiftUI
import WidgetKit

// Birthdays (`specs/2026-12-15-native-widgets-design.md`, "7. Birthdays"): whose birthday is today or tomorrow, and on a quiet
// day who is next, from the people the People page shows.

/// Everyone, the favourites, or one Space's people, as the app listed the Spaces. Nothing here asks the server.
struct BirthdaySourceEntity: AppEntity {
  static let everyone = WidgetSource.birthdays(nil).identity
  static let favorites = WidgetSource.birthdays(.favorites).identity

  /// `birthdays`, `birthdays:favorites` or `birthdays:space:<id>`.
  let id: String
  let name: String

  static var typeDisplayRepresentation: TypeDisplayRepresentation { TypeDisplayRepresentation(name: "widget_birthdays_title") }
  static var defaultQuery: BirthdaySourceQuery { BirthdaySourceQuery() }
  var displayRepresentation: DisplayRepresentation { DisplayRepresentation(title: "\(name)") }

  var source: WidgetSource { WidgetSource(identity: id) }
}

struct BirthdaySourceQuery: EntityStringQuery {
  func entities(for identifiers: [String]) async throws -> [BirthdaySourceEntity] {
    let known = Self.whole() + Self.spaces()
    // One that is gone stays chosen; the widget says it is not found.
    return identifiers.map { id in known.first { $0.id == id } ?? BirthdaySourceEntity(id: id, name: Shelves.text("widget_space_missing")) }
  }

  /// Unset is everyone.
  func defaultResult() async -> BirthdaySourceEntity? { Self.whole().first }

  /// Everyone and the favourites, then each Space.
  func suggestedEntities() async throws -> IntentItemCollection<BirthdaySourceEntity> { Self.collection(Self.whole(), Self.spaces()) }

  func entities(matching string: String) async throws -> IntentItemCollection<BirthdaySourceEntity> {
    let words = string.trimmingCharacters(in: .whitespaces)
    guard !words.isEmpty else { return Self.collection(Self.whole(), Self.spaces()) }
    let match = { (one: BirthdaySourceEntity) in one.name.localizedStandardContains(words) }
    return Self.collection(Self.whole().filter(match), Self.spaces().filter(match))
  }

  static func whole() -> [BirthdaySourceEntity] {
    [
      BirthdaySourceEntity(id: BirthdaySourceEntity.everyone, name: Shelves.text("widget_birthdays_everyone")),
      BirthdaySourceEntity(id: BirthdaySourceEntity.favorites, name: Shelves.text("favorites")),
    ]
  }

  static func spaces() -> [BirthdaySourceEntity] {
    (Shelves.folder?.shelf()?.collections ?? []).compactMap { one in
      guard case let .space(id) = one.source else { return nil }
      return BirthdaySourceEntity(id: WidgetSource.birthdays(.space(id)).identity, name: one.name)
    }
  }

  static func collection(_ whole: [BirthdaySourceEntity], _ spaces: [BirthdaySourceEntity]) -> IntentItemCollection<BirthdaySourceEntity> {
    var sections: [IntentItemSection<BirthdaySourceEntity>] = []
    if !whole.isEmpty { sections.append(IntentItemSection(items: whole.map { IntentItem($0) })) }
    if !spaces.isEmpty {
      sections.append(IntentItemSection(LocalizedStringResource(stringLiteral: Shelves.text("spaces")), items: spaces.map { IntentItem($0) }))
    }
    return IntentItemCollection(sections: sections)
  }
}

struct BirthdaysIntent: WidgetConfigurationIntent {
  static var title: LocalizedStringResource { "widget_birthdays_title" }
  static var description: IntentDescription { IntentDescription("widget_birthdays_description") }

  @Parameter(title: "people")
  var people: BirthdaySourceEntity?
}

struct BirthdaysEntry: TimelineEntry {
  let date: Date
  let plan: BirthdaysPlan?
  var family = ""
  /// The widget gallery's: drawn, never the shelf.
  var isSample = false

  var relevance: TimelineEntryRelevance? { plan?.relevance.map { TimelineEntryRelevance(score: $0) } }
}

struct BirthdaysProvider: AppIntentTimelineProvider {
  /// Midnights planned ahead: the shelf holds the next birthdays, so a week passes without the app.
  static let days = 7

  func placeholder(in context: Context) -> BirthdaysEntry {
    BirthdaysEntry(date: Date(), plan: nil, family: Shelves.name(context.family), isSample: true)
  }

  func snapshot(for configuration: BirthdaysIntent, in context: Context) async -> BirthdaysEntry {
    guard case .ready = Shelves.contents() else { return placeholder(in: context) }
    // The gallery shows the sample until the app has written birthdays (it does once the widget is placed).
    guard let entry = timeline(configuration, context).entries.first, !(context.isPreview && entry.plan?.message != nil) else {
      return placeholder(in: context)
    }
    return entry
  }

  func timeline(for configuration: BirthdaysIntent, in context: Context) async -> Timeline<BirthdaysEntry> { timeline(configuration, context) }

  /// Now, then each local midnight for a week: another day is shown, and a birthday today raises it.
  private func timeline(_ configuration: BirthdaysIntent, _ context: Context) -> Timeline<BirthdaysEntry> {
    let now = Date(), family = Shelves.name(context.family), contents = Shelves.contents(), calendar = Calendar.autoupdatingCurrent
    let source = configuration.people?.source
    var plan = WidgetPlanner.birthdays(source, family: family, shelf: contents, now: now, calendar: calendar)
    if let wish = plan.wish { try? Shelves.folder?.wish(wish, now: Shelves.millis(now)) }
    var entries = [BirthdaysEntry(date: now, plan: plan, family: family)]
    for _ in 0..<Self.days {
      guard let next = plan.next else { break }
      plan = WidgetPlanner.birthdays(source, family: family, shelf: contents, now: next, calendar: calendar)
      entries.append(BirthdaysEntry(date: next, plan: plan, family: family))
    }
    return Timeline(entries: entries, policy: Shelves.policy(plan.reload))
  }
}

struct BirthdaysWidget: Widget {
  var body: some WidgetConfiguration {
    AppIntentConfiguration(kind: WidgetKinds.birthdays, intent: BirthdaysIntent.self, provider: BirthdaysProvider()) { entry in
      BirthdaysView(entry: entry).containerBackground(.background, for: .widget)
    }
    .contentMarginsDisabled()
    .supportedFamilies([.systemSmall, .systemMedium, .systemLarge, .accessoryRectangular, .accessoryInline])
    .configurationDisplayName("widget_birthdays_title")
    .description("widget_birthdays_description")
  }
}

// MARK: Drawing

struct BirthdaysView: View {
  let entry: BirthdaysEntry
  @Environment(\.widgetFamily) private var family

  var body: some View {
    Group {
      if let plan = entry.isSample ? BirthdaysSample.plan(entry.family) : entry.plan {
        content(plan)
      } else {
        MessageView(message: nil)
      }
    }
    .environment(\.locale, Shelves.locale)
    .environment(\.widgetNow, entry.date)
  }

  @ViewBuilder
  private func content(_ plan: BirthdaysPlan) -> some View {
    let link = entry.isSample ? nil : plan.link?.url
    if let message = plan.message {
      BirthdaysMessage(message: message, family: family)
    } else {
      switch family {
      case .accessoryRectangular, .accessoryInline: BirthdaysLock(plan: plan, family: family).widgetURL(link)
      // One person: the tap opens them, as their row would.
      case .systemSmall: small(plan).widgetURL(entry.isSample ? nil : (plan.rows.first?.link.url ?? link))
      case .systemMedium: medium(plan).widgetURL(link)
      default: large(plan).widgetURL(link)
      }
    }
  }

  /// A gift and the header: the accent's on a day with a birthday, muted on a quiet one.
  private func header(_ plan: BirthdaysPlan) -> some View {
    HStack(spacing: 6) {
      Image(systemName: "gift.fill").font(.system(size: 14, weight: .semibold))
      if let header = plan.header { SaidText(header).font(.system(size: 14, weight: .semibold)).lineLimit(1) }
    }
    .foregroundStyle(plan.quiet ? AnyShapeStyle(.secondary) : AnyShapeStyle(.tint))
    .widgetAccentable()
  }

  /// Today: the face, "Mia turns 4", "and Tom tomorrow". A quiet day: "None today or tomorrow" and who is next.
  private func small(_ plan: BirthdaysPlan) -> some View {
    VStack(alignment: .leading, spacing: 0) {
      header(plan)
      Spacer(minLength: 0)
      if let first = plan.rows.first {
        FaceView(file: first.face, name: first.name, side: 52, isSample: entry.isSample)
        SaidText(first.title).font(.system(size: 15, weight: .semibold)).lineLimit(2).minimumScaleFactor(0.8).padding(.top, 8)
          .privacySensitive()
        if let detail = plan.detail { SaidText(detail).font(.system(size: 12)).foregroundStyle(.secondary).lineLimit(1).privacySensitive() }
      } else {
        if let title = plan.title { SaidText(title).font(.system(size: 15, weight: .semibold)).lineLimit(3).minimumScaleFactor(0.8) }
        if let detail = plan.detail {
          SaidText(detail).font(.system(size: 12)).foregroundStyle(.secondary).lineLimit(2).padding(.top, 6).privacySensitive()
        }
      }
    }
    .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .leading)
    .padding(14)
  }

  /// The date top-right, today's and tomorrow's as rows; a quiet day says so above the next two.
  private func medium(_ plan: BirthdaysPlan) -> some View {
    VStack(alignment: .leading, spacing: 0) {
      HStack {
        header(plan)
        Spacer(minLength: 8)
        if let today = plan.today {
          Text(verbatim: Said.date(Shelves.millis(today), weekday: true)).font(.system(size: 12)).foregroundStyle(.secondary).lineLimit(1)
        }
      }
      .padding(.bottom, 10)
      if let title = plan.title {
        SaidText(title).font(.system(size: 13, weight: .semibold)).lineLimit(1).padding(.bottom, plan.rows.isEmpty ? 0 : 8)
      }
      VStack(alignment: .leading, spacing: 8) {
        ForEach(plan.rows, id: \.identity) { row in BirthdayRowView(row: row, side: 34, isSample: entry.isSample) }
      }
      if let more = plan.more { SaidText(more).font(.system(size: 12)).foregroundStyle(.secondary).padding(.top, 6) }
      Spacer(minLength: 0)
    }
    .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
    .padding(14)
  }

  /// "Birthdays", "Next 30 days", and up to six rows.
  private func large(_ plan: BirthdaysPlan) -> some View {
    VStack(alignment: .leading, spacing: 0) {
      HStack {
        if let header = plan.header { SaidText(header).font(.system(size: 17, weight: .semibold)).lineLimit(1) }
        Spacer(minLength: 8)
        if let subtitle = plan.subtitle { SaidText(subtitle).font(.system(size: 12)).foregroundStyle(.secondary).lineLimit(1) }
      }
      .padding(.bottom, 12)
      if let title = plan.title { SaidText(title).font(.system(size: 14)).foregroundStyle(.secondary) }
      VStack(alignment: .leading, spacing: 12) {
        ForEach(plan.rows, id: \.identity) { row in BirthdayRowView(row: row, side: 40, isSample: entry.isSample) }
      }
      Spacer(minLength: 0)
    }
    .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
    .padding(16)
  }
}

/// A face, "Mia turns 4", the Space or the day it falls on, and a Today or Tomorrow badge. It opens the person.
struct BirthdayRowView: View {
  let row: BirthdayRow
  let side: CGFloat
  var isSample = false

  var body: some View {
    let content = HStack(spacing: 10) {
      FaceView(file: row.face, name: row.name, side: side, isSample: isSample)
      VStack(alignment: .leading, spacing: 1) {
        SaidText(row.title).font(.system(size: 14, weight: .semibold)).lineLimit(1)
        if let detail { Text(verbatim: detail).font(.system(size: 12)).foregroundStyle(.secondary).lineLimit(1) }
      }
      .privacySensitive()
      Spacer(minLength: 4)
      if let when = row.when {
        SaidText(WidgetSaying(when == .today ? "widget_birthdays_today" : "widget_birthdays_tomorrow"))
          .font(.system(size: 11, weight: .semibold))
          .foregroundStyle(.white)
          .padding(.horizontal, 8)
          .padding(.vertical, 3)
          .background(Capsule().fill(BadgeView.color(when == .today ? "red" : "blue")))
          .widgetAccentable()
      }
    }
    if !isSample, let url = row.link.url { Link(destination: url) { content } } else { content }
  }

  /// The Space for today's and tomorrow's; further ahead the day, "Tue 22 Dec · Family".
  private var detail: String? {
    let day = row.when == nil ? Said.date(Int64((row.day.timeIntervalSince1970 * 1000).rounded()), weekday: true) : nil
    let parts = [day, row.spaceName].compactMap(\.self)
    return parts.isEmpty ? nil : parts.joined(separator: " · ")
  }
}

/// The lock screen: the first birthday and who else, or who is next; monochrome, without faces, hidden while locked where the
/// phone's settings say so.
struct BirthdaysLock: View {
  let plan: BirthdaysPlan
  let family: WidgetFamily

  var body: some View {
    switch family {
    case .accessoryRectangular:
      VStack(alignment: .leading, spacing: 1) {
        HStack(spacing: 4) {
          Image(systemName: "gift.fill").font(.system(size: 12, weight: .semibold))
          if let title = plan.title { SaidText(title).font(.headline).lineLimit(1).minimumScaleFactor(0.8) }
        }
        .widgetAccentable()
        .privacySensitive()
        if let detail = plan.detail { SaidText(detail).font(.system(size: 13)).lineLimit(1).privacySensitive() }
        if let header = plan.header { SaidText(header).font(.system(size: 12)).foregroundStyle(.secondary).lineLimit(1) }
      }
      .frame(maxWidth: .infinity, alignment: .leading)
    default:
      HStack(spacing: 4) {
        Image(systemName: "gift.fill")
        if let inline = plan.inline { SaidText(inline) }
      }
      .privacySensitive()
    }
  }
}

/// What is the matter: not written yet, not found, signed out.
struct BirthdaysMessage: View {
  let message: WidgetMessage
  let family: WidgetFamily

  var body: some View {
    switch family {
    case .accessoryInline: Text(Shelves.text(message.rawValue))
    case .accessoryRectangular: Text(Shelves.text(message.rawValue)).font(.system(size: 13)).lineLimit(3)
    default:
      VStack(spacing: 8) {
        Image(systemName: "gift").font(.title2).widgetAccentable()
        Text(Shelves.text(message.rawValue)).font(.footnote).multilineTextAlignment(.center).foregroundStyle(.secondary).minimumScaleFactor(0.6)
      }
      .padding()
    }
  }
}

// MARK: Sample

/// What the widget gallery shows: Mia turns 4 today and Tom tomorrow, then Ana, Rex, Grandma and Leo, as the mockup draws them.
enum BirthdaysSample {
  static func plan(_ family: String) -> BirthdaysPlan {
    var calendar = Calendar.autoupdatingCurrent
    calendar.locale = Shelves.locale
    let now = Date()
    func born(_ days: Int, age: Int) -> String {
      let day = calendar.date(byAdding: .day, value: days, to: now) ?? now
      let parts = calendar.dateComponents([.year, .month, .day], from: day)
      return String(format: "%04d-%02d-%02d", (parts.year ?? 2027) - age, parts.month ?? 1, parts.day ?? 1)
    }
    let familySpace = RemoteId(high: 0, low: 100)
    func one(_ n: UInt64, _ name: String, _ days: Int, _ age: Int, space: Bool = false, pet: Bool = false) -> ShelfBirthday {
      let person = RemoteId(high: 0, low: n)
      let identity = space ? WidgetSource.spacePerson(space: familySpace, person: person).identity : WidgetSource.person(person).identity
      return ShelfBirthday(
        identity: identity, name: name, birthDate: born(days, age: age), spaceName: space ? "Family" : nil, isPet: pet ? true : nil
      )
    }
    var shelf = Shelf(writtenAt: 0, account: "sample")
    shelf.birthdays[WidgetSource.birthdays(nil).identity] = [
      one(1, "Mia", 0, 4, space: true), one(2, "Tom", 1, 35), one(3, "Ana", 7, 38), one(4, "Rex", 13, 8, pet: true),
      one(5, "Grandma", 18, 80, space: true), one(6, "Leo", 30, 7),
    ]
    return WidgetPlanner.birthdays(.birthdays(nil), family: family, shelf: .ready(shelf), now: now, calendar: calendar)
  }
}
