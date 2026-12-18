import AppIntents
import CoreModel
import HomeWidgets
import SwiftUI
import WidgetKit

// Person (`specs/2026-12-15-native-widgets-design.md`, "6. Person"): somebody's face, name and newest photos, and a birthday
// countdown when theirs is close.

/// A person or a Space person, as the app listed them, by identity. Nothing here asks the server.
struct PersonChoice: AppEntity {
  /// `person:<id>` or `space-person:<spaceId>:<id>`.
  let id: String
  let name: String
  /// The Space's name, for somebody of a Space.
  var space: String?

  static var typeDisplayRepresentation: TypeDisplayRepresentation { TypeDisplayRepresentation(name: "person") }
  static var defaultQuery: PersonChoiceQuery { PersonChoiceQuery() }
  var displayRepresentation: DisplayRepresentation {
    DisplayRepresentation(title: "\(name)", subtitle: space.map { "\($0)" })
  }

  var source: WidgetSource { WidgetSource(identity: id) }
}

struct PersonChoiceQuery: EntityStringQuery {
  func entities(for identifiers: [String]) async throws -> [PersonChoice] {
    let known = Self.listed()
    // One that is gone stays chosen; the widget says they are not found.
    return identifiers.map { id in known.first { $0.id == id } ?? PersonChoice(id: id, name: Shelves.text("widget_person_missing")) }
  }

  /// A widget just placed shows the first person rather than a message.
  func defaultResult() async -> PersonChoice? { Self.listed().first }

  /// The viewer's own people, then each Space's, a section each.
  func suggestedEntities() async throws -> IntentItemCollection<PersonChoice> { Self.collection(Self.listed()) }

  func entities(matching string: String) async throws -> IntentItemCollection<PersonChoice> {
    let words = string.trimmingCharacters(in: .whitespaces)
    guard !words.isEmpty else { return Self.collection(Self.listed()) }
    return Self.collection(Self.listed().filter {
      $0.name.localizedStandardContains(words) || $0.space?.localizedStandardContains(words) == true
    })
  }

  static func listed() -> [PersonChoice] {
    let people = (Shelves.folder?.shelf()?.collections ?? []).filter { $0.family == .person }
    func of(_ isSpace: Bool) -> [PersonChoice] {
      people.filter { one in
        switch one.source {
        case .person: !isSpace
        case .spacePerson: isSpace
        default: false
        }
      }.map {
        PersonChoice(id: $0.identity, name: $0.name, space: isSpace ? $0.section : nil)
      }
    }
    return of(false) + of(true)
  }

  /// People, then Space people under their Space's name.
  static func collection(_ listed: [PersonChoice]) -> IntentItemCollection<PersonChoice> {
    let own = listed.filter { $0.space == nil }
    var sections = own.isEmpty ? [] : [IntentItemSection(LocalizedStringResource(stringLiteral: Shelves.text("people")), items: own.map { IntentItem($0) })]
    var spaces: [String] = []
    for one in listed { if let space = one.space, !spaces.contains(space) { spaces.append(space) } }
    for space in spaces {
      let items = listed.filter { $0.space == space }.map { IntentItem($0) }
      sections.append(IntentItemSection(LocalizedStringResource(stringLiteral: space), items: items))
    }
    return IntentItemCollection(sections: sections)
  }
}

struct PersonIntent: WidgetConfigurationIntent {
  static var title: LocalizedStringResource { "person" }
  static var description: IntentDescription { IntentDescription("widget_person_description") }

  @Parameter(title: "person")
  var person: PersonChoice?
}

struct PersonEntry: TimelineEntry {
  let date: Date
  let plan: PersonPlan?
  var family = ""
  /// The widget gallery's: drawn, never the shelf.
  var isSample = false
}

struct PersonProvider: AppIntentTimelineProvider {
  func placeholder(in context: Context) -> PersonEntry { PersonEntry(date: Date(), plan: nil, family: Shelves.name(context.family), isSample: true) }

  func snapshot(for configuration: PersonIntent, in context: Context) async -> PersonEntry {
    guard case .ready = Shelves.contents() else { return placeholder(in: context) }
    // The gallery shows the sample until the app has written this person (it does once a person widget is placed).
    guard let entry = timeline(configuration, context).entries.first, !(context.isPreview && entry.plan?.message != nil) else {
      return placeholder(in: context)
    }
    return entry
  }

  func timeline(for configuration: PersonIntent, in context: Context) async -> Timeline<PersonEntry> { timeline(configuration, context) }

