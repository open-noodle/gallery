#if canImport(UIKit)
import CoreModel
import GalleryStrings
import Observation
import SwiftUI
import UIDesign
import UIMotion

/// The grids on screen, newest last, per tab. The row of Years, Months and All steers the last one.
@MainActor @Observable public final class GridStage {
  private var grids: [String: [TimelineModel]] = [:]

  public init() {}

  public func appear(_ grid: TimelineModel, in tab: String) {
    if grids[tab]?.contains(where: { $0 === grid }) != true { grids[tab, default: []].append(grid) }
  }

  public func disappear(_ grid: TimelineModel, in tab: String) { grids[tab]?.removeAll { $0 === grid } }

  public func grid(of tab: String) -> TimelineModel? { grids[tab]?.last }
}

/// Years, Months, All, above the tab bar; folds into it while scrolling.
public struct GroupingRow: View {
  private let grid: TimelineModel
  @Environment(\.tabViewBottomAccessoryPlacement) private var place
  @Environment(\.strings) private var tr
  @Environment(\.dynamicTypeSize) private var type
  @Namespace private var ns

  public init(_ grid: TimelineModel) { self.grid = grid }

  private func title(_ m: TimelineMode) -> String {
    switch m {
    case .years: tr(S.timeline_grouping_years)
    case .months: tr(S.timeline_grouping_months)
    case .all: tr(S.timeline_grouping_all)
    }
  }

  public var body: some View {
    HStack(spacing: 0) {
      ForEach(TimelineMode.allCases, id: \.self) { m in
        Button {
          Haptics.shared.play(.tick)
          grid.go(m)
        } label: {
          Text(title(m))
            .font(.subheadline.weight(.semibold))
            .lineLimit(1)
            .minimumScaleFactor(0.6)
            // The row is as high as the system makes it.
            .dynamicTypeSize(...DynamicTypeSize.accessibility1)
            .foregroundStyle(.primary)
            .padding(.horizontal, 4)
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .background {
              if grid.mode == m { Capsule().fill(.primary.opacity(0.16)).matchedGeometryEffect(id: "on", in: ns) }
            }
            .contentShape(Capsule())
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(grid.mode == m ? .isSelected : [])
        .accessibilityIdentifier("grouping-\(m)")
      }
      if place != .inline, let menu = grid.menu {
        GridMenuButton(grid, menu).frame(width: 46).frame(maxHeight: .infinity)
      }
    }
    .padding(4)
    .accessibilityElement(children: .contain)
    .accessibilityLabel(tr(S.timeline_grouping_selector))
    // The system's word on whether the tab bar is folded; nil in a tablet's pill.
    .onChange(of: place, initial: true) { if let place { grid.barPlaced(folded: place == .inline) } }
  }
}

/// What is shown, and how.
public struct GridMenuButton: View {
  private let grid: TimelineModel
  private let menu: () -> AnyView
  @Environment(\.strings) private var tr

  public init(_ grid: TimelineModel, _ menu: @escaping () -> AnyView) {
    self.grid = grid
    self.menu = menu
  }

  public var body: some View {
    Menu {
      menu()
    } label: {
      Image(systemName: grid.isNarrowed ? "line.3.horizontal.decrease.circle.fill" : "line.3.horizontal.decrease")
        .font(.system(size: 17, weight: .semibold)).frame(minWidth: 44, minHeight: 40).contentShape(Rectangle())
    }
    .accessibilityLabel(tr(S.display_options))
    .accessibilityIdentifier("display-options")
  }
}

/// On a tablet: the same row as a pill of its own, as wide as the tab bar it sits above.
public struct GroupingPill: View {
  private let grid: TimelineModel
  @Environment(\.horizontalSizeClass) private var width
  public static let height: CGFloat = Approved.Shell.pill

  public init(_ grid: TimelineModel) { self.grid = grid }

