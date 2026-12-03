#if canImport(UIKit)
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign
import UIMotion

extension View {
  /// The pages cleanup pushes, on the stack that shows the overview.
  public func cleanupDestinations(_ feature: CleanupFeature) -> some View {
    navigationDestination(for: CleanupRoute.self) { route in
      switch route {
      case let .rewind(day): SessionScreen(feature, .rewind(monthDay: day))
      case let .queue(queue):
        if queue == .bursts || queue == .duplicates { SeriesScreen(feature, queue) } else { SessionScreen(feature, .queue(queue)) }
      case .year: YearScreen(feature)
      case let .month(month): MonthScreen(feature, month: month)
      }
    }
  }
}

/// The Library's row: "Cleanup", with today's count under it once known (`library_cleanup_button.dart`).
public struct CleanupEntry: View {
  private let summary: String?
  @Environment(\.strings) private var tr

  /// `summary` is "5 photos from 2 years", or nil while it loads.
  public init(summary: String?) { self.summary = summary }

  public var body: some View {
    Label {
      VStack(alignment: .leading, spacing: 2) {
        Text(tr(S.cleanup))
        Text(summary.map { tr(S.cleanup_library_today, ["summary": .text($0)]) } ?? " ")
          .font(.footnote).foregroundStyle(.secondary).lineLimit(1)
      }
    } icon: {
      Image(systemName: "sparkles")
    }
    .accessibilityIdentifier("cleanup-entry")
  }
}

/// The overview (39.1): the streak, "could still free", today's rewind, quick wins, the trash and the year teaser.
public struct OverviewScreen: View {
  private let feature: CleanupFeature
  @State private var model: OverviewModel
  @State private var emptying = false
  @State private var shown = false
  @Environment(\.strings) private var tr
  @Environment(\.motionPolicy) private var policy

  public init(_ feature: CleanupFeature) {
    self.feature = feature
    _model = State(initialValue: feature.overview())
  }

  public var body: some View {
    ScrollView {
      VStack(alignment: .leading, spacing: 22) {
        header
        switch model.content {
        case .loading: Skeleton().frame(height: 260)
        case .unsupported:
          ContentUnavailableView(tr(S.cleanup), systemImage: "sparkles", description: Text(tr(S.cleanup_overview_load_failed)))
        case .offline:
          Notice(tr(S.sharing_changes_need_server)).padding(.vertical)
          Button(tr(S.retry)) { Task { await model.load() } }.buttonStyle(.bordered)
        case .failed: InlineError(text: tr(S.cleanup_overview_load_failed)) { Task { await model.load() } }
        case .ready:
          arrive(0) { TodayCard(model: model) }
          arrive(1) { quickWins }
          arrive(2) { teaser }
        }
      }
      .padding(.horizontal, 16)
      .padding(.bottom, 32)
      .frame(maxWidth: 720)
      .frame(maxWidth: .infinity)
    }
    .navigationTitle(tr(S.cleanup))
    .inlineTitle()
    .refreshable { await model.load() }
    .confirmationDialog(tr(S.empty_trash), isPresented: $emptying, titleVisibility: .visible) {
      Button(tr(S.empty_trash), role: .destructive) { Task { await model.emptyTrash() } }
      Button(tr(S.cancel), role: .cancel) {}
    } message: {
      Text(tr(S.empty_trash_confirmation))
    }
    .task { await model.load() }
    .task { await feature.follow() }
    .onChange(of: feature.finishedDays.count) { Task { await model.load() } }
    .onChange(of: feature.isOnline) { if feature.isOnline, model.content == .offline { Task { await model.load() } } }
    .onAppear { if policy.reduced { shown = true } else { withAnimation(Motion.gentle.animation) { shown = true } } }
  }

  /// The today card, the quick wins, then the year rise in on a short stagger; reduced motion shows them at once.
  private func arrive<Content: View>(_ step: Int, @ViewBuilder _ content: () -> Content) -> some View {
    content()
      .opacity(shown ? 1 : 0)
      .offset(y: shown || policy.reduced ? 0 : 14)
      .animation(policy.reduced ? nil : Motion.gentle.animation.delay(Double(step) * Motion.stagger * 3), value: shown)
  }

  private var header: some View {
    HStack(alignment: .lastTextBaseline) {
      VStack(alignment: .leading, spacing: 2) {
        Text(tr(S.cleanup)).font(.largeTitle.bold()).accessibilityAddTraits(.isHeader)
        Text(model.progress ?? " ").font(.footnote).foregroundStyle(.secondary).accessibilityIdentifier("cleanup-overview-progress")
      }
      Spacer()
      if let free = model.couldFree {
        Text(tr(S.cleanup_could_still_free, ["size": .text(model.words.size(free))]))
          .font(.footnote.weight(.semibold).monospacedDigit()).foregroundStyle(.secondary).multilineTextAlignment(.trailing)
          .accessibilityIdentifier("cleanup-could-free")
      }
    }
  }

