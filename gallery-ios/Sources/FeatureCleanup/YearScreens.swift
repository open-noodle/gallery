#if canImport(UIKit)
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign
import UIMotion

/// The colours of the web's calendar: green reviewed, quartile shades for photos to review, neutral for none.
enum CalendarColors {
  static func color(_ cell: YearModel.Cell, accent: Color) -> Color {
    switch cell {
    case .none: Color.secondary.opacity(0.15)
    case .reviewed: .green
    case let .toReview(level): accent.opacity([0.35, 0.35, 0.55, 0.75, 1.0][max(0, min(4, level))])
    }
  }

  /// The overview's strip uses the same cells, so the two never disagree.
  static func cell(_ calendar: CleanupCalendar, _ shades: CleanupShades, _ monthDay: Int) -> YearModel.Cell {
    guard let day = calendar.day(monthDay), day.assetCount > 0 else { return .none }
    return day.isReviewed ? .reviewed : .toReview(level: shades.level(day.assetCount))
  }
}

/// The overview's teaser: this month's days.
struct MonthStrip: View {
  let calendar: CleanupCalendar
  let month: Int
  let today: Int
  @Environment(\.accent) private var accent

  var body: some View {
    let shades = CleanupShades(calendar.days.map(\.assetCount))
    let days = (1...CalendarDay.lastDay(year: 2000, month: month).day).map { month * 100 + $0 }
    LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 3), count: 16), spacing: 3) {
      ForEach(days, id: \.self) { day in
        RoundedRectangle(cornerRadius: 3)
          .fill(CalendarColors.color(CalendarColors.cell(calendar, shades, day), accent: accent.color))
          .aspectRatio(1, contentMode: .fit)
          .overlay(RoundedRectangle(cornerRadius: 3).strokeBorder(.primary, lineWidth: day == today ? 1.5 : 0))
      }
    }
    .accessibilityHidden(true)
  }
}

/// Twelve month cards, three across; a card is the only tap target (39.6).
public struct YearScreen: View {
  @State private var model: YearModel
  @Environment(\.strings) private var tr
  @Environment(\.motionPolicy) private var policy
  @Environment(\.accent) private var accent

  public init(_ feature: CleanupFeature) { _model = State(initialValue: feature.year()) }

  public var body: some View {
    ScrollView {
      VStack(alignment: .leading, spacing: 14) {
        if let calendar = model.calendar {
          Text(tr(S.cleanup_days_reviewed, ["count": .text(calendar.daysReviewed.text(tr))])).font(.subheadline)
            .foregroundStyle(.secondary)
        } else if model.failed {
          InlineError(text: tr(S.cleanup_overview_load_failed)) { Task { await model.load() } }
        }
        Text(tr(S.cleanup_your_year_hint)).font(.footnote).foregroundStyle(.secondary)
        LazyVGrid(columns: [GridItem(.adaptive(minimum: 104), spacing: 10)], spacing: 10) {
          ForEach(1...12, id: \.self) { month in
            NavigationLink(value: CleanupRoute.month(month)) { card(month) }.buttonStyle(.plain)
          }
        }
        Legend()
      }
      .padding(16)
    }
    .navigationTitle(tr(S.cleanup_your_year))
    .inlineTitle()
    .task { await model.load() }
  }

  private func card(_ month: Int) -> some View {
    let progress = model.progress(month)
    let glows = model.glowing.contains(month)
    return VStack(alignment: .leading, spacing: 6) {
      HStack {
        Text(model.words.month(month)).font(.subheadline.bold()).lineLimit(1).minimumScaleFactor(0.7)
        Spacer(minLength: 0)
        if let progress { Text(verbatim: "\(progress.reviewed)/\(progress.days)").font(.caption2.monospacedDigit()) }
      }
      LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 2), count: 7), spacing: 2) {
        ForEach(model.days(month), id: \.self) { day in
          RoundedRectangle(cornerRadius: 2).fill(CalendarColors.color(model.cell(day), accent: accent.color))
            .aspectRatio(1, contentMode: .fit)
            .overlay(RoundedRectangle(cornerRadius: 2).strokeBorder(.primary, lineWidth: model.isToday(day) ? 1 : 0))
        }
      }
    }
    .padding(8)
    .background(.background.secondary, in: .rect(cornerRadius: Corner.medium))
    .overlay(RoundedRectangle(cornerRadius: Corner.medium).strokeBorder(
      glows ? Color.green : accent.color, lineWidth: glows || month == model.today.month ? 2 : 0))
    .shadow(color: glows && !policy.reduced ? .green.opacity(0.6) : .clear, radius: glows ? 8 : 0)
    .accessibilityElement(children: .ignore)
    .accessibilityLabel("\(model.words.month(month)), \(progress.map { "\($0.reviewed)/\($0.days)" } ?? "")")
    .accessibilityAddTraits(.isButton)
  }
}

struct Legend: View {
  @Environment(\.strings) private var tr
  @Environment(\.accent) private var accent

  var body: some View {
    ViewThatFits(in: .horizontal) {
      HStack(spacing: 14) { items }
      VStack(alignment: .leading, spacing: 6) { items }
    }
    .font(.caption)
    .foregroundStyle(.secondary)
  }

  @ViewBuilder private var items: some View {
    item(CalendarColors.color(.reviewed, accent: accent.color), tr(S.cleanup_legend_reviewed))
    item(CalendarColors.color(.toReview(level: 3), accent: accent.color), tr(S.cleanup_legend_to_review))
    item(CalendarColors.color(.none, accent: accent.color), tr(S.cleanup_legend_no_photos))
    HStack(spacing: 4) {
      RoundedRectangle(cornerRadius: 2).strokeBorder(.primary, lineWidth: 1).frame(width: 12, height: 12)
      Text(tr(S.cleanup_legend_today))
    }
  }

