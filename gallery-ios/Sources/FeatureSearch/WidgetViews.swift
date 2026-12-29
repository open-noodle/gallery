#if canImport(UIKit)
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign
import UIMotion
import UITimeline

// What a widget shows at each size: the generic contents every widget gets, and the custom
// ones of People, When, Places, Rating's Row and Text's Row. Values inside a widget apply at once; what
// is not a value lets the tap through to the card, which opens the picker.

/// A widget's symbol and name, and what it is set to at the right: the button that opens the picker. A button of its own, so
/// that a tap on the name never goes to a value just under it.
struct WidgetHeader: View {
  let c: WidgetContext
  var value: String?
  @Environment(\.strings) private var tr

  var body: some View {
    Button(action: c.open) {
      HStack(spacing: 5) {
        Image(systemName: c.widget.symbol(c.filters)).font(.footnote.weight(.semibold)).symbolSays(c.name(tr))
        Text(c.name(tr)).font(.footnote.weight(.semibold)).lineLimit(1)
        Spacer(minLength: 4)
        if let value { Text(value).font(.footnote).foregroundStyle(.secondary).lineLimit(1) }
      }
      .contentShape(.rect)
    }
    .buttonStyle(.plain)
    // The button is the one element: wrapped in another, its name was there three times.
    .accessibilityLabel(c.name(tr))
    .accessibilityValue(SearchWords.values(c.widget.accessibilityValue(c.filters), tr))
    .accessibilityAddTraits(c.isActive ? [.isButton, .isSelected] : .isButton)
    .accessibilityAction { c.open() }
    .accessibilityIdentifier("widget-\(c.widget.id.rawValue)-open")
  }
}

extension WidgetContext {
  /// The name, short where the widget is narrow.
  func name(_ tr: Strings) -> String {
    SearchWords.key(size.columns <= 2 && size.rows == 1 ? widget.shortName : widget.name, tr)
  }

  /// What a tile says while it is on: its first value, and how many more ("Anna +1").
  func short(_ tr: Strings) -> String {
    // A fixed choice in the words it is offered in.
    if widget.optionsFrom == .fixed, let one = all?.first(where: { chosen.contains($0.id) }) { return SearchWords.text(one.label, tr) }
    let tokens = widget.tokens(filters)
    guard let first = tokens.first, widget.kind != .toggle else { return SearchWords.key(widget.shortName, tr) }
    return SearchWords.text(first.text, tr) + (tokens.count > 1 ? " +\(tokens.count - 1)" : "")
  }

  /// The first `n` values of the list, in its own order, so that nothing moves under the finger; a chosen value the first
  /// `n` leave out takes the first places. A city or a model only when chosen.
  func first(_ n: Int) -> [WidgetOption]? {
    guard let all else { return nil }
    let chosen = self.chosen
    let top = Array(all.filter { $0.parent == nil }.prefix(n)), shown = Set(top.map(\.id))
    let missing = all.filter { chosen.contains($0.id) && !shown.contains($0.id) }
    return Array((missing + top.filter { !missing.contains($0) }).prefix(n))
  }

  /// Greyed: nothing would be left with it (#910).
  func isEmpty(_ option: WidgetOption) -> Bool { option.count == 0 && !chosen.contains(option.id) }

  func identifier(_ option: WidgetOption, _ tr: Strings) -> String {
    "value-\(widget.id.rawValue)-\(SearchWords.text(option.label, tr))"
  }
}

/// A value as a tag chip: chosen ones filled.
struct ValueChip: View {
  let c: WidgetContext
  let option: WidgetOption
  @Environment(\.strings) private var tr
  @Environment(\.accent) private var accent

  var body: some View {
    let chosen = c.chosen.contains(option.id)
    TagChip(SearchWords.text(option.label, tr), isOn: chosen, compact: true, open: { c.pick(option) })
      // A chosen value turns its widget on: on the accent, the chip is filled with the contents' colour and its words are
      // the accent's; the others keep the contents' colour.
      .foregroundStyle(chosen ? accent.color : c.isActive ? c.ink : Color.primary)
      .disabled(c.isEmpty(option))
      .opacity(c.isEmpty(option) ? 0.4 : 1)
      .accessibilityElement(children: .combine)
      .accessibilityAddTraits(chosen ? [.isButton, .isSelected] : .isButton)
      .accessibilityIdentifier(c.identifier(option, tr))
  }
}