  private var quickWins: some View {
    VStack(alignment: .leading, spacing: 10) {
      Text(tr(S.cleanup_quick_wins)).font(.title3.bold()).accessibilityAddTraits(.isHeader)
      ScrollView(.horizontal, showsIndicators: false) {
        HStack(spacing: 12) {
          ForEach(model.quickWins, id: \.self) { queue in
            NavigationLink(value: CleanupRoute.queue(queue)) { QuickWinCard(model: model, queue: queue) }
              .buttonStyle(.plain)
              .accessibilityIdentifier("cleanup-queue-\(queue.rawValue)")
          }
        }
      }
      if model.trashEnabled, let trash = model.trash {
        HStack {
          Text(tr(S.cleanup_trash_holds, ["size": .text(model.words.size(wholeBytes(trash.bytes)))]))
            .font(.footnote).foregroundStyle(.secondary).accessibilityIdentifier("cleanup-trash-size")
          Spacer()
          Button(tr(S.cleanup_trash_empty)) { emptying = true }
            .disabled(trash.count == 0 || model.emptying || !model.isOnline)
            .accessibilityIdentifier("cleanup-empty-trash")
        }
      }
    }
  }

  private var teaser: some View {
    VStack(alignment: .leading, spacing: 8) {
      HStack {
        Text(tr(S.cleanup_your_year)).font(.title3.bold()).accessibilityAddTraits(.isHeader)
        Spacer()
        NavigationLink(value: CleanupRoute.year) { Text(tr(S.cleanup_see_all)) }.accessibilityIdentifier("cleanup-see-all")
      }
      if let calendar = model.calendar {
        MonthStrip(calendar: calendar, month: model.today.month, today: model.monthDay)
      }
    }
  }
}

/// Today's date: a collage, the counts, the busiest year, and Start or Resume (39.1).
struct TodayCard: View {
  let model: OverviewModel
  @Environment(\.strings) private var tr

  var body: some View {
    VStack(alignment: .leading, spacing: 10) {
      HStack(spacing: 3) {
        ForEach(model.day?.collage ?? [], id: \.id) { asset in
          CleanupTile(asset: asset, pictures: model.pictures, mark: nil)
        }
      }
      .frame(maxHeight: 160)
      .clipShape(.rect(cornerRadius: 16))
      Text(tr(S.cleanup_banner_today, ["date": .text(model.words.monthDay(model.monthDay, long: true))]).uppercased())
        .font(.caption.weight(.bold)).foregroundStyle(.secondary)
      if model.dayFailed {
        InlineError(text: tr(S.cleanup_overview_load_failed)) { Task { await model.loadDay() } }
      } else if let years = model.years {
        if years.isEmpty {
          Text(tr(S.cleanup_banner_empty)).font(.headline)
        } else if let day = model.day {
          let lines = day.lines(years, tr)
          Text(lines.count).font(.title3.bold())
          if let estimate = lines.estimate { Text(estimate).font(.subheadline).foregroundStyle(.secondary) }
          if model.todayDay?.isReviewed == true { Text(tr(S.cleanup_banner_reviewed)).font(.subheadline).foregroundStyle(.green) }
        }
        NavigationLink(value: CleanupRoute.rewind(monthDay: model.monthDay)) {
          Text(model.day?.resume.map { tr(S.cleanup_resume_position, ["decided": .text($0.decided.formatted()),
                                                                       "total": .text($0.total.formatted())]) }
            ?? tr(S.cleanup_start_todays_rewind))
            .frame(maxWidth: .infinity, minHeight: 32)
        }
        .buttonStyle(.borderedProminent)
        .disabled(years.isEmpty)
        .accessibilityIdentifier("cleanup-start-rewind")
      } else {
        Skeleton(cornerRadius: 8).frame(height: 60)
      }
    }
    .padding(14)
    .background(.background.secondary, in: .rect(cornerRadius: 22))
  }
}

/// A quick win: its cover where the web loads one, its name, count and what it frees; "All clear" when empty.
struct QuickWinCard: View {
  let model: OverviewModel
  let queue: CleanupQueue
  @Environment(\.strings) private var tr

  var body: some View {
    let isClear: Bool = if case let .loaded(count) = model.cards[queue] { count.count == 0 } else { false }
    ZStack(alignment: .bottomLeading) {
      if let cover = model.covers[queue] {
        CleanupTile(asset: cover, pictures: model.pictures, mark: nil)
      } else {
        Rectangle().fill(.tint.opacity(0.25))
          .overlay { Image(systemName: icon).font(.largeTitle).foregroundStyle(.tint) }
      }
      LinearGradient(colors: [.clear, .black.opacity(0.7)], startPoint: .center, endPoint: .bottom)
      VStack(alignment: .leading, spacing: 2) {
        Text(model.words.queue(queue)).font(.subheadline.bold())
        if case .loading = model.cards[queue] ?? .loading {
          Skeleton(cornerRadius: 4).frame(width: 64, height: 10)
        } else if let line = model.countLine(queue) {
          Text(line).font(.caption.monospacedDigit())
        }
        if case let .loaded(count) = model.cards[queue], count.isAnalysing, !isClear, let percent = count.analysedPercent {
          Text(tr(S.cleanup_analysing_percent, ["percent": .number(Int(percent.rounded()))])).font(.caption2)
        }
      }
      .foregroundStyle(.white)
      .padding(10)
    }
    .frame(width: 150, height: 190)
    .clipShape(.rect(cornerRadius: 18))
    .opacity(isClear ? 0.7 : 1)
    .accessibilityElement(children: .combine)
  }

  private var icon: String {
    switch queue {
    case .bursts: "square.stack.3d.down.right"
    case .duplicates: "plus.square.on.square"
    case .screenshots: "camera.viewfinder"
    case .blurry: "aqi.medium"
    case .spaceHogs: "externaldrive"
    case .rewind: "clock.arrow.circlepath"
    }
  }
}
#endif