  private func item(_ color: Color, _ text: String) -> some View {
    HStack(spacing: 4) {
      RoundedRectangle(cornerRadius: 2).fill(color).frame(width: 12, height: 12)
      Text(text)
    }
  }
}

/// A month: large numbered day cells, ‹ › and a sideways swipe change month round the year; a day opens its sheet.
public struct MonthScreen: View {
  private let feature: CleanupFeature
  @State private var model: YearModel
  @State private var direction = 1
  @State private var rewinding: Int?
  @Environment(\.strings) private var tr
  @Environment(\.motionPolicy) private var policy
  @Environment(\.layoutDirection) private var layout
  @Environment(\.accent) private var accent

  public init(_ feature: CleanupFeature, month: Int) {
    self.feature = feature
    let model = feature.year()
    model.month = month
    _model = State(initialValue: model)
  }

  public var body: some View {
    ScrollView {
      VStack(alignment: .leading, spacing: 14) {
        if let line = model.monthLine(model.month) { Text(line).font(.subheadline).foregroundStyle(.secondary) }
        LazyVGrid(columns: Array(repeating: GridItem(.flexible(minimum: 40), spacing: 6), count: 7), spacing: 6) {
          ForEach(model.days(model.month), id: \.self) { day in
            dayCell(day)
          }
        }
        .id(model.month)
        .transition(policy.reduced ? .opacity : .push(from: direction > 0 ? .trailing : .leading))
        Legend()
      }
      .padding(16)
    }
    .gesture(DragGesture(minimumDistance: 30).onEnded { drag in
      guard abs(drag.translation.width) > abs(drag.translation.height) * 1.5 else { return }
      let forward = (drag.translation.width < 0) != (layout == .rightToLeft)
      turn(forward ? 1 : -1)
    })
    .navigationTitle(model.words.month(model.month))
    .inlineTitle()
    .toolbar {
      ToolbarItemGroup(placement: .topBarTrailing) {
        Button(tr(S.previous), systemImage: "chevron.backward") { turn(-1) }
        Button(tr(S.next), systemImage: "chevron.forward") { turn(1) }
      }
    }
    .sheet(isPresented: Binding { model.sheet != nil } set: { if !$0 { model.closeSheet() } }) {
      DaySheetView(model: model) { day in
        model.closeSheet()
        rewinding = day
      }
    }
    .navigationDestination(item: $rewinding) { SessionScreen(feature, .rewind(monthDay: $0)) }
    .task { await model.load() }
  }

  private func turn(_ by: Int) {
    direction = by
    withAnimation(policy.reduced ? policy.fade() : Motion.snappy.animation) { model.turn(by) }
  }

  private func dayCell(_ day: Int) -> some View {
    let cell = model.cell(day)
    let pops = model.popping.contains(day)
    return Button {
      Task { await model.open(day) }
    } label: {
      Text(verbatim: "\(day % 100)")
        .font(.body.monospacedDigit().weight(.semibold))
        .frame(maxWidth: .infinity, minHeight: 40)
        .aspectRatio(1, contentMode: .fit)
        .background(CalendarColors.color(cell, accent: accent.color), in: .rect(cornerRadius: Corner.small))
        .overlay(RoundedRectangle(cornerRadius: Corner.small).strokeBorder(.primary, lineWidth: model.isToday(day) ? 2 : 0))
        .scaleEffect(pops && !policy.reduced ? 1.08 : 1)
    }
    .buttonStyle(.plain)
    .accessibilityLabel(model.label(day))
  }
}

/// A day: its counts, the busiest year, up to four photos, and "Rewind this day". Another day swaps it in place.
struct DaySheetView: View {
  let model: YearModel
  let start: (Int) -> Void
  @Environment(\.strings) private var tr

  var body: some View {
    VStack(alignment: .leading, spacing: 12) {
        if let sheet = model.sheet {
          Text(model.words.monthDay(sheet.monthDay, long: true).uppercased()).font(.caption.bold()).foregroundStyle(.secondary)
          if sheet.failed {
            InlineError(text: tr(S.cleanup_overview_load_failed)) { Task { await model.open(sheet.monthDay) } }
          } else if let years = sheet.years {
            if years.isEmpty {
              Text(tr(S.cleanup_banner_empty)).font(.headline)
            } else if let photos = sheet.photos {
              let lines = photos.lines(years, tr)
              Text(lines.count).font(.title3.bold())
              if let estimate = lines.estimate { Text(estimate).foregroundStyle(.secondary) }
              if model.calendar?.day(sheet.monthDay)?.isReviewed == true {
                Text(tr(S.cleanup_banner_reviewed)).foregroundStyle(.green)
              }
              HStack(spacing: 3) {
                ForEach(photos.preview, id: \.id) { CleanupTile(asset: $0, pictures: model.pictures, mark: nil) }
              }
              .clipShape(.rect(cornerRadius: Corner.medium))
              Button { start(sheet.monthDay) } label: {
                Text(photos.resume.map {
                  tr(S.cleanup_resume_position, ["decided": .text($0.decided.text(tr)), "total": .text($0.total.text(tr))])
                } ?? tr(S.cleanup_rewind_this_day))
              }
              .button(.main, wide: true)
              .accessibilityIdentifier("cleanup-rewind-day")
            }
          } else {
            Skeleton(cornerRadius: Corner.medium).frame(height: 120)
          }
        }
        Spacer(minLength: 0)
      }
      .padding(20)
    .presentationDetents([.medium])
  }
}
#endif