/// A value as a line: its name, its count at the right; bold when chosen.
struct ValueLine: View {
  let c: WidgetContext
  let option: WidgetOption
  var indented = false
  @Environment(\.strings) private var tr

  var body: some View {
    let chosen = c.chosen.contains(option.id)
    Button {
      c.pick(option)
    } label: {
      HStack(spacing: 6) {
        // A name too long shrinks rather than being cut short ("Port…"); the count stays whole.
        Text(SearchWords.text(option.label, tr)).fontWeight(chosen ? .bold : .regular).lineLimit(1).minimumScaleFactor(0.6)
        Spacer(minLength: 4)
        Text(SearchWords.number(option.count, tr)).foregroundStyle(.secondary).monospacedDigit().lineLimit(1).fixedSize()
      }
      .font(.footnote)
      .padding(.leading, indented ? 12 : 0)
      .frame(minHeight: 18)
      .contentShape(.rect)
    }
    .buttonStyle(.plain)
    .disabled(c.isEmpty(option))
    .opacity(c.isEmpty(option) ? 0.4 : 1)
    .accessibilityAddTraits(chosen ? .isSelected : [])
    .accessibilityIdentifier(c.identifier(option, tr))
  }
}

/// The lines of a list still on its way: the app's skeleton, never a spinner.
struct SkeletonLines: View {
  let count: Int
  var body: some View {
    VStack(alignment: .leading, spacing: 6) {
      ForEach(0..<count, id: \.self) { n in
        Skeleton(cornerRadius: Corner.small).frame(width: CGFloat(60 + (n * 37) % 70), height: 12)
      }
    }
  }
}

// MARK: Generic contents

struct GenericWidget: View {
  let c: WidgetContext
  @Environment(\.strings) private var tr
  @Environment(\.dynamicTypeSize) private var type

  var body: some View {
    switch c.size {
    case .tile: tile
    case .strip: strip
    case .small: list(4, columns: 1)
    case .row: row
    // One column at accessibility text sizes, where two cut every name short.
    case .medium: list(6, columns: type.isAccessibilitySize ? 1 : 2)
    case .large: list(12, columns: type.isAccessibilitySize ? 1 : 2, all: true)
    }
  }

  /// The symbol, and the name or the value when set.
  private var tile: some View {
    Button(action: c.open) {
      Group {
        if c.widget.kind == .toggle {
          // A name of several words goes on two lines when one is too short, under a smaller symbol.
          ViewThatFits(in: .horizontal) {
            tileFace(.title3, lines: 1).fixedSize()
            tileFace(.footnote, lines: 2)
          }
        } else {
          tileFace(.title3, lines: 1)
        }
      }
      .frame(maxWidth: .infinity, maxHeight: .infinity)
      .contentShape(.rect)
    }
    .buttonStyle(.plain)
    // The button is the one element: wrapped in another, its name was there twice and its symbol said "Love".
    .accessibilityLabel(SearchWords.key(c.widget.name, tr))
    .accessibilityValue(SearchWords.values(c.widget.accessibilityValue(c.filters), tr))
    .accessibilityAddTraits(c.isActive ? [.isButton, .isSelected] : .isButton)
    .accessibilityAction { c.open() }
    .accessibilityIdentifier("widget-\(c.widget.id.rawValue)-open")
  }

  private func tileFace(_ symbol: Font, lines: Int) -> some View {
    VStack(spacing: lines == 1 ? 3 : 1) {
      Image(systemName: c.widget.symbol(c.filters)).font(symbol.weight(.medium)).symbolSays(SearchWords.key(c.widget.name, tr))
      Text(c.isActive ? c.short(tr) : SearchWords.key(c.widget.shortName, tr))
        .font(.caption2.weight(.semibold)).lineLimit(lines).minimumScaleFactor(0.8).multilineTextAlignment(.center)
    }
  }

  /// Name and value; a toggle's switch and count; a list's first values as chips.
  @ViewBuilder private var strip: some View {
    if c.widget.kind == .toggle {
      toggle
    } else if c.widget.optionsFrom == .none {
      VStack(alignment: .leading, spacing: 4) {
        WidgetHeader(c: c)
        Text(c.isActive ? SearchWords.values(c.widget.accessibilityValue(c.filters), tr) : " ")
          .font(.footnote).foregroundStyle(.secondary).lineLimit(1)
      }
    } else {
      VStack(alignment: .leading, spacing: 4) {
        WidgetHeader(c: c)
        chips(3)
      }
    }
  }

