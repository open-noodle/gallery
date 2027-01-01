#if canImport(UIKit)
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign
import UIMotion
import UITimeline

/// What a picker draws from: the open search, the widget, and what is typed in its search field.
@MainActor struct PickerContext {
  let model: SearchSessionModel
  let widget: SearchWidget
  let typed: String

  var filters: SearchFilters { model.session?.state.filters ?? SearchFilters() }
  var options: SearchOptions { model.options.options }
}

/// A widget's own picker (`picker: .custom`): its view, and whether the sheet gives it the search field.
struct PickerView {
  /// The field's words, or the plain "Search".
  var prompt: StringKey?
  /// False where the view has inputs of its own (Text's three fields).
  var hasSearch = true
  let draw: @MainActor (PickerContext) -> AnyView
}

/// The pickers of the widgets that have their own; every other widget opens the generic picker. Adding a widget adds a line
/// here only if it has a picker of its own.
@MainActor enum SearchPickers {
  static let views: SearchWidgetViews<PickerView> = {
    var views = SearchWidgetViews<PickerView>()
    views.registerPicker(.people, PickerView(prompt: S.filter_search_people) { AnyView(PeoplePicker(c: $0)) })
    views.registerPicker(.when, PickerView(hasSearch: false) { AnyView(WhenPicker(c: $0)) })
    views.registerPicker(.places, PickerView(prompt: S.filter_sheet_picker_search_places_hint) { AnyView(PlacesPicker(c: $0)) })
    views.registerPicker(.tags, PickerView(prompt: S.filter_sheet_picker_search_tags_hint) { c in
      // Several tags: any of them while browsing, all of them with a text query.
      AnyView(GenericPicker(c: c, hint: c.model.session?.state.tagsMatchAll == true ? S.search_mode_tags_all_hint : S.search_mode_tags_any_hint))
    })
    views.registerPicker(.text, PickerView(hasSearch: false) { AnyView(TextPicker(c: $0)) })
    return views
  }()

  static func view(_ widget: SearchWidget) -> PickerView {
    views.picker(widget) { PickerView { AnyView(GenericPicker(c: $0, hint: nil)) } }
  }
}

/// A pull-up picker, built like every sheet of the app: its widget's name and the total, Clear while the
/// filter is set, ✓ to close. Medium and large, and the results above stay usable up to medium. Choices apply at once.
struct PickerSheet: View {
  let model: SearchSessionModel
  let widget: SearchWidget
  let close: () -> Void
  @State private var typed = ""
  @State private var isSearching = false
  @State private var detent = PresentationDetent.medium
  @Environment(\.strings) private var tr

  var body: some View {
    let view = SearchPickers.view(widget)
    let context = PickerContext(model: model, widget: widget, typed: typed)
    NavigationStack {
      Group {
        if widget.searchable && view.hasSearch {
          view.draw(context)
            .searchable(
              text: $typed, isPresented: $isSearching, placement: .navigationBarDrawer(displayMode: .always),
              prompt: tr(view.prompt ?? S.search))
        } else {
          view.draw(context)
        }
      }
      // The list starts under the title and the field, not a section's height lower; its sections sit close.
      .contentMargins(.top, 8, for: .scrollContent)
      .listSectionSpacing(.compact)
      .pageColor()
      .navigationTitle(SearchWords.key(widget.name, tr))
      .navigationSubtitle(model.count(nil, strings: tr))
      .inlineTitle()
      .toolbar {
        if let state = model.session?.state, widget.isActive(state.filters) {
          ToolbarItem(placement: .cancellationAction) {
            Button(tr(S.clear)) { model.clear(widget.id) }.accessibilityIdentifier("picker-clear")
          }
        }
        ConfirmButton(action: close)
      }
    }
    .presentationDetents([.medium, .large], selection: $detent)
    .presentationBackgroundInteraction(.enabled(upThrough: .medium))
    .presentationContentInteraction(.scrolls)
    // The keyboard would cover the list at half height: searching pulls the sheet up.
    .onChange(of: isSearching) { _, now in if now { detent = .large } }
    .accessibilityIdentifier("picker-\(widget.id.rawValue)")
  }
}