  public var body: some View {
    // Not while searching: the count's menu has the choice.
    if width == .regular && grid.grouped && !grid.isCovered {
      VStack {
        Spacer()
        GroupingRow(grid)
          .frame(width: Approved.Shell.pillWidth, height: Approved.Shell.pillHeight)
          .glassEffect(.regular.interactive(), in: .capsule)
          .padding(.bottom, 8)
      }
      .transition(MotionPolicy.grid.reduced ? .opacity : .move(edge: .bottom).combined(with: .opacity))
    }
  }
}

/// How much higher than the prototype's place a tab's own title stands (and the grid under it starts): there its logo
/// and picture stood 12 points below those of the tabs with the system's bar, and moved when the tab changed.
public let titleLift = 12.0

/// The title rolls in the direction you scroll. What stands beside it is the page's.
public struct RollingTitle<Beside: View>: View {
  private let grid: TimelineModel
  /// Where nothing says what is on screen.
  private let name: String
  private let beside: Beside
  /// The app's own timeline: its top is the logo's.
  private let logo: Bool
  /// Search's count, in place of the title alone: what stands beside it stays.
  private let search: AnyView?
  @Environment(\.strings) private var tr

  public init(_ grid: TimelineModel, name: String, logo: Bool = false, search: AnyView? = nil, @ViewBuilder beside: () -> Beside) {
    self.grid = grid
    self.name = name
    self.logo = logo
    self.search = search
    self.beside = beside()
  }

  /// With the largest type a title still leaves the photos room.
  private let most = DynamicTypeSize.accessibility1
  /// 1 the logo, 0 the dates; below 0 before the first look.
  @State private var reveal = -1.0
  private var roll: (Double) -> ContentTransition {
    { MotionPolicy.grid.reduced ? .opacity : .numericText(value: $0) }
  }

  public var body: some View {
    HStack(alignment: .center, spacing: 10) {
      if let search { search.transition(.opacity) } else { logoOrDates.transition(.opacity) }
      Spacer(minLength: 0)
      beside
    }
    .padding(.horizontal, 18)
    .padding(.top, 2 - titleLift)
    // A window of its own on a tablet has its controls in the corner.
    .containerCornerOffset(.horizontal, sizeToFit: true)
  }

  @ViewBuilder private var logoOrDates: some View {
    let m = grid.titleMonth
    // At the very top the logo stands for the dates: pulled past the top, the stretched grid showed fewer photos, and the
    // dates changed with nothing on screen having moved. Scrolling down fades them in.
    // From the first moment, while the photos load too: "Photos" first and the logo after was a jump of its own.
    // Nearly at the top is at the top: waiting for the very top, the logo came when the scroll had all but stopped.
    let showsLogo = logo && grid.mode == .all && grid.scrollY < 24
    let hidesDates = grid.mode == .all && grid.datesOnPhotos
    // One value from logo (1) to dates (0): either way, and turned round halfway, from where it stands.
    LogoOrDates(shown: logo ? max(0, reveal) : 0, name: name, reduced: MotionPolicy.grid.reduced) {
      VStack(alignment: .leading, spacing: 0) {
        if m >= 0, grid.mode == .all, let r = grid.titleRange {
          line(r.main).contentTransition(roll(Double(r.day)))
          if !r.under.isEmpty { under(r.under).contentTransition(roll(Double(r.day))) }
        } else {
          line(title(m)).contentTransition(roll(Double(m)))
          if m >= 0 { under(text(m)).contentTransition(roll(Double(m))) }
        }
      }
      .frame(maxHeight: .infinity, alignment: .topLeading)
      // Zoomed out, the months and years on the photos say it: the title stays empty.
      .opacity(hidesDates ? 0 : 1)
      .accessibilityHidden(hidesDates)
    }
    .frame(height: 64, alignment: .topLeading)
    .accessibilityElement(children: .combine)
    .modifier(NamedWhenLogo(name: showsLogo ? name : nil))
    .accessibilityAddTraits(.isHeader)
    .accessibilityIdentifier("title")
    .onChange(of: showsLogo, initial: true) { _, now in
      // The first look: where it is, without playing.
      if reveal < 0 {
        reveal = now ? 1 : 0
        return
      }
      withAnimation(MotionPolicy.grid.fade(now ? Motion.swirlIn : Motion.swirl)) {
        reveal = now ? 1 : 0
      }
    }
  }

  private func line(_ text: String) -> some View {
    Text(text).font(.system(size: 34, weight: .bold)).kerning(-0.5).lineLimit(1).minimumScaleFactor(0.6)
  }