  private var toggle: some View {
    VStack(alignment: .leading, spacing: 2) {
      HStack {
        WidgetHeader(c: c)
        Toggle(SearchWords.key(c.widget.name, tr), isOn: Binding(get: { c.isActive }, set: { _ in c.open() }))
          .labelsHidden()
          .controlSize(.mini)
          .tint(c.isActive ? c.ink.opacity(0.45) : Color.accentColor)
          .accessibilityIdentifier("switch-\(c.widget.id.rawValue)")
      }
      if let count = c.all?.first?.count {
        Text(tr(S.memory_assets_count, ["count": .number(count)])).font(.caption).foregroundStyle(.secondary)
      }
    }
  }

  /// Segments where there are four choices or fewer, scrolling chips otherwise.
  /// A segmented control has no room under the name in one row of the grid: it stands beside it.
  @ViewBuilder private var row: some View {
    if c.widget.kind == .toggle {
      toggle.frame(maxHeight: .infinity)
    } else if c.widget.kind == .single, let all = c.all, all.count <= 3 {
      HStack(spacing: 10) {
        WidgetHeader(c: c).fixedSize()
        Picker(SearchWords.key(c.widget.name, tr), selection: Binding(
          get: { c.chosen.first ?? "" },
          set: { id in
            Haptics.shared.play(.tick)
            if id.isEmpty { c.model.clear(c.widget.id) } else if let option = all.first(where: { $0.id == id }) { c.pick(option) }
          }
        )) {
          Text(tr(S.all)).tag("")
          ForEach(all, id: \.id) { option in Text(SearchWords.text(option.label, tr)).tag(option.id) }
        }
        .pickerStyle(.segmented)
        .accessibilityIdentifier("segments-\(c.widget.id.rawValue)")
      }
      .frame(maxHeight: .infinity)
    } else {
      VStack(alignment: .leading, spacing: 4) {
        WidgetHeader(c: c)
        ScrollView(.horizontal, showsIndicators: false) { chipsRow(20) }.scrollClipDisabled()
      }
    }
  }

  /// As many whole chips as fit, never one cut short.
  private func chips(_ n: Int) -> some View {
    ViewThatFits(in: .horizontal) {
      chipsRow(n).fixedSize()
      chipsRow(max(1, n - 1)).fixedSize()
      chipsRow(1)
    }
    .frame(maxWidth: .infinity, alignment: .leading)
  }

  @ViewBuilder private func chipsRow(_ n: Int) -> some View {
    if let shown = c.first(n) {
      HStack(spacing: 4) { ForEach(shown, id: \.id) { ValueChip(c: c, option: $0) } }
    } else {
      Skeleton(cornerRadius: Corner.small).frame(width: 90, height: 18)
    }
  }

  /// `n` options with counts, in `columns`; "View All" opens the picker.
  private func list(_ n: Int, columns: Int, all: Bool = false) -> some View {
    VStack(alignment: .leading, spacing: 4) {
      WidgetHeader(c: c)
      if let shown = c.first(n) {
        LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 14, alignment: .leading), count: columns), spacing: 2) {
          ForEach(shown, id: \.id) { ValueLine(c: c, option: $0) }
        }
        if all, (c.all?.count ?? 0) > n {
          Button(tr(S.view_all), action: c.open).font(.footnote.weight(.semibold)).buttonStyle(.plain).foregroundStyle(.tint)
            .accessibilityIdentifier("widget-\(c.widget.id.rawValue)-all")
        }
      } else {
        SkeletonLines(count: min(n, 4))
      }
      Spacer(minLength: 0)
    }
  }
}

// MARK: Custom contents

/// Faces: Small four without names, Medium a row of five with names, Large twelve with names. The chosen come first,
/// ringed.
struct PeopleWidget: View {
  let c: WidgetContext
  @Environment(\.strings) private var tr

