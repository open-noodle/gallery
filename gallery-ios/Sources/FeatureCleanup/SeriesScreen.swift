#if canImport(UIKit)
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign
import UIMotion

/// Bursts and duplicates: a whole series on a card, the frames to compare, chips that change the selection, one
/// button that applies it. Right does what the button says, left skips, up stacks a burst.
public struct SeriesScreen: View {
  private let feature: CleanupFeature
  @State private var model: SeriesModel?
  @State private var details: (series: CleanupSeries, asset: CleanupAsset)?
  @State private var comparing: CleanupSeries?
  @Environment(\.dismiss) private var dismiss
  @Environment(\.strings) private var tr
  @Environment(\.motionPolicy) private var policy

  public init(_ feature: CleanupFeature, _ queue: CleanupQueue) {
    self.feature = feature
    _model = State(initialValue: feature.series(queue))
  }

  public var body: some View {
    if let model {
      page(model)
        .task {
          model.onClose = { dismiss() }
          await model.load()
        }
        .onDisappear { model.leave() }
    } else {
      ContentUnavailableView(tr(S.cleanup_overview_load_failed), systemImage: "exclamationmark.triangle")
    }
  }

  private func page(_ model: SeriesModel) -> some View {
    VStack(spacing: 0) {
      if model.phase == .cards {
        ViewSwitch(view: model.view) { model.setView($0) }
        ProgressView(value: Double(model.state.decided), total: Double(max(model.state.series.count, 1)))
          .padding(.horizontal, 16).padding(.bottom, 6)
          .accessibilityLabel(model.title)
      }
      content(model)
    }
    .navigationTitle(model.title)
    .inlineTitle()
    .modifier(GuardedBack { model.requestClose() })
    .toolbar {
      ToolbarItem(placement: .topBarTrailing) {
        Menu {
          Picker(tr(S.cleanup_mode_grid), selection: Binding { model.view } set: { model.setView($0) }) {
            Label(tr(S.cleanup_menu_swipe), systemImage: "rectangle.stack").tag(CleanupPrefs.View.swipe)
            Label(tr(S.cleanup_mode_grid), systemImage: "square.grid.3x3").tag(CleanupPrefs.View.grid)
          }
          Button(tr(S.cleanup_how_it_works), systemImage: "questionmark.circle") { model.replayLesson() }
        } label: {
          Label(tr(S.more), systemImage: "ellipsis")
        }
      }
      ToolbarItem(placement: .confirmationAction) {
        DoneButton(pending: model.pending, isEnabled: model.state.load.isReady && model.phase == .cards) { model.phase = .finish }
      }
    }
    .modifier(ClosePrompt(
      isAsked: Binding { model.asksToClose } set: { model.asksToClose = $0 }, count: model.pending,
      applyTitle: tr(S.cleanup_finish_apply), apply: { Task { await model.apply() } }, discard: { model.discardAndClose() }))
    .trashQuestion(model.question) { model.answer($0) }
    .environment(\.cardsCovered, details != nil || comparing != nil)
    .sheet(isPresented: Binding { details != nil } set: { if !$0 { details = nil } }) {
      if let details {
        let index = details.series.assets.firstIndex { $0.id == details.asset.id } ?? 0
        DetailsSheet(
          model: DetailsModel(
            feature, details.asset,
            place: tr(S.cleanup_frame_position, ["index": .number(index + 1), "total": .number(details.series.assets.count)]),
            signal: details.asset.sharpness.map { "\(tr(S.cleanup_sharpness)) \(Int($0))" }),
          marks: [.keep, .trash]
        ) { mark in
          self.details = nil
          model.flipTo(details.series, details.asset.id, keep: mark != .trash)
        }
      }
    }
    .fullScreenCover(item: Binding { comparing.map { Identified(series: $0) } } set: { comparing = $0?.series }) { shown in
      CompareView(model: model, series: shown.series)
    }
    .overlay {
      if model.showsLesson {
        Lesson(
          rows: [("→", tr(S.cleanup_series_lesson_right)), ("←", tr(S.skip))]
            + (model.isDuplicates ? [] : [("↑", tr(S.stack))]),
          line: tr(S.cleanup_series_frames_hint)
        ) { model.showsLesson = false }
      }
    }
    .animation(policy.fade(), value: model.phase)
  }