/// Every other widget's picker: its options with counts, a checkmark on the chosen, searched by fuzzy matching
/// when the list grows with the library. A city or a model sits under its country or make.
struct GenericPicker: View {
  let c: PickerContext
  let hint: StringKey?
  @Environment(\.strings) private var tr

  var body: some View {
    List {
      if let all = c.widget.options(c.options) {
        let rows = rows(all)
        if rows.isEmpty, !Fuzzy.words(c.typed).isEmpty {
          ContentUnavailableView.search(text: c.typed).listRowBackground(Color.clear)
        } else {
          Section {
            ForEach(rows, id: \.id) { option in OptionRow(c: c, option: option, indented: option.parent != nil && isTree) }
          } footer: {
            if let hint { Text(tr(hint)) }
          }
        }
      } else if c.options.hasError {
        Notice(tr(S.search_mode_options_failed), .problem)
      } else {
        SkeletonRows()
      }
    }
    .accessibilityIdentifier("picker-list")
  }

  /// Unfolded as a tree while nothing is typed; ranked by the fuzzy score while something is, a city or a model found by its
  /// own name with its country's or make's.
  private var isTree: Bool { Fuzzy.words(c.typed).isEmpty }

  private func rows(_ all: [WidgetOption]) -> [WidgetOption] {
    guard c.widget.searchable, !isTree else { return all }
    let names = Dictionary(all.map { ($0.id, SearchWords.text($0.label, tr)) }) { a, _ in a }
    return Fuzzy.ranked(all, c.typed, name: { option in
      [option.parent.flatMap { names[$0] }, names[option.id]].compactMap(\.self).joined(separator: " ")
    }, count: \.count)
  }
}

/// One option: its symbol or face, its name, its count, and a checkmark when chosen. Greyed where it would leave nothing
/// (#910).
struct OptionRow: View {
  let c: PickerContext
  let option: WidgetOption
  var indented = false
  @Environment(\.strings) private var tr

  var body: some View {
    let chosen = c.widget.selected(c.filters).contains(option.id)
    let empty = option.count == 0 && !chosen
    Button {
      Haptics.shared.play(.tick)
      c.model.select(option, in: c.widget)
    } label: {
      HStack(spacing: 12) {
        if let face = option.face {
          FaceCircle(model: c.model, profile: face, isPet: option.symbol == "pawprint", side: 32)
        } else if let symbol = option.symbol {
          Image(systemName: symbol).foregroundStyle(.tint).frame(width: 28).accessibilityHidden(true)
        }
        WordsLine(name: SearchWords.text(option.label, tr)) { CountAndCheck(count: option.count, chosen: chosen) }
      }
      .padding(.leading, indented ? 24 : 0)
      .contentShape(.rect)
    }
    .buttonStyle(.plain)
    .disabled(empty)
    .opacity(empty ? 0.4 : 1)
    .accessibilityAddTraits(chosen ? .isSelected : [])
    .accessibilityIdentifier("option-\(SearchWords.text(option.label, tr))")
  }
}

/// What stands at the end of a value's row: how many photos, and a checkmark when it is chosen.
struct CountAndCheck: View {
  let count: Int?
  let chosen: Bool
  @Environment(\.strings) private var tr

  var body: some View {
    HStack {
      Text(SearchWords.number(count, tr)).foregroundStyle(.secondary).monospacedDigit()
      Image(systemName: "checkmark").font(.body.weight(.semibold)).foregroundStyle(.tint).opacity(chosen ? 1 : 0)
        .accessibilityHidden(true)
    }
  }
}

/// A list still on its way: the app's skeleton in its rows' shape, never a spinner.
struct SkeletonRows: View {
  var body: some View {
    ForEach(0..<6, id: \.self) { n in
      HStack {
        Skeleton(cornerRadius: Corner.small).frame(width: CGFloat(90 + (n * 37) % 80), height: 16)
        Spacer()
        Skeleton(cornerRadius: Corner.small).frame(width: 28, height: 16)
      }
      .frame(minHeight: 28)
    }
  }
}

#endif
