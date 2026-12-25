#if canImport(UIKit)
import CoreAPI
import CoreModel
import GalleryStrings
import Observation
import SwiftUI
import UIDesign
import UIKit
import UITimeline

/// A part of the details another slice brings: people, tags, rating, editing, a map.
public struct ViewerDetailsSection: Identifiable {
  public let id: String
  /// Sections come in this order; the date is 0, place 100, description 200, camera 300, file 400, where it is 500.
  public let order: Int
  public let content: @MainActor (ViewerRow, PhotoDetails?) -> AnyView
  /// Told of each photo whose details open, before anything of the section is drawn: a section that draws nothing until it
  /// has read something gets no other chance to read it.
  public let shown: (@MainActor (ViewerRow) -> Void)?

  public init(
    _ id: String, order: Int, shown: (@MainActor (ViewerRow) -> Void)? = nil,
    content: @escaping @MainActor (ViewerRow, PhotoDetails?) -> AnyView
  ) {
    self.id = id
    self.order = order
    self.shown = shown
    self.content = content
  }
}

/// A button beside a line of the details, such as the pencil of the date. Disabled offline, saying so.
public struct ViewerDetailsButton {
  public let isEnabled: Bool
  public let note: String?
  public let perform: @MainActor () -> Void

  public init(isEnabled: Bool, note: String?, perform: @escaping @MainActor () -> Void) {
    self.isEnabled = isEnabled
    self.note = note
    self.perform = perform
  }
}

/// What the details are of.
@MainActor @Observable final class DetailsModel {
  private(set) var row: ViewerRow?
  private(set) var facts: PhotoDetails?
  @ObservationIgnored private let library: any ViewerLibrary
  @ObservationIgnored private var task: Task<Void, Never>?
  /// Told when the facts of the photo in front came.
  @ObservationIgnored var onFacts: () -> Void = {}

  init(_ library: any ViewerLibrary) { self.library = library }

  func show(_ new: ViewerRow?) {
    let same = new?.ref.row == row?.ref.row && new?.ref.remote == row?.ref.remote
    guard new != row else { return }
    row = new
    if !same { facts = nil }
    task?.cancel()
    guard let key = new?.ref.row else { return }
    let library = library
    task = Task { [weak self] in
      let read = (try? await library.facts(key)) ?? nil
      guard let self, !Task.isCancelled, row?.ref.row == key else { return }
      if let read { facts = read }
      onFacts()
    }
  }
}

struct DetailsView: View {
  let model: DetailsModel
  let text: DetailsText
  let more: [ViewerDetailsSection]
  var editDate: (@MainActor (ViewerRow, PhotoDetails?) -> ViewerDetailsButton?)?
  var shown: (@MainActor (ViewerRow) -> Void)?
  var room = DetailsRoom()
  /// Told how the list lies, whenever that is another.
  var changed: (DetailsExtent) -> Void = { _ in }
  let close: () -> Void

  private struct Part: Identifiable {
    /// A list is used again for another photo: its fields are then others, with nothing in them that was written for this one.
    struct ID: Hashable {
      let row: RowKey
      let name: String
    }

    let id: ID
    let order: Int
    let view: AnyView
  }

  var body: some View {
    List {
      if let row = model.row { ForEach(parts(row, model.facts)) { $0.view } }
    }
    .task(id: model.row?.ref.remote) {
      guard let row = model.row else { return }
      shown?(row)
      for section in more { section.shown?(row) }
    }
    // A pull down puts the keyboard of a field away, which saves what was written.
    .scrollDismissesKeyboard(.interactively)
    // Its ground is drawn beneath it (`DetailsGround`): the picture is seen through the room above.
    .scrollContentBackground(.hidden)
    .contentMargins(.top, room.top, for: .scrollContent)
    .contentMargins(.bottom, room.bottom, for: .scrollContent)
    .scrollIndicators(.hidden)
    .onScrollGeometryChange(for: DetailsExtent.self) {
      DetailsExtent(above: Double($0.contentInsets.top), content: Double($0.contentSize.height))
    } action: { _, now in
      changed(now)
    }
    // Inside the list, so that a swipe beside the rows scrolls it too.
    .safeAreaPadding(.leading, room.leading)
    .safeAreaPadding(.trailing, room.trailing)
    // What is free around it is the page's to say, that for the keyboard as well.
    .ignoresSafeArea()
    .accessibilityAction(.escape, close)
  }