  @ViewBuilder private func content(_ model: SeriesModel) -> some View {
    switch model.state.load {
    case .loading: Skeleton().padding(16)
    case .failed: InlineError(text: tr(S.cleanup_overview_load_failed)) { Task { await model.load() } }
    case .ready:
      switch model.phase {
      case .cards, .review:
        if model.view == .grid {
          SeriesList(model: model, open: { details = $0 }, compare: { comparing = $0 })
        } else if let top = model.top {
          SeriesDeck(model: model, top: top, open: { details = $0 }, compare: { comparing = $0 })
        } else {
          SeriesFinish(model: model)
        }
      case .finish: SeriesFinish(model: model)
      case let .done(end):
        if end == .allClear { AllClearView { dismiss() } } else { Color.clear }
      }
    }
  }
}

private struct Identified: Identifiable {
  let series: CleanupSeries
  var id: String { series.id }
}

/// The top series as a card, the next behind it, the buttons under them.
struct SeriesDeck: View {
  let model: SeriesModel
  let top: CleanupSeries
  let open: ((series: CleanupSeries, asset: CleanupAsset)) -> Void
  let compare: (CleanupSeries) -> Void
  @Environment(\.strings) private var tr
  @Environment(\.motionPolicy) private var policy

  var body: some View {
    VStack(spacing: 10) {
      DeckCard(
        id: top.id, stamp: { model.stamp(top, $0) },
        decide: { way in
          guard way == .back || (way == .forward ? model.canApply(top) : !model.isDuplicates) else {
            _ = model.decide(top, way)
            return false
          }
          Task { @MainActor in
            try? await Task.sleep(for: .seconds(policy.reduced ? Motion.quick : Motion.base))
            model.decide(top, way)
          }
          return true
        },
        returning: model.returning?.id == top.id ? model.returning?.from : nil, allowsUp: !model.isDuplicates
      ) {
        SeriesCard(model: model, series: top, open: open, compare: compare)
      }
      .id(top.id)
      if let refusal = model.refusal { Notice(refusal) }
      HStack(spacing: 10) {
        Button(tr(S.undo), systemImage: "arrow.uturn.backward") { model.undo() }
          .labelStyle(.iconOnly).button(.secondary).disabled(!model.canUndo)
        Button { model.decide(top, .forward) } label: {
          Text(model.label(top)).lineLimit(2)
        }
        .button(model.outcome(top).kind == .trashAll ? .destructive : .main, wide: true)
        .disabled(!model.canApply(top))
        .accessibilityIdentifier("cleanup-series-apply")
        Button(tr(S.skip)) { model.decide(top, .back) }.button(.secondary)
      }
    }
    .padding(.horizontal, 16)
    .padding(.bottom, 8)
  }
}

/// A series: the big frame, its header, the filmstrip and the chips.
struct SeriesCard: View {
  let model: SeriesModel
  let series: CleanupSeries
  @State private var toggles = 0
  let open: ((series: CleanupSeries, asset: CleanupAsset)) -> Void
  let compare: (CleanupSeries) -> Void
  @Environment(\.strings) private var tr
  @Environment(\.motionPolicy) private var policy