  /// Now, and with a birthday up to a week ahead, the next local midnight, when another day is shown.
  private func timeline(_ configuration: PersonIntent, _ context: Context) -> Timeline<PersonEntry> {
    let now = Date(), family = Shelves.name(context.family), contents = Shelves.contents(), calendar = Calendar.autoupdatingCurrent
    let source = configuration.person?.source
    let plan = WidgetPlanner.person(source, family: family, shelf: contents, now: now, calendar: calendar)
    if let wish = plan.wish { try? Shelves.folder?.wish(wish, now: Shelves.millis(now)) }
    var entries = [PersonEntry(date: now, plan: plan, family: family)]
    var reload = plan.reload
    if let next = plan.next {
      let then = WidgetPlanner.person(source, family: family, shelf: contents, now: next, calendar: calendar)
      entries.append(PersonEntry(date: next, plan: then, family: family))
      reload = then.reload
    }
    return Timeline(entries: entries, policy: Shelves.policy(reload))
  }
}

struct PersonWidget: Widget {
  var body: some WidgetConfiguration {
    AppIntentConfiguration(kind: WidgetKinds.person, intent: PersonIntent.self, provider: PersonProvider()) { entry in
      PersonView(entry: entry).containerBackground(.background, for: .widget)
    }
    .contentMarginsDisabled()
    .supportedFamilies([.systemSmall, .systemMedium])
    .configurationDisplayName("person")
    .description("widget_person_description")
  }
}

// MARK: Drawing

struct PersonView: View {
  let entry: PersonEntry
  @Environment(\.widgetFamily) private var family

  var body: some View {
    Group {
      if let plan = entry.isSample ? PersonSample.plan(entry.family) : entry.plan {
        if let message = plan.message {
          PersonMessage(message: message)
        } else if family == .systemSmall {
          if let birthday = plan.birthday { smallBirthday(plan, birthday) } else { small(plan) }
        } else {
          medium(plan)
        }
      } else {
        MessageView(message: nil)
      }
    }
    .environment(\.locale, Shelves.locale)
    .environment(\.widgetNow, entry.date)
    // The whole widget opens the person: a photo's own link did not fire in the simulator (the mosaic's lesson).
    .widgetURL(entry.isSample ? nil : entry.plan?.link?.url)
  }

  /// The face on a blurred photo of them, the name and how many photos there are.
  private func small(_ plan: PersonPlan) -> some View {
    ZStack {
      if let backdrop = plan.backdrop, !entry.isSample {
        PhotoFill(photo: backdrop, pixels: CGSize(width: 240, height: 240), fullColor: false).blur(radius: 14).scaleEffect(1.3)
      } else {
        SampleArt(scene: .sunset).blur(radius: 14).scaleEffect(1.3)
      }
      Color.black.opacity(0.15)
      VStack(spacing: 0) {
        FaceView(file: plan.face, name: plan.name, side: 74, isSample: entry.isSample)
          .overlay(Circle().stroke(.white.opacity(0.85), lineWidth: 2))
        Text(plan.name).font(.system(size: 15, weight: .semibold)).lineLimit(1).padding(.top, 8)
        if let count = plan.countText { SaidText(count).font(.system(size: 12)).opacity(0.9).lineLimit(1) }
      }
      .foregroundStyle(.white)
      .shadow(color: .black.opacity(0.4), radius: 3, y: 1)
      .privacySensitive()
      .padding(12)
    }
  }

  /// A gift, then the face beside "Mia turns 4" and when.
  private func smallBirthday(_ plan: PersonPlan, _ birthday: PersonBirthdayText) -> some View {
    VStack(alignment: .leading, spacing: 0) {
      HStack(spacing: 6) {
        Image(systemName: "gift.fill").font(.system(size: 14, weight: .semibold))
        Text(Shelves.text("widget_person_birthday")).font(.system(size: 14, weight: .semibold)).lineLimit(1)
      }
      .foregroundStyle(.tint)
      .widgetAccentable()
      Spacer(minLength: 0)
      HStack(spacing: 10) {
        FaceView(file: plan.face, name: plan.name, side: 46, isSample: entry.isSample)
        VStack(alignment: .leading, spacing: 1) {
          if let title = birthday.title { SaidText(title).font(.system(size: 15, weight: .semibold)).lineLimit(2).minimumScaleFactor(0.8) }
          if let when = birthday.when { SaidText(when).font(.system(size: 12)).foregroundStyle(.secondary).lineLimit(1) }
        }
        .privacySensitive()
      }
    }
    .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .leading)
    .padding(14)
  }

  /// The face, the name with the birthday or the count and this week's new, and two recent photos.
  private func medium(_ plan: PersonPlan) -> some View {
    HStack(spacing: 14) {
      FaceView(file: plan.face, name: plan.name, side: 96, isSample: entry.isSample)
      VStack(alignment: .leading, spacing: 1) {
        Text(plan.name).font(.system(size: 17, weight: .semibold)).lineLimit(1)
        if let line = plan.birthday?.line ?? plan.countText {
          SaidText(line).font(.system(size: 12)).foregroundStyle(.secondary).lineLimit(2).minimumScaleFactor(0.85)
        }
        if let new = plan.newText {
          SaidText(new).font(.system(size: 12, weight: .semibold)).foregroundStyle(.tint).widgetAccentable().lineLimit(1).padding(.top, 5)
        }
      }
      .privacySensitive()
      .frame(maxWidth: .infinity, alignment: .leading)
      HStack(spacing: 6) {
        ForEach(0..<2, id: \.self) { at in
          Group {
            if entry.isSample {
              SampleArt(scene: at == 0 ? .snow : .sunset)
            } else if at < plan.photos.count {
              PhotoFill(photo: plan.photos[at], pixels: CGSize(width: 190, height: 380), fullColor: false)
            } else {
              Color.gray.opacity(0.15)
            }
          }
          .frame(width: 62)
          .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
        }
      }
      .frame(maxHeight: .infinity)
    }
    .padding(14)
  }
}

