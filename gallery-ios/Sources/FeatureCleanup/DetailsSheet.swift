import CoreModel
import Foundation
import GalleryStrings
import Observation

/// A photo's details: what its card knows at once, the server's two calls filled in after (`cleanup_details_sheet`).
@MainActor @Observable
public final class DetailsModel {
  public let asset: CleanupAsset
  /// "Photo 16 of 42", "Frame 2 of 3".
  public let place: String?
  public let signal: String?
  public private(set) var details: CleanupPhotoDetails?
  @ObservationIgnored let feature: CleanupFeature

  public init(_ feature: CleanupFeature, _ asset: CleanupAsset, place: String?, signal: String?) {
    self.feature = feature
    self.asset = asset
    self.place = place
    self.signal = signal
  }

  /// A failure of either call shows less, never an error.
  public func load() async {
    guard feature.reachable else { return }
    details = await feature.ports.figures.details(asset.id)
  }

  var words: CleanupWords { feature.words }
  public var day: CalendarDay? { CleanupWords.day(asset) }
  public var canOpen: Bool { feature.hooks.openInLibrary != nil }
  public var canShowDay: Bool { feature.hooks.showDay != nil && day != nil }
  public func open() { feature.hooks.openInLibrary?(asset) }
  public func showDay() { if let day { feature.hooks.showDay?(day) } }
}

#if canImport(UIKit)
import SwiftUI
import UIDesign

/// Half open with what the card has; pulled up, the rest. Keep, Favorite and Trash close it and mark the card.
struct DetailsSheet: View {
  let model: DetailsModel
  /// Nil without actions; series frames have no favorite.
  var marks: [CleanupMark] = CleanupMark.allCases
  let mark: (CleanupMark) -> Void
  @Environment(\.strings) private var tr

  var body: some View {
    NavigationStack {
      List {
        Section {
          let taken = model.words.taken(model.asset)
          row(tr(S.date), [taken.date, taken.time].compactMap { $0 }.joined(separator: " "))
          if let place = model.place { row(tr(S.cleanup_photo), place) }
          // A city alone is no country, whatever it is called.
          let there = model.details?.place.map { CountryNames.placeLabel($0, in: tr.locale.locale) }
          if let there = there ?? model.asset.city { row(tr(S.location), there) }
          if let people = model.details?.people, !people.isEmpty { row(tr(S.people), people.joined(separator: ", ")) }
          if let albums = model.details?.albums, !albums.isEmpty { row(tr(S.albums), albums.joined(separator: " · ")) }
          if let signal = model.signal { row(tr(S.cleanup_hints), signal) }
        }
        Section {
          if let camera = model.details?.camera { row(tr(S.camera), camera) }
          if let lens = model.details?.lens { row(tr(S.lens_model), lens) }
          if let exposure = model.details?.exposure { row(tr(S.exif), exposure) }
          row(tr(S.filename), model.asset.fileName)
          if let w = model.asset.width, let h = model.asset.height { row(tr(S.resolution), "\(w) × \(h)") }
          if model.asset.bytes > 0 { row(tr(S.file_size), model.words.size(model.asset.bytes)) }
        }
        Section {
          if model.canOpen {
            Button(tr(S.cleanup_open_in_library), systemImage: "arrow.up.left.and.arrow.down.right") { model.open() }
          }
          if model.canShowDay {
            Button(tr(S.cleanup_details_show_that_day), systemImage: "calendar") { model.showDay() }
          }
        }
      }
      .navigationTitle(tr(S.cleanup_photo_details))
      .inlineTitle()
      .pageColor()
      .safeAreaInset(edge: .bottom) {
        HStack {
          ForEach(marks, id: \.self) { kind in
            Button(kind.name(tr), systemImage: kind.symbol) { mark(kind) }
              .button(.main, wide: true, tint: kind.color)
          }
        }
        .padding()
        .background(.bar)
      }
    }
    .presentationDetents([.medium, .large])
    .task { await model.load() }
  }

  private func row(_ title: String, _ value: String) -> some View {
    LabeledContent(title, value: value)
  }
}

/// A queue's filters. Nothing is asked while the sheet is open; Done pages from the start, marks stay.
struct FiltersSheet: View {
  let queue: CleanupQueue
  @State var filters: CleanupFilters
  let done: (CleanupFilters) -> Void
  @Environment(\.dismiss) private var dismiss
  @Environment(\.strings) private var tr

  static let sizes = [10, 50, 100, 250, 500, 1000].map { $0 * 1_048_576 }

  var body: some View {
    NavigationStack {
      Form {
        if queue == .blurry {
          Picker(tr(S.cleanup_strictness), selection: $filters.strictness) {
            Text(tr(S.cleanup_strictness_lenient)).tag(CleanupStrictness.lenient)
            Text(tr(S.cleanup_strictness_balanced)).tag(CleanupStrictness.balanced)
            Text(tr(S.cleanup_strictness_strict)).tag(CleanupStrictness.strict)
          }
          Picker(tr(S.cleanup_hints), selection: $filters.reason) {
            Text(tr(S.all)).tag(CleanupBlurReason.all)
            Text(tr(S.cleanup_reason_blurry)).tag(CleanupBlurReason.blurry)
            Text(tr(S.cleanup_reason_dark)).tag(CleanupBlurReason.dark)
            Text(tr(S.cleanup_reason_bright)).tag(CleanupBlurReason.bright)
          }
          Toggle(tr(S.cleanup_hide_faces), isOn: $filters.hidesFaces)
        } else if queue == .spaceHogs {
          Picker(tr(S.type), selection: $filters.type) {
            Text(tr(S.all)).tag(CleanupAssetType.all)
            Text(tr(S.photos)).tag(CleanupAssetType.image)
            Text(tr(S.videos)).tag(CleanupAssetType.video)
          }
          Picker(tr(S.cleanup_min_size), selection: $filters.minSize) {
            ForEach(Self.sizes, id: \.self) { Text(formatSize($0)).tag($0) }
          }
        }
      }
      .navigationTitle(tr(S.filters))
      .inlineTitle()
      .pageColor()
      .toolbar {
        ConfirmButton {
          done(filters)
          dismiss()
        }
        CancelButton { dismiss() }
      }
    }
    .presentationDetents([.medium])
  }

  private func formatSize(_ bytes: Int) -> String { CleanupWords(tr).size(Int64(bytes)) }
}
#endif