  var body: some View {
    let index = model.frame(series)
    let shown = series.assets[min(index, series.assets.count - 1)]
    VStack(alignment: .leading, spacing: 8) {
      Text(header).font(.subheadline.weight(.semibold)).accessibilityAddTraits(.isHeader)
      ZStack(alignment: .topLeading) {
        Color.black
        Color.clear.overlay { CleanupPicture(asset: shown, pictures: model.pictures, fit: true) }
          .id(shown.id)
          .transition(.opacity)
        if let load = model.video(shown) { CardVideo(asset: shown, load: load, fit: true, toggles: toggles).id(shown.id) }
        HStack {
          if series.suggested.contains(shown.id) {
            Label(model.isDuplicates ? tr(S.cleanup_series_suggested) : tr(S.cleanup_sharpest), systemImage: "star.fill")
              .font(.caption.bold()).padding(6).background(.yellow, in: .capsule).foregroundStyle(.black)
          }
          // Left of the corner, where the frame's own mark is.
          Text(tr(S.cleanup_frame_position, ["index": .number(index + 1), "total": .number(series.assets.count)]))
            .font(.caption.bold()).padding(6).background(.black.opacity(0.5), in: .capsule).foregroundStyle(.white)
          Spacer(minLength: 40)
        }
        .padding(8)
        MarkLayer(mark: model.state.showsKept(series, shown.id) ? .keep : .trash)
        HStack {
          Button(tr(S.info), systemImage: "info.circle") { open((series, shown)) }
          Button(tr(S.cleanup_view_larger), systemImage: "arrow.up.left.and.arrow.down.right") { compare(series) }
        }
        .labelStyle(.iconOnly).photoButton()
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .bottomTrailing).padding(8)
      }
      .clipShape(.rect(cornerRadius: Corner.medium))
      .contentShape(.rect)
      .onTapGesture { model.flip(series, shown.id) }
      .animation(policy.fade(), value: shown.id)
      .accessibilityElement(children: .ignore)
      .accessibilityLabel(tr(S.cleanup_frame_position, ["index": .number(index + 1), "total": .number(series.assets.count)]))
      .accessibilityValue(model.state.showsKept(series, shown.id) ? tr(S.keep) : tr(S.trash))
      .accessibilityAdjustableAction { direction in
        model.show(series, frame: index + (direction == .increment ? 1 : -1))
      }
      .accessibilityAction(named: model.state.showsKept(series, shown.id) ? tr(S.trash) : tr(S.keep)) { model.flip(series, shown.id) }
      .accessibilityAction(named: tr(S.details)) { open((series, shown)) }
      .accessibilityActions { if model.video(shown) != nil { Button(tr(S.play)) { toggles += 1 } } }
      Filmstrip(model: model, series: series, index: index)
      Chips(model: model, series: series)
    }
    .padding(12)
    .background(.background.secondary, in: .rect(cornerRadius: Corner.large))
  }

  /// "6 photos in 3 s · 29 Oct 2019 · Lisbon", "3 copies · …".
  private var header: String {
    let first = series.assets.first
    let date = first.map { model.words.taken($0).date }
    let what: String
    if model.isDuplicates {
      what = tr(S.cleanup_series_copies, ["count": .number(series.assets.count)])
    } else {
      let times = series.assets.compactMap { CleanupWords.wallClock($0.localDateTime) }
      let seconds = Int(((times.max() ?? .now).timeIntervalSince(times.min() ?? .now)).rounded())
      what = tr(S.cleanup_series_burst_header, ["count": .number(series.assets.count), "seconds": .text(seconds.text(tr))])
    }
    return [what, date, dominantCity(series.assets)].compactMap { $0 }.joined(separator: " · ")
  }
}

/// Every frame, with its mark; for duplicates each copy's size and resolution, the largest and the sharpest marked.
struct Filmstrip: View {
  let model: SeriesModel
  let series: CleanupSeries
  let index: Int
  @Environment(\.strings) private var tr
  @Environment(\.accent) private var accent

  var body: some View {
    let largest = series.assets.map(\.bytes).max()
    let biggest = series.assets.map { ($0.width ?? 0) * ($0.height ?? 0) }.max()
    ScrollView(.horizontal, showsIndicators: false) {
      HStack(spacing: 6) {
        ForEach(Array(series.assets.enumerated()), id: \.element.id) { at, asset in
          VStack(spacing: 2) {
            CleanupTile(asset: asset, pictures: model.pictures, mark: model.state.showsKept(series, asset.id) ? .keep : .trash)
              .frame(width: 64, height: 64)
              .overlay(RoundedRectangle(cornerRadius: 4).strokeBorder(accent.color, lineWidth: at == index ? 3 : 0))
            if model.isDuplicates {
              Text(model.words.size(asset.bytes)).font(.caption2).fontWeight(asset.bytes == largest ? .bold : .regular)
              if let w = asset.width, let h = asset.height {
                Text("\(w)×\(h)").font(.caption2).fontWeight(w * h == biggest ? .bold : .regular)
              }
            }
          }
          .onTapGesture {
            if at == index { model.flip(series, asset.id) } else { model.show(series, frame: at) }
          }
          .accessibilityElement(children: .ignore)
          .accessibilityLabel(tr(S.cleanup_frame_position, ["index": .number(at + 1), "total": .number(series.assets.count)]))
          .accessibilityValue(model.state.showsKept(series, asset.id) ? tr(S.keep) : tr(S.trash))
          .accessibilityAddTraits(at == index ? [.isButton, .isSelected] : .isButton)
          .accessibilityAction { model.flip(series, asset.id) }
        }
      }
    }
  }
}

/// Best only / Suggested only, Keep all, Stack instead / Not duplicates: they change the selection and never apply it.
struct Chips: View {
  let model: SeriesModel
  let series: CleanupSeries
  @Environment(\.strings) private var tr
  @Environment(\.accent) private var accent

  var body: some View {
    let on = model.chip(series)
    ScrollView(.horizontal, showsIndicators: false) {
      HStack {
        chip(model.isDuplicates ? tr(S.cleanup_series_suggested_only) : "★ " + tr(S.cleanup_series_best_only), .suggested, on)
        chip(tr(S.cleanup_keep_all), .all, on)
        chip(model.isDuplicates ? tr(S.cleanup_series_not_duplicates) : "▤ " + tr(S.cleanup_stack_instead), .instead, on)
      }
    }
  }