/// Their face in a circle; their initial on grey until the app has written it.
struct FaceView: View {
  let file: String?
  let name: String
  let side: CGFloat
  var isSample = false

  var body: some View {
    Group {
      if isSample {
        PersonSample.Face()
      } else if let url = file.flatMap({ Shelves.folder?.picture($0) }),
                let image = ShelfPictures.decode(url, target: CGSize(width: side * 3, height: side * 3)) {
        Image(decorative: image, scale: 1).resizable().widgetAccentedRenderingMode(.accentedDesaturated).scaledToFill()
      } else {
        ZStack {
          Color.gray.opacity(0.35)
          Text(name.prefix(1).uppercased()).font(.system(size: side * 0.42, weight: .semibold)).foregroundStyle(.white)
        }
      }
    }
    .frame(width: side, height: side)
    .clipShape(Circle())
    .privacySensitive()
  }
}

/// What is the matter: not found, not written yet, or no photos.
struct PersonMessage: View {
  let message: WidgetMessage

  var body: some View {
    VStack(spacing: 8) {
      Image(systemName: "person.crop.circle").font(.title2).widgetAccentable()
      Text(Shelves.text(message.rawValue)).font(.footnote).multilineTextAlignment(.center).foregroundStyle(.secondary).minimumScaleFactor(0.6)
    }
    .padding()
  }
}

// MARK: Sample

/// What the widget gallery shows: Mia, whose birthday is on Saturday, as the mockup draws her.
enum PersonSample {
  static func plan(_ family: String) -> PersonPlan {
    let person = RemoteId(high: 0, low: 1), identity = WidgetSource.person(person).identity
    let photos = (0..<2).map { n in ShelfPhoto(id: RemoteId(high: 0, low: UInt64(10 + n)), file: "sample", link: .photo(person)) }
    var calendar = Calendar.autoupdatingCurrent
    calendar.locale = Shelves.locale
    let now = Date()
    // Four in three days.
    let birthday = calendar.date(byAdding: .day, value: 3, to: now) ?? now
    let parts = calendar.dateComponents([.year, .month, .day], from: birthday)
    let birthDate = String(format: "%04d-%02d-%02d", (parts.year ?? 2027) - 4, parts.month ?? 1, parts.day ?? 1)
    var shelf = Shelf(writtenAt: 0, account: "sample")
    shelf.collections = [ShelfCollection(identity: identity, name: "Mia", family: .person)]
    shelf.facts[identity] = ShelfFacts(name: "Mia", count: 342, recent: photos, birthDate: birthDate, addedThisWeek: 12)
    return WidgetPlanner.person(.person(person), family: family, shelf: .ready(shelf), now: now, calendar: calendar)
  }

  /// A drawn face: hair, skin and a shirt on a warm ground, the mockup's Mia.
  struct Face: View {
    var body: some View {
      GeometryReader { box in
        let s = box.size.width
        ZStack {
          LinearGradient(colors: [Color(red: 1, green: 0.91, blue: 0.84), Color(red: 0.96, green: 0.79, blue: 0.69)], startPoint: .top, endPoint: .bottom)
          Ellipse().fill(Color(red: 0.31, green: 0.51, blue: 0.95)).frame(width: s * 0.8, height: s * 0.5).offset(y: s * 0.45)
          Circle().fill(Color(red: 0.91, green: 0.71, blue: 0.56)).frame(width: s * 0.36).offset(y: -s * 0.02)
          Ellipse().fill(Color(red: 0.42, green: 0.24, blue: 0.15)).frame(width: s * 0.4, height: s * 0.2).offset(y: -s * 0.16)
        }
      }
    }
  }
}
