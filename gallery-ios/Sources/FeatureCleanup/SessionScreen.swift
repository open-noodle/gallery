#if canImport(UIKit)
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign
import UIMotion

/// The one session screen of the rewind and the photo queues (39.2 to 39.4, 39.7): top bar, Swipe / Grid, progress, the
/// deck or the grid, the finish screen. "Next day" replaces the session in place, so back never walks through days.
public struct SessionScreen: View {
  private let feature: CleanupFeature
  @State private var model: SessionModel?
  @State private var details: CleanupAsset?
  @State private var filtering = false
  @Environment(\.dismiss) private var dismiss
  @Environment(\.strings) private var tr
  @Environment(\.motionPolicy) private var policy

  public init(_ feature: CleanupFeature, _ target: CleanupTarget) {
    self.feature = feature
    _model = State(initialValue: feature.session(target))
  }

  public var body: some View {
    Group {
      if let model {
        page(model)
          .task(id: ObjectIdentifier(model)) {
            model.onClose = { dismiss() }
            await model.load()
          }
          .onDisappear { model.leave() }
      } else {
        ContentUnavailableView(tr(S.cleanup_overview_load_failed), systemImage: "exclamationmark.triangle")
      }
    }
  }

  private func page(_ model: SessionModel) -> some View {
    VStack(spacing: 0) {
      if model.phase == .cards || !model.state.load.isReady {
        ViewSwitch(view: model.view) { model.setView($0) }
        ProgressLine(model: model)
      }
      content(model)
    }
    .navigationTitle(model.title)
    .inlineTitle()
    .modifier(GuardedBack { model.requestClose() })
    .toolbar { tools(model) }
    .modifier(ClosePrompt(
      isAsked: Binding { model.asksToClose } set: { model.asksToClose = $0 }, count: model.pending,
      applyTitle: tr(model.isRewind ? S.cleanup_close_apply : S.cleanup_finish_apply),
      apply: { Task { await model.apply(.apply) } }, discard: { model.discardAndClose() }))
    .trashQuestion(model.question) { model.answer($0) }
    .sheet(item: $details) { asset in
      DetailsSheet(model: DetailsModel(feature, asset, place: model.place(of: asset), signal: model.signal(asset))) { mark in
        details = nil
        model.mark(asset.id, mark)
      }
    }
    .sheet(isPresented: $filtering) {
      if let filters = model.filters { FiltersSheet(queue: model.target.queue, filters: filters) { new in Task { await model.setFilters(new) } } }
    }
    .overlay {
      if model.showsLesson {
        Lesson(
          rows: [("→", tr(S.keep)), ("←", tr(S.trash)), ("↑", tr(S.favorite))], line: tr(S.cleanup_overlay_nothing_deleted)
        ) { model.showsLesson = false }
        .transition(.opacity)
      }
    }
    .overlay(alignment: .top) {
      if model.showsHoldHint, model.view == .grid {
        Text(tr(S.cleanup_grid_hold_hint)).font(.footnote.weight(.semibold)).padding(10).glassEffect(.regular, in: .capsule)
          .padding(.top, 60)
          .task {
            try? await Task.sleep(for: .seconds(Approved.Toast.seconds))
            model.showsHoldHint = false
          }
      }
    }
    .animation(policy.fade(), value: model.phase)
  }

  @ViewBuilder private func content(_ model: SessionModel) -> some View {
    switch model.state.load {
    case .loading: Skeleton().padding(16)
    case .failed: InlineError(text: tr(S.cleanup_overview_load_failed)) { Task { await model.load() } }
    case .ready:
      switch model.phase {
      case .cards:
        if model.view == .grid {
          if model.isRewind { RewindGrid(model: model) { details = $0 } } else { QueueGrid(model: model) { details = $0 } }
        } else if model.deckMode == .button {
          ButtonDeck(model: model) { details = $0 }
        } else if model.top == nil, !model.state.hasMore {
          finish(model)
        } else {
          PhotoDeck(model: model) { details = $0 }
            .onAppear { Task { await model.loadMore() } }
        }
      case .finish: finish(model)
      case .review: ReviewGrid(model: model) { details = $0 }
      case let .done(end):
        switch end {
        case let .dayDone(done):
          DayDoneView(done: done, words: model.words, next: { day in self.model = feature.session(.rewind(monthDay: day)) },
                      back: { dismiss() })
        case .allClear: AllClearView { dismiss() }
        case .closes, .stays: Color.clear
        }
      }
    }
  }