  private func parts(_ row: ViewerRow, _ f: PhotoDetails?) -> [Part] {
    let s = text.strings, moment = DetailsText.moment(row, f)
    func id(_ name: String) -> Part.ID { Part.ID(row: row.ref.row, name: name) }
    var all: [Part] = more.map { section in Part(id: id(section.id), order: section.order, view: section.content(row, f)) }
    // A section of another slice with the id of one of these takes its place.
    let taken = Set(more.map(\.id))
    func add(_ name: String, _ order: Int, _ view: some View) {
      if !taken.contains(name) { all.append(Part(id: id(name), order: order, view: AnyView(view))) }
    }
    let pencil = editDate?(row, f)
    add(
      "when", 0,
      Section {
        VStack(alignment: .leading, spacing: 4) {
          HStack(alignment: .firstTextBaseline) {
            Text(text.date(moment)).font(.title3.weight(.bold)).accessibilityAddTraits(.isHeader).copies(text.date(moment), s)
              .accessibilityIdentifier("details-day")
            if let pencil {
              Spacer(minLength: 8)
              Button(action: pencil.perform) { Image(systemName: "pencil") }
                .buttonStyle(.borderless).disabled(!pencil.isEnabled)
                .accessibilityLabel(s(S.edit_date_and_time))
                .accessibilityValue(pencil.note ?? "")
            }
          }
          if let note = pencil?.note { Text(note).font(.footnote).foregroundStyle(.secondary) }
          if let f, let place = DetailsText.place(f) { Text(place).foregroundStyle(.secondary).copies(place, s) }
          if let f, let at = text.coordinates(f) { Text(at).font(.footnote).foregroundStyle(.secondary).copies(at, s) }
          if let name = f?.ownerName {
            Text(s(S.shared_by_user, ["user": .text(name)])).font(.footnote).foregroundStyle(.secondary)
          }
        }
      })
    if let words = f?.description, !words.isEmpty { add("description", 200, Section { Text(words).textSelection(.enabled) }) }
    add(
      "details", 300,
      Section(s(S.details)) {
        if let f {
          let camera = DetailsText.camera(f.make, f.model), exposure = text.exposure(f), lens = text.lens(f)
          if let camera { line("camera", camera, exposure) } else if !exposure.isEmpty { line("camera", exposure, "") }
          if let name = f.lens, !name.isEmpty {
            line("camera.aperture", name, lens)
          } else if !lens.isEmpty {
            line("camera.aperture", lens, "")
          }
        }
        line(row.isVideo ? "video" : "photo", row.name, text.file(row, f))
        line(
          row.ref.remote != nil ? "checkmark.icloud" : "icloud.slash",
          s(row.ref.remote != nil ? S.viewer_backed_up : S.viewer_not_backed_up),
          s(row.isInCloud ? S.viewer_in_icloud : row.ref.device != nil ? S.viewer_also_here : S.viewer_not_here))
      })
    return all.sorted { ($0.order, $0.id.name) < ($1.order, $1.id.name) }
  }

  private func line(_ icon: String, _ a: String, _ b: String) -> some View {
    HStack(spacing: 14) {
      Image(systemName: icon).frame(width: 26).foregroundStyle(.tint).accessibilityHidden(true)
      VStack(alignment: .leading) {
        Text(a).font(.body.weight(.medium))
        if !b.isEmpty { Text(b).font(.footnote).foregroundStyle(.secondary) }
      }
    }
    .accessibilityElement(children: .combine)
    .copies(b.isEmpty ? a : a + "\n" + b, text.strings)
  }
}

extension View {
  /// A long press copies what it says (`sheet_tile.widget.dart`).
  func copies(_ value: String, _ s: Strings) -> some View {
    contextMenu { Button(s(S.copy_to_clipboard), systemImage: "doc.on.doc") { UIPasteboard.general.string = value } }
  }
}
#endif