  private var many: Int { c.size == .small ? 4 : c.size == .medium ? 5 : 12 }
  private var columns: Int { c.size == .small ? 2 : c.size == .medium ? 5 : 4 }
  /// Faces grow with the text, as the cells do.
  @ScaledMetric(relativeTo: .footnote) private var unit: CGFloat = 1
  private var side: CGFloat { (c.size == .small ? 38 : 44) * min(unit, 1.6) }

  var body: some View {
    let chosen = c.filters.people
    VStack(alignment: .leading, spacing: 6) {
      WidgetHeader(c: c, value: c.size != .small && !chosen.isEmpty ? tr(S.selected_count, ["count": .number(chosen.count)]) : nil)
      LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 4), count: columns), spacing: c.size == .large ? 10 : 6) {
        if let people = people(chosen) {
          ForEach(people, id: \.id) { face($0) }
        } else {
          ForEach(0..<many, id: \.self) { _ in Skeleton().clipShape(.circle).frame(width: side, height: side) }
        }
      }
      .frame(maxHeight: .infinity)
    }
  }

  /// The chosen, then the most photographed of what is left.
  private func people(_ chosen: [SearchPerson]) -> [WidgetOption]? {
    guard let all = c.all else { return chosen.isEmpty ? nil : chosenOptions(chosen, []) }
    let picked = chosenOptions(chosen, all), ids = Set(picked.map(\.id))
    return Array((picked + all.filter { !ids.contains($0.id) }).prefix(many))
  }

  private func chosenOptions(_ chosen: [SearchPerson], _ all: [WidgetOption]) -> [WidgetOption] {
    chosen.map { person in
      all.first { $0.id == person.filterId } ?? WidgetOption(id: person.filterId, label: .verbatim(person.name), face: person.profile)
    }
  }

  private func face(_ option: WidgetOption) -> some View {
    let chosen = c.chosen.contains(option.id), name = SearchWords.text(option.label, tr)
    return Button {
      c.pick(option)
    } label: {
      VStack(spacing: 2) {
        FaceCircle(model: c.model, profile: option.face, isPet: option.symbol == "pawprint", side: side)
          .padding(chosen ? 2.5 : 0)
          .overlay { if chosen { Circle().strokeBorder(.tint, lineWidth: 2.5) } }
        if c.size != .small {
          Text(name.isEmpty ? tr(S.cmdk_unnamed_person) : name).font(.caption2).lineLimit(1)
        }
      }
      .frame(maxWidth: .infinity)
      .contentShape(.rect)
    }
    .buttonStyle(.plain)
    .disabled(c.isEmpty(option))
    .opacity(c.isEmpty(option) ? 0.35 : 1)
    .accessibilityLabel(name.isEmpty ? tr(S.cmdk_unnamed_person) : name)
    .accessibilityValue(SearchWords.number(option.count, tr))
    .accessibilityAddTraits(chosen ? .isSelected : [])
    .accessibilityIdentifier("value-people-\(name)")
  }
}

/// Years as bars, oldest at the left, each tapped for its year; Large adds the months of the chosen year.
struct WhenWidget: View {
  let c: WidgetContext
  @Environment(\.strings) private var tr

  var body: some View {
    let date = c.filters.date
    VStack(alignment: .leading, spacing: 4) {
      WidgetHeader(c: c, value: date.map { SearchWords.date($0, tr) } ?? (c.size == .small ? nil : tr(S.filter_sheet_deep_when_any_year)))
      if let months = c.options.lists.months {
        let years = Array(WhenSheet(months).years.prefix(c.size == .small ? 8 : 14).reversed())
        bars(years, date)
        if let first = years.first, let last = years.last {
          HStack {
            Text(verbatim: "\(first.year)")
            Spacer()
            Text(verbatim: "\(last.year)")
          }
          .font(.caption2).foregroundStyle(.secondary).monospacedDigit()
          .accessibilityHidden(true)
        }
        if c.size == .large, let year = shownYear(date, years) { monthCells(year, months, date) }
      } else {
        Skeleton(cornerRadius: Corner.small).frame(maxHeight: .infinity)
      }
    }
  }

