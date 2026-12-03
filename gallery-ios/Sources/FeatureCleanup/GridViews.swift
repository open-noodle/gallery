#if canImport(UIKit)
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign
import UIMotion

private let columns = [GridItem(.adaptive(minimum: 104), spacing: 3)]

/// The rewind's grid: year sections newest first, each with "Keep all remaining". A tap steps a tile's mark, a hold opens
/// its details. Never opens the finish screen by itself (39.2).
struct RewindGrid: View {
  let model: SessionModel
  let details: (CleanupAsset) -> Void
  @Environment(\.strings) private var tr

  var body: some View {
    ScrollView {
      LazyVStack(alignment: .leading, spacing: 18, pinnedViews: [.sectionHeaders]) {
        ForEach(model.state.years.filter { !$0.assets.isEmpty }, id: \.year) { year in
          Section {
            LazyVGrid(columns: columns, spacing: 3) {
              ForEach(year.assets, id: \.id) { asset in
                tile(asset)
              }
            }
          } header: {
            header(year)
          }
        }
      }
      .padding(.horizontal, 12)
      .padding(.bottom, 24)
    }
  }

  private func tile(_ asset: CleanupAsset) -> some View {
    let mark = model.state.marks[asset.id]
    return CleanupTile(asset: asset, pictures: model.pictures, mark: mark)
      .contentShape(.rect)
      .onTapGesture { model.cycle(asset.id) }
      .onLongPressGesture(minimumDuration: GridTimes.hold) { details(asset) }
      .accessibilityElement()
      .accessibilityLabel(model.words.taken(asset).date)
      .accessibilityValue(mark?.name(tr) ?? "")
      .accessibilityAddTraits(.isButton)
      .accessibilityAction { model.cycle(asset.id) }
      .accessibilityAction(named: tr(S.details)) { details(asset) }
  }

  private func header(_ year: CleanupState.Year) -> some View {
    let city = dominantCity(year.assets)
    let line = [model.words.yearsAgo(year.year, today: model.today), city,
                tr(S.cleanup_photo_count, ["count": .number(year.count)])].compactMap { $0 }.joined(separator: " · ")
    return HStack {
      VStack(alignment: .leading) {
        Text(verbatim: "\(year.year)").font(.headline)
        Text(line).font(.footnote).foregroundStyle(.secondary)
      }
      Spacer()
      if model.untouched(year: year.year) > 0 {
        Button(tr(S.cleanup_keep_all_remaining)) { model.keepTheRest(year: year.year) }.buttonStyle(.bordered)
      }
    }
    .padding(.vertical, 6)
    .background(.background)
    .accessibilityElement(children: .combine)
    .accessibilityAddTraits(.isHeader)
  }
}

/// A queue's grid: a tap selects, a drag across selects a run, a hold opens details; the bar marks what is selected.
struct QueueGrid: View {
  let model: SessionModel
  let details: (CleanupAsset) -> Void
  @Environment(\.strings) private var tr

  var body: some View {
    ScrollView {
      LazyVGrid(columns: columns, spacing: 3) {
        ForEach(model.state.assets, id: \.id) { asset in
          let selected = model.selection.contains(asset.id)
          CleanupTile(
            asset: asset, pictures: model.pictures, mark: model.state.marks[asset.id], isSelected: selected,
            keepsShape: model.target.queue == .screenshots
          )
          .contentShape(.rect)
          .onTapGesture { model.toggle(asset.id) }
          .onLongPressGesture(minimumDuration: GridTimes.hold) { details(asset) }
          .accessibilityElement()
          .accessibilityLabel(model.words.taken(asset).date)
          .accessibilityValue(model.state.marks[asset.id]?.name(tr) ?? "")
          .accessibilityAddTraits(selected ? [.isButton, .isSelected] : .isButton)
          .accessibilityAction(named: tr(S.details)) { details(asset) }
          .onAppear {
            if asset.id == model.state.assets.last?.id { Task { await model.loadMore() } }
          }
        }
      }
      .padding(.horizontal, 12)
      .padding(.bottom, 120)
    }
    .safeAreaInset(edge: .bottom) { if !model.selection.isEmpty { bar } }
    .toolbar {
      ToolbarItem(placement: .bottomBar) {
        Button(tr(S.select_all)) { model.selectAll() }.disabled(model.state.assets.isEmpty)
      }
    }
  }

  /// "4 selected · 2.1 GiB" with Keep, ♥ and "Trash 4 selected".
  private var bar: some View {
    VStack(spacing: 8) {
      Text("\(tr(S.selected_count, ["count": .number(model.selection.count)])) · \(model.words.size(model.selectedBytes))")
        .font(.footnote.weight(.semibold))
      ViewThatFits(in: .horizontal) {
        HStack { buttons }
        VStack { buttons }
      }
    }
    .padding(12)
    .glassEffect(.regular, in: .rect(cornerRadius: 22))
    .padding(.horizontal, 16)
    .padding(.bottom, 8)
  }

  @ViewBuilder private var buttons: some View {
    Button(tr(S.keep), systemImage: "checkmark") { model.markSelection(.keep) }.buttonStyle(.bordered).tint(.green)
    Button(tr(S.favorite), systemImage: "heart.fill") { model.markSelection(.favorite) }.buttonStyle(.bordered).tint(.pink)
    Button(tr(S.cleanup_trash_selected, ["count": .text(model.selection.count.formatted())]), systemImage: "trash") {
      model.markSelection(.trash)
    }
    .buttonStyle(.borderedProminent).tint(.red)
  }
}

/// "Review the N first": the photos marked for trash. A tap keeps one instead, a hold opens its details.
struct ReviewGrid: View {
  let model: SessionModel
  let details: (CleanupAsset) -> Void
  @Environment(\.strings) private var tr

  var body: some View {
    ScrollView {
      VStack(alignment: .leading, spacing: 10) {
        Text(tr(S.cleanup_finish_review_hint)).font(.subheadline).foregroundStyle(.secondary)
        LazyVGrid(columns: columns, spacing: 3) {
          ForEach(model.trashMarked, id: \.id) { asset in
            CleanupTile(asset: asset, pictures: model.pictures, mark: .trash)
              .contentShape(.rect)
              .onTapGesture { model.rescue(asset.id) }
              .onLongPressGesture(minimumDuration: GridTimes.hold) { details(asset) }
              .accessibilityElement()
              .accessibilityLabel(model.words.taken(asset).date)
              .accessibilityHint(tr(S.cleanup_finish_review_hint))
              .accessibilityAddTraits(.isButton)
          }
        }
      }
      .padding(12)
    }
  }
}
#endif