  private func finish(_ model: SessionModel) -> some View {
    FinishView(model: model) { kind in Task { await model.apply(kind) } }
  }

  @ToolbarContentBuilder private func tools(_ model: SessionModel) -> some ToolbarContent {
    ToolbarItem(placement: .topBarTrailing) {
      Menu {
        Picker(tr(S.cleanup_mode_grid), selection: Binding { model.view } set: { model.setView($0) }) {
          Label(tr(S.cleanup_menu_swipe), systemImage: "rectangle.stack").tag(CleanupPrefs.View.swipe)
          Label(tr(S.cleanup_mode_grid), systemImage: "square.grid.3x3").tag(CleanupPrefs.View.grid)
        }
        Picker(tr(S.cleanup_deck_mode_swipe), selection: Binding { model.deckMode } set: { model.setDeckMode($0) }) {
          Text(tr(S.cleanup_deck_mode_swipe)).tag(CleanupPrefs.DeckMode.swipe)
          Text(tr(S.cleanup_deck_mode_buttons)).tag(CleanupPrefs.DeckMode.button)
        }
        if model.filters != nil {
          Button(tr(S.filters), systemImage: "slider.horizontal.3") { filtering = true }
        }
        Button(tr(S.cleanup_how_it_works), systemImage: "questionmark.circle") { model.replayLesson() }
      } label: {
        Label(tr(S.more), systemImage: "ellipsis")
      }
      .accessibilityIdentifier("cleanup-menu")
    }
    ToolbarItem(placement: .confirmationAction) {
      DoneButton(pending: model.pending, isEnabled: model.canFinish && model.phase == .cards) { model.phase = .finish }
    }
  }
}

/// Swipe or Grid, drawn by every session, while loading too so nothing jumps.
struct ViewSwitch: View {
  let view: CleanupPrefs.View
  let set: (CleanupPrefs.View) -> Void
  @Environment(\.strings) private var tr

  var body: some View {
    Picker(tr(S.cleanup_mode_grid), selection: Binding { view } set: { set($0) }) {
      Text(tr(S.cleanup_menu_swipe)).tag(CleanupPrefs.View.swipe)
      Text(tr(S.cleanup_mode_grid)).tag(CleanupPrefs.View.grid)
    }
    .pickerStyle(.segmented)
    .padding(.horizontal, 16)
    .padding(.vertical, 6)
    .accessibilityIdentifier("cleanup-view-switch")
  }
}

/// How far: one segment per year in a rewind, with the current year's line above it.
struct ProgressLine: View {
  let model: SessionModel
  @Environment(\.motionPolicy) private var policy

  var body: some View {
    VStack(alignment: .leading, spacing: 4) {
      if model.isRewind, let year = model.currentYear {
        Text(model.words.yearLine(year, today: model.today)).font(.caption.weight(.semibold)).foregroundStyle(.secondary)
          .contentTransition(.opacity)
      }
      if model.isRewind, model.state.years.count > 1 {
        HStack(spacing: 3) {
          ForEach(model.state.years, id: \.year) { year in
            let done = year.count - year.assets.count { model.state.marks[$0.id] == nil }
            ProgressView(value: Double(done), total: Double(max(year.count, 1)))
          }
        }
      } else {
        ProgressView(value: Double(model.state.decided), total: Double(max(model.state.total, 1)))
      }
    }
    .animation(policy.move(Motion.gentle), value: model.state.decided)
    .padding(.horizontal, 16)
    .padding(.bottom, 6)
    .accessibilityElement(children: .ignore)
    .accessibilityLabel(model.title)
  }
}

extension SessionModel {
  /// "Photo 16 of 42" for the details sheet.
  func place(of asset: CleanupAsset) -> String? {
    guard let at = state.assets.firstIndex(where: { $0.id == asset.id }) else { return nil }
    return feature.strings(S.cleanup_photo_position, ["index": .number(state.alreadyDone + at + 1), "total": .number(state.total)])
  }

  /// The queue's own line in the sheet: "Blurry · Sharpness 22".
  func signal(_ asset: CleanupAsset) -> String? {
    guard target.queue == .blurry || target.queue == .bursts else { return nil }
    let sharpness = asset.sharpness.map { "\(feature.strings(S.cleanup_sharpness)) \(Int($0))" }
    return [words.reason(asset.reason), sharpness].compactMap { $0 }.joined(separator: " · ").nilIfEmpty
  }
}
#endif