  private func bars(_ years: [WhenSheet.Year], _ date: SearchDate?) -> some View {
    let most = max(1, years.map(\.count).max() ?? 1)
    return GeometryReader { box in
      HStack(alignment: .bottom, spacing: 3) {
        ForEach(years, id: \.year) { year in
          let chosen = date.map { Self.year(of: $0) == year.year } ?? false
          Button {
            Haptics.shared.play(.tick)
            c.model.filters { $0.date = WhenSheet.toggled(.year(year.year), $0.date) }
          } label: {
            RoundedRectangle(cornerRadius: 3)
              .fill(chosen ? AnyShapeStyle(.tint) : AnyShapeStyle(.quaternary))
              .frame(height: max(4, box.size.height * CGFloat(year.count) / CGFloat(most)))
              .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .bottom)
              .contentShape(.rect)
          }
          .buttonStyle(.plain)
          .accessibilityLabel(Text(verbatim: "\(year.year)"))
          .accessibilityValue(SearchWords.number(year.count, tr))
          .accessibilityAddTraits(chosen ? .isSelected : [])
          .accessibilityIdentifier("value-when-\(year.year)")
        }
      }
    }
    .frame(maxHeight: c.size == .large ? 96 : .infinity)
  }

  /// The year a date is in, for its bar.
  static func year(of date: SearchDate) -> Int? {
    switch date {
    case let .year(year), let .month(year, _): year
    default: nil
    }
  }

  private func shownYear(_ date: SearchDate?, _ years: [WhenSheet.Year]) -> Int? { date.flatMap(Self.year) ?? years.last?.year }

  private func monthCells(_ year: Int, _ months: [SearchMonth], _ date: SearchDate?) -> some View {
    VStack(alignment: .leading, spacing: 4) {
      Text(verbatim: "\(year)").font(.footnote.weight(.semibold))
      LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 4), count: 6), spacing: 4) {
        ForEach(1...12, id: \.self) { month in
          let count = months.first { $0.year == year && $0.month == month }?.count ?? 0
          let chosen = date == .month(year: year, month: month)
          Button {
            Haptics.shared.play(.tick)
            c.model.filters { $0.date = WhenSheet.toggled(.month(year: year, month: month), $0.date) }
          } label: {
            Text(SearchWords.monthName(month, tr, short: true)).font(.caption)
              .frame(maxWidth: .infinity, minHeight: 24)
              .background(RoundedRectangle(cornerRadius: Corner.small).fill(chosen ? AnyShapeStyle(.tint) : AnyShapeStyle(.quaternary)))
              .foregroundStyle(chosen ? AnyShapeStyle(.background) : AnyShapeStyle(.primary))
              .contentShape(.rect)
          }
          .buttonStyle(.plain)
          .disabled(count == 0 && !chosen)
          .opacity(count == 0 && !chosen ? 0.35 : 1)
          .accessibilityLabel("\(SearchWords.monthName(month, tr)) \(year)")
          .accessibilityValue(SearchWords.number(count, tr))
          .accessibilityAddTraits(chosen ? .isSelected : [])
          .accessibilityIdentifier("value-when-\(year)-\(month)")
        }
      }
    }
  }
}

/// Small three countries, Medium six places by count in two columns, Large countries with their cities.
struct PlacesWidget: View {
  let c: WidgetContext
  @Environment(\.strings) private var tr
  @Environment(\.dynamicTypeSize) private var type

  var body: some View {
    VStack(alignment: .leading, spacing: 4) {
      WidgetHeader(c: c, value: c.size == .small ? nil : c.filters.place?.label)
      if let all = c.all {
        switch c.size {
        case .medium:
          // One column at accessibility text sizes, where two cut "Portugal" to "Port…".
          let columns = Array(repeating: GridItem(.flexible(), spacing: 14, alignment: .leading), count: type.isAccessibilitySize ? 1 : 2)
          LazyVGrid(columns: columns, spacing: 2) {
            ForEach(byCount(all).prefix(6), id: \.id) { ValueLine(c: c, option: $0) }
          }
        case .large:
          ForEach(all.prefix(9), id: \.id) { ValueLine(c: c, option: $0, indented: $0.parent != nil) }
          if all.count > 9 {
            Button(tr(S.view_all), action: c.open).font(.footnote.weight(.semibold)).buttonStyle(.plain).foregroundStyle(.tint)
              .accessibilityIdentifier("widget-places-all")
          }
        default:
          ForEach(all.filter { $0.parent == nil }.prefix(3), id: \.id) { ValueLine(c: c, option: $0) }
        }
      } else {
        SkeletonLines(count: 3)
      }
      Spacer(minLength: 0)
    }
  }