  private func under(_ text: String) -> some View {
    Text(text).font(.subheadline.weight(.medium)).foregroundStyle(.secondary).lineLimit(1).minimumScaleFactor(0.7)
      .dynamicTypeSize(...most)
  }

  private func title(_ m: Int) -> String {
    if m < 0 { return name }
    return switch grid.mode {
    case .years: tr(S.timeline_grouping_years)
    case .months: String(m / 12)
    case .all: grid.words.months[m % 12]
    }
  }

  private func text(_ m: Int) -> String {
    switch grid.mode {
    case .years:
      let first = grid.index.size > 0 ? grid.index.month(grid.index.size - 1) / 12 : m / 12
      return tr(S.timeline_since_year, ["count": .number(grid.index.size), "year": .text(String(first))])
    case .months: return tr(S.timeline_grouping_months)
    case .all: return String(m / 12)
    }
  }
}

/// The logo swirls into its centre and is gone just before the dates come in, and the other way round; `shown` 1 is the
/// logo, 0 the dates. One value drives both, so they never stand together and a turn halfway goes back smoothly.
struct LogoOrDates<Dates: View>: View, Animatable {
  var shown: Double
  /// The tab's name, beside the logo as on the other tabs.
  let name: String
  let reduced: Bool
  let dates: () -> Dates
  @Environment(\.goHome) private var home

  init(shown: Double, name: String, reduced: Bool, @ViewBuilder dates: @escaping () -> Dates) {
    self.shown = shown
    self.name = name
    self.reduced = reduced
    self.dates = dates
  }

  nonisolated var animatableData: Double {
    get { shown }
    set { shown = newValue }
  }

  /// The logo plays over the upper part of the way, the dates over the lower. The last petals are too small and faint to
  /// see before the logo's part ends, so the dates start just inside it: they come in as the petals go, not after a pause.
  static var logoFrom: Double { 0.4 }
  static var datesTo: Double { 0.66 }

  var body: some View {
    let p = min(1, max(0, shown))
    let mark = min(1, max(0, (p - Self.logoFrom) / (1 - Self.logoFrom)))
    // Eased out: visible at once, settling slowly.
    let d = min(1, max(0, (Self.datesTo - p) / Self.datesTo)), eased = 1 - (1 - d) * (1 - d)
    ZStack(alignment: .topLeading) {
      dates()
        .opacity(eased)
        .scaleEffect(reduced ? 1 : 0.94 + 0.06 * eased, anchor: .leading)
        .blur(radius: reduced ? 0 : (1 - eased) * 4)
        .accessibilityHidden(d == 0)
      if mark > 0 {
        // The name leaves first, the way the dates do, while the petals are still turning in.
        let n = min(1, max(0, (mark - 0.3) / 0.7)), named = n * n * (3 - 2 * n)
        // In the middle of the title's height, level with the picture beside it, and 4 points in, where the system puts the
        // other tabs' bar item: the logo stays put when the tab changes.
        HStack(spacing: 10) {
          SwirlingMark(shown: mark, turns: !reduced).frame(width: GalleryLogo.side, height: GalleryLogo.side)
            .contentShape(.rect)
            // As everywhere else, the logo goes home: here that is the top of the Photos tab.
            .onTapGesture { home?.go() }
          HomeTitle(name)
            .opacity(named)
            .blur(radius: reduced ? 0 : (1 - named) * 4)
            .scaleEffect(reduced ? 1 : 0.94 + 0.06 * named, anchor: .leading)
            .accessibilityHidden(true)
        }
        .padding(.leading, 4)
        .frame(maxHeight: .infinity, alignment: .leading)
      }
    }
  }
}

/// At the very top the title is the app's name; under it, what the dates say.
private struct NamedWhenLogo: ViewModifier {
  let name: String?
  func body(content: Content) -> some View {
    if let name { content.accessibilityLabel(name) } else { content }
  }
}

/// While photos are selected, in the title's place.
public struct SelectionHeader: View {
  private let grid: TimelineModel
  @Environment(\.strings) private var tr

  public init(_ grid: TimelineModel) { self.grid = grid }

