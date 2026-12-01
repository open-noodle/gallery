#if canImport(UIKit)
import CoreAPI
import CoreModel
import GalleryStrings
import Observation
import SwiftUI
import UITimeline

/// A part of the details another slice brings: people (22), tags, rating, editing (23), a map (24).
public struct ViewerDetailsSection: Identifiable {
  public let id: String
  /// Sections come in this order; the date is 0, place 100, description 200, camera 300, file 400, where it is 500.
  public let order: Int
  public let content: @MainActor (ViewerRow, PhotoFacts?) -> AnyView

  public init(_ id: String, order: Int, content: @escaping @MainActor (ViewerRow, PhotoFacts?) -> AnyView) {
    self.id = id
    self.order = order
    self.content = content
  }
}

/// What the details are of.
@MainActor @Observable final class DetailsModel {
  private(set) var row: ViewerRow?
  private(set) var facts: PhotoFacts?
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
  let side: Bool
  let close: () -> Void

  private struct Part: Identifiable {
    let id: String
    let order: Int
    let view: AnyView
  }

  var body: some View {
    List {
      if let row = model.row { ForEach(parts(row, model.facts)) { $0.view } }
    }
    .scrollContentBackground(.hidden)
    .contentMargins(.top, 22)
    .background(Color(.systemGroupedBackground))
    .overlay(alignment: .top) {
      if !side { Capsule().fill(.tertiary).frame(width: 36, height: 5).padding(.top, 7).accessibilityHidden(true) }
    }
    .clipShape(.rect(topLeadingRadius: 32, topTrailingRadius: side ? 0 : 32, style: .continuous))
    .ignoresSafeArea()
    .accessibilityAction(.escape, close)
  }

  private func parts(_ row: ViewerRow, _ f: PhotoFacts?) -> [Part] {
    let s = text.strings, moment = DetailsText.moment(row, f)
    var all: [Part] = more.map { section in Part(id: section.id, order: section.order, view: section.content(row, f)) }
    func add(_ id: String, _ order: Int, _ view: some View) { all.append(Part(id: id, order: order, view: AnyView(view))) }
    add(
      "when", 0,
      Section {
        VStack(alignment: .leading, spacing: 4) {
          Text(text.date(moment)).font(.title3.weight(.bold)).accessibilityAddTraits(.isHeader)
          if let f, let place = DetailsText.place(f) { Text(place).foregroundStyle(.secondary) }
          if let f, let at = text.coordinates(f) { Text(at).font(.footnote).foregroundStyle(.secondary) }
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
    return all.sorted { ($0.order, $0.id) < ($1.order, $1.id) }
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
  }
}
#endif