  private func chip(_ title: String, _ pick: CleanupPick, _ on: CleanupPick?) -> some View {
    Button(title) { model.pick(series, pick) }
      .button(.secondary)
      .tint(on.map { $0 == pick } ?? false ? accent.color : .secondary)
      .accessibilityAddTraits(on.map { $0 == pick } ?? false ? .isSelected : [])
  }
}

/// Grid mode: every loaded series in a list with its chips and its own button; "Keep the suggestion for all".
struct SeriesList: View {
  let model: SeriesModel
  let open: ((series: CleanupSeries, asset: CleanupAsset)) -> Void
  let compare: (CleanupSeries) -> Void
  @Environment(\.strings) private var tr
  @Environment(\.accent) private var accent

  var body: some View {
    ScrollView {
      LazyVStack(spacing: 14) {
        Button(tr(S.cleanup_series_keep_suggestion_all)) { model.keepSuggestedForAll() }.button(.secondary)
        ForEach(model.state.series, id: \.id) { series in
          VStack(spacing: 8) {
            SeriesCard(model: model, series: series, open: open, compare: compare)
            Button { model.decideInGrid(series) } label: {
              Label(model.label(series), systemImage: model.isPending(series) ? "checkmark.circle.fill" : "circle")
            }
            .button(.secondary, wide: true)
            .tint(model.isPending(series) ? .green : accent.color)
            .disabled(!model.canApply(series))
          }
          .onAppear { if series.id == model.state.series.last?.id { Task { await model.loadMore() } } }
        }
      }
      .padding(16)
    }
  }
}

/// Done: how many series, what is kept and trashed, Apply.
struct SeriesFinish: View {
  let model: SeriesModel
  @Environment(\.strings) private var tr

  var body: some View {
    let s = model.summary, busy = model.applying != nil
    ScrollView {
      VStack(alignment: .leading, spacing: 16) {
        Text(model.words.queue(model.queue)).font(.title2.bold()).accessibilityAddTraits(.isHeader)
        Text(tr(S.cleanup_bar_summary, ["kept": .text(s.keep.text(tr)), "trash": .text(s.trash.text(tr))]))
        if s.trashBytes > 0 { Text(model.words.size(s.trashBytes)).foregroundStyle(.secondary) }
        if let progress = model.applying { ApplyingBar(progress: progress) }
        if !model.isOnline { Notice(tr(S.sharing_changes_need_server)) }
        MainButton(tr(S.cleanup_finish_apply), isBusy: busy) { Task { await model.apply() } }
          .disabled(busy || !model.isOnline || model.pending == 0)
          .accessibilityIdentifier("cleanup-apply")
        Button(tr(S.cleanup_finish_keep_going)) { model.phase = .cards }.frame(maxWidth: .infinity, minHeight: 44).disabled(busy)
      }
      .padding(20)
      .frame(maxWidth: 560)
      .frame(maxWidth: .infinity)
    }
  }
}

/// The frames side by side, larger, to compare: swipe between them, pinch to look closer, tap to keep or trash.
struct CompareView: View {
  let model: SeriesModel
  let series: CleanupSeries
  @State private var index = 0
  @State private var zoom = 1.0
  @Environment(\.dismiss) private var dismiss
  @Environment(\.strings) private var tr

  var body: some View {
    NavigationStack {
      TabView(selection: $index) {
        ForEach(Array(series.assets.enumerated()), id: \.element.id) { at, asset in
          CleanupPicture(asset: asset, pictures: model.pictures, fit: true)
            .scaleEffect(at == index ? zoom : 1)
            .gesture(MagnifyGesture().onChanged { zoom = min(max($0.magnification, 1), Approved.Viewer.zoom) }.onEnded { _ in
              if zoom < 1.05 { zoom = 1 }
            })
            .overlay { MarkLayer(mark: model.state.showsKept(series, asset.id) ? .keep : .trash) }
            .onTapGesture { model.flip(series, asset.id) }
            .tag(at)
            .onAppear { model.pictures.preview(asset) }
        }
      }
      .tabViewStyle(.page)
      .background(.black)
      .onChange(of: index) { zoom = 1 }
      .onAppear { index = model.frame(series) }
      .navigationTitle(tr(S.cleanup_frame_position, ["index": .number(index + 1), "total": .number(series.assets.count)]))
      .inlineTitle()
      .toolbar {
        ConfirmButton {
          model.show(series, frame: index)
          dismiss()
        }
      }
    }
  }
}
#endif
