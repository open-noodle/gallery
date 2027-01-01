#if canImport(UIKit)
import CoreAPI
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign
import UIKit

// MARK: date and time

/// The clock where the photo was taken, and that place's zone. Closes when the server took it; a refusal keeps it open, and the
/// photos as they were.
struct DateSheet: View {
  let edits: PhotoEdits
  let rows: [ViewerRow]
  let start: TakenAt
  var done: @MainActor () -> Void = {}
  @State private var wall = Date()
  @State private var offset = 0
  @State private var zone = ""
  @State private var busy = false
  @Environment(\.strings) private var strings

  /// The wall clock is kept as if it were UTC, so that no zone of this device moves it.
  private static var utc: Calendar {
    var c = Calendar(identifier: .gregorian)
    c.timeZone = .gmt
    return c
  }

  var body: some View {
    NavigationStack {
      Form {
        DatePicker(strings(S.date_and_time), selection: $wall).environment(\.timeZone, .gmt).disabled(busy)
        Picker(strings(S.timezone), selection: $zone) {
          ForEach(ZoneChoice.all(at: wall)) { z in Text(z.label).tag(z.id) }
        }
        .pickerStyle(.navigationLink)
        .disabled(busy)
        .onChange(of: zone) { _, id in offset = ZoneChoice.offset(id, at: wall) ?? offset }
        if edits.services.isOffline() { Notice(strings(S.offline), .note) }
      }
      .pageColor()
      .navigationTitle(strings(S.edit_date_and_time))
      .inlineTitle()
      .toolbar {
        CancelButton { edits.dismiss() }
        ConfirmButton(strings(S.save), isEnabled: !edits.services.isOffline(), isBusy: busy, action: save)
      }
    }
    .onAppear {
      let c = DateComponents(year: start.year, month: start.month, day: start.day, hour: start.hour, minute: start.minute)
      wall = Self.utc.date(from: c) ?? Date()
      offset = start.offset
      zone = ZoneChoice.matching(start.offset, at: wall)
    }
  }

  private func save() {
    let c = Self.utc.dateComponents([.year, .month, .day, .hour, .minute], from: wall)
    let at = TakenAt(
      year: c.year ?? start.year, month: c.month ?? start.month, day: c.day ?? start.day, hour: c.hour ?? 0, minute: c.minute ?? 0,
      offset: offset)
    busy = true
    Task {
      let took = await edits.setTakenAt(rows, at)
      busy = false
      if took {
        edits.dismiss()
        done()
      }
    }
  }
}

/// A zone of the system's list, by offset then name, as Flutter's picker lists them.
struct ZoneChoice: Identifiable, Hashable {
  let id: String
  let label: String
  let offset: Int

  static func all(at date: Date) -> [ZoneChoice] {
    TimeZone.knownTimeZoneIdentifiers.compactMap { id in
      guard let z = TimeZone(identifier: id) else { return nil }
      let s = z.secondsFromGMT(for: date)
      return ZoneChoice(id: id, label: "\(id) (\(Self.offsetText(s)))", offset: s)
    }
    .sorted { ($0.offset, $0.id) < ($1.offset, $1.id) }
  }

  static func offset(_ id: String, at date: Date) -> Int? { TimeZone(identifier: id)?.secondsFromGMT(for: date) }

  /// The first zone with this offset, else UTC (`date_time_picker.dart`).
  static func matching(_ offset: Int, at date: Date) -> String {
    all(at: date).first { $0.offset == offset }?.id ?? "UTC"
  }

  static func offsetText(_ s: Int) -> String {
    let m = abs(s) / 60
    func two(_ n: Int) -> String { n < 10 ? "0\(n)" : "\(n)" }
    return (s < 0 ? "-" : "+") + two(m / 60) + ":" + two(m % 60)
  }
}

// MARK: tags

/// The user's tags, searchable, several at once; a name nobody has can be created. Applied when Done is pressed.
struct TagPicker: View {
  let edits: PhotoEdits
  /// Nil while they are read.
  let tags: @MainActor () -> [PhotoTag]?
  /// Whether it was done.
  let take: @MainActor (_ chosen: [PhotoTag], _ new: [String]) async -> Bool
  let done: @MainActor () -> Void
  @State private var query = ""
  @State private var chosen: Set<PhotoTag> = []
  @State private var new: [String] = []
  @State private var busy = false
  @Environment(\.strings) private var strings

  var body: some View {
    let found = tagChoices(tags() ?? [], query: query)
    NavigationStack {
      List {
        if found.canCreate && !new.contains(query.trimmingCharacters(in: .whitespaces)) {
          Button {
            new.append(query.trimmingCharacters(in: .whitespaces))
            query = ""
          } label: {
            Label(strings(S.tag_create_named, ["name": .text(query.trimmingCharacters(in: .whitespaces))]), systemImage: "plus")
          }
        }
        ForEach(new, id: \.self) { name in
          Label(name, systemImage: "checkmark.circle.fill").foregroundStyle(.tint)
            .onTapGesture { new.removeAll { $0 == name } }
            .accessibilityAddTraits([.isButton, .isSelected])
        }
        if tags() == nil {
          ProgressView().frame(maxWidth: .infinity)
        }
        ForEach(found.tags) { tag in
          Button {
            if chosen.contains(tag) { chosen.remove(tag) } else { chosen.insert(tag) }
          } label: {
            HStack {
              Text(tag.value).foregroundStyle(.primary)
              Spacer()
              if chosen.contains(tag) { Image(systemName: "checkmark").foregroundStyle(.tint) }
            }
          }
          .accessibilityAddTraits(chosen.contains(tag) ? [.isSelected] : [])
        }
      }
      .searchable(text: $query, placement: .navigationBarDrawer(displayMode: .always), prompt: strings(S.search_tags))
      .pageColor()
      .navigationTitle(strings(S.add_tag))
      .inlineTitle()
      .toolbar {
        CancelButton { edits.dismiss() }
        ConfirmButton(isEnabled: !(chosen.isEmpty && new.isEmpty), isBusy: busy, action: apply)
      }
    }
  }

  private func apply() {
    busy = true
    Task {
      let took = await take(Array(chosen), new)
      busy = false
      if took {
        edits.dismiss()
        done()
      }
    }
  }
}

// MARK: troubleshooting

/// What is known of a photo here and on the server, as Flutter's page lists it; a long press copies a value.
struct TroubleshootPage: View {
  let source: any TroubleshootSource
  let ref: AssetRef
  let close: () -> Void
  @State private var facts: TroubleshootFacts?
  @Environment(\.strings) private var strings

  var body: some View {
    NavigationStack {
      List {
        if let facts {
          ForEach(Array(facts.lines.enumerated()), id: \.offset) { _, line in
            VStack(alignment: .leading, spacing: 2) {
              Text(line.0).font(.footnote).foregroundStyle(.secondary)
              Text(line.1 ?? "—").font(.body.monospaced()).textSelection(.enabled)
            }
            .accessibilityElement(children: .combine)
            .contextMenu {
              if let value = line.1 {
                Button(strings(S.copy_to_clipboard), systemImage: "doc.on.doc") { UIPasteboard.general.string = value }
              }
            }
          }
        } else {
          ProgressView().frame(maxWidth: .infinity)
        }
      }
      .pageColor()
      .navigationTitle(strings(S.asset_troubleshoot))
      .inlineTitle()
      .toolbar { ConfirmButton(action: close) }
    }
    .task { facts = (try? await source.facts(ref)) ?? TroubleshootFacts() }
  }
}
#endif