  /// Countries and cities together, the most photographed first; a country's own order breaks a tie.
  private func byCount(_ all: [WidgetOption]) -> [WidgetOption] {
    all.enumerated().sorted { a, b in
      let x = a.element.count ?? 0, y = b.element.count ?? 0
      return x != y ? x > y : a.offset < b.offset
    }.map(\.element)
  }
}

/// Five stars in the accent: at least that many.
struct RatingWidget: View {
  let c: WidgetContext
  @Environment(\.strings) private var tr

  var body: some View {
    let stars = c.filters.minRating
    VStack(alignment: .leading, spacing: 2) {
      WidgetHeader(c: c, value: stars.map { tr(S.filter_chip_rating, ["rating": .number($0)]) })
      StarRow(stars, font: .title3) { set in
        Haptics.shared.play(.tick)
        c.model.filters { $0.minRating = set }
      }
      .accessibilityElement(children: .ignore)
      .accessibilityLabel(SearchWords.key(c.widget.name, tr))
      .accessibilityValue(stars.map { tr(S.filter_chip_rating, ["rating": .number($0)]) } ?? tr(S.filter_sheet_deep_rating_any))
      .accessibilityAdjustableAction { direction in
        let now = stars ?? 0
        let next = direction == .increment ? min(5, now + 1) : max(0, now - 1)
        c.model.filters { $0.minRating = next == 0 ? nil : next }
      }
      .accessibilityIdentifier("value-rating-stars")
    }
  }
}

/// One field, and a menu to say which text it searches: in the photo, the file name or the description.
struct TextWidget: View {
  let c: WidgetContext
  @State private var input = Input.ocr
  @State private var typed = ""
  @FocusState private var isFocused: Bool
  @Environment(\.strings) private var tr

  enum Input: CaseIterable { case ocr, fileName, description }

  var body: some View {
    let canEdit = c.model.session?.state.canEditFileNameAndDescription ?? true
    // The field takes what the card has left under its name, never more than the card: a fixed height pushed it into the
    // card's round bottom corners at every text size. A capsule, so its ends follow the card's corners at the same margin.
    VStack(alignment: .leading, spacing: 3) {
      HStack {
        WidgetHeader(c: c)
        Menu {
          Picker(SearchWords.key(c.widget.name, tr), selection: $input) {
            ForEach(Input.allCases, id: \.self) { input in
              Text(title(input)).tag(input).disabled(input != .ocr && !canEdit)
            }
          }
          .pickerStyle(.inline)
        } label: {
          HStack(spacing: 2) {
            Text(title(input))
            Image(systemName: "chevron.up.chevron.down").imageScale(.small).symbolSays(title(input))
          }
          .font(.footnote)
          .foregroundStyle(.secondary)
        }
        .accessibilityIdentifier("widget-text-input")
      }
      TextField(title(input), text: $typed)
        .font(.footnote)
        .submitLabel(.search)
        .focused($isFocused)
        .onSubmit(apply)
        .padding(.horizontal, 10)
        .frame(maxHeight: .infinity)
        .background(.fill.tertiary, in: .capsule)
        .accessibilityIdentifier("widget-text-field")
    }
    .frame(maxHeight: .infinity, alignment: .top)
    .onAppear { typed = value(input) }
    .onChange(of: input) { _, now in typed = value(now) }
    .onChange(of: isFocused) { _, now in if !now { apply() } }
  }

  private func title(_ input: Input) -> String {
    switch input {
    case .ocr: tr(S.search_mode_text_ocr)
    case .fileName: tr(S.filename)
    case .description: tr(S.description)
    }
  }

  private func value(_ input: Input) -> String {
    switch input {
    case .ocr: c.filters.text.ocr ?? ""
    case .fileName: c.filters.text.fileName ?? ""
    case .description: c.filters.text.description ?? ""
    }
  }

  private func apply() {
    let kept: String? = typed.trimmingCharacters(in: .whitespaces).isEmpty ? nil : typed
    guard kept != (value(input).isEmpty ? nil : value(input)) else { return }
    let input = input
    c.model.filters { filters in
      switch input {
      case .ocr: filters.text.ocr = kept
      case .fileName: filters.text.fileName = kept
      case .description: filters.text.description = kept
      }
    }
  }
}
#endif