  public var body: some View {
    HStack {
      Button {
        grid.view?.clearSelection()
      } label: {
        Image(systemName: "xmark").font(.body.weight(.semibold)).frame(width: 44, height: 44).contentShape(.circle)
      }
      .glassEffect(.regular.interactive(), in: .circle)
      .keyboardShortcut(.cancelAction)
      .accessibilityLabel(tr(S.deselect_all))
      .accessibilityIdentifier("clear-selection")
      Spacer()
      Text(tr(S.selected_count, ["count": .number(grid.selected)])).font(.headline).monospacedDigit()
        .lineLimit(1)
        .contentTransition(MotionPolicy.grid.reduced ? .opacity : .numericText(value: Double(grid.selected)))
        .animation(MotionPolicy.grid.move(Motion.snappy), value: grid.selected)
        .padding(.horizontal, 18).frame(minHeight: 44)
        .glassEffect(.regular, in: .capsule)
        .accessibilityIdentifier("selected")
      Spacer()
      Button {
        grid.view?.selectAll()
      } label: {
        Text(tr(S.all)).font(.body.weight(.semibold)).lineLimit(1).frame(minWidth: 28).padding(.horizontal, 10).frame(minHeight: 44)
          .contentShape(.capsule)
      }
      .glassEffect(.regular.interactive(), in: .capsule)
      .keyboardShortcut("a")
      .accessibilityLabel(tr(S.select_all))
      .accessibilityIdentifier("select-all")
    }
    .dynamicTypeSize(...DynamicTypeSize.accessibility2)
    .padding(.horizontal, 16)
    .padding(.top, 4 - titleLift)
    .containerCornerOffset(.horizontal, sizeToFit: true)
  }
}

/// Where photos will be, while nothing is known of them yet: squares at the zoom the photos will come at, with a light passing
/// over them again and again so that a long load does not look stuck. Still under Reduce Motion.
public struct GridSkeleton: View {
  private let head: CGFloat
  private let level: Int
  @State private var isOn = false
  @Environment(\.motionPolicy) private var policy

  public init(head: CGFloat, level: Int = Density.initial) {
    self.head = head
    self.level = level
  }

  public var body: some View {
    GeometryReader { _ in
      TimelineView(.animation(paused: policy.reduced || !isOn)) { time in
        Canvas { c, size in
          let columns = Density.columns(level, width: Double(size.width)), gap = Density.gap(level)
          let cell = (size.width - gap * Double(columns - 1)) / Double(columns)
          var squares = Path()
          var y = Double(head)
          while y < size.height {
            for k in 0..<columns { squares.addRect(CGRect(x: Double(k) * (cell + gap), y: y, width: cell, height: cell)) }
            y += cell + gap
          }
          c.fill(squares, with: .color(.gray.opacity(0.16)))
          if policy.reduced { return }
          // A slanted band of light from the leading top to the trailing bottom, eased in and out, then again.
          let t = time.date.timeIntervalSinceReferenceDate.truncatingRemainder(dividingBy: Motion.shimmer) / Motion.shimmer
          let e = t * t * (3 - 2 * t), band = 0.35
          let mid = -band + e * (1 + 2 * band)
          let at = { (x: Double) in min(1, max(0, x)) }
          let light = Color.primary.opacity(0.07)
          c.fill(
            squares,
            with: .linearGradient(
              Gradient(stops: [
                .init(color: .clear, location: 0), .init(color: .clear, location: at(mid - band / 2)),
                .init(color: light, location: at(mid)), .init(color: .clear, location: at(mid + band / 2)),
                .init(color: .clear, location: 1),
              ]),
              startPoint: CGPoint(x: 0, y: head), endPoint: CGPoint(x: size.width, y: head + size.width)))
        }
      }
      .opacity(isOn ? 1 : 0)
    }
    .ignoresSafeArea()
    .accessibilityHidden(true)
    // A start that takes a moment shows nothing first, rather than two things.
    .task {
      try? await Task.sleep(for: .seconds(Motion.slow / 2))
      if !Task.isCancelled { withAnimation(MotionPolicy.grid.fade(Motion.base)) { isOn = true } }
    }
  }
}
#endif
