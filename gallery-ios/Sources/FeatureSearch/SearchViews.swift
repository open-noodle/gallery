#if canImport(UIKit)
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign
import UIMotion
import UITimeline

/// The count of the results, where the page's title draws: a menu of what the page shows, Years, Months or
/// All, and of the sort. On a page with a navigation bar it is the line under the page's name.
struct SearchCount: View {
  let model: SearchSessionModel
  let grid: TimelineModel
  let spot: SearchHeaderSpot
  @Environment(\.strings) private var tr
  @Environment(\.motionPolicy) private var policy

  var body: some View {
    switch spot {
    case .title:
      HStack {
        menu {
          label.font(.headline)
            .padding(.horizontal, 18).frame(minHeight: 44)
            .glassEffect(.regular.interactive(), in: .capsule)
        }
        Spacer(minLength: 0)
      }
      .dynamicTypeSize(...DynamicTypeSize.accessibility2)
      .padding(.horizontal, 16)
      .padding(.top, 4 - titleLift)
      .containerCornerOffset(.horizontal, sizeToFit: true)
    case let .bar(name):
      VStack(spacing: 0) {
        if let name, !name.isEmpty { Text(name).font(.headline).lineLimit(1) }
        if grid.selecting, name == nil {
          // A list page has no selection header of its own: the count of what is selected, and the way out of it.
          HStack(spacing: 6) {
            Text(tr(S.selected_count, ["count": .number(grid.selected)])).font(.headline).monospacedDigit()
            Button {
              grid.view?.clearSelection()
            } label: {
              Image(systemName: "xmark.circle.fill").symbolRenderingMode(.hierarchical).frame(minWidth: 32, minHeight: 32)
            }
            .buttonStyle(.plain)
            .accessibilityLabel(tr(S.cancel))
            .accessibilityIdentifier("search-selection-clear")
          }
        } else if name == nil {
          // Alone, the count sits over the page's own header, often a photo: it takes the glass the Library's count has.
          menu {
            label.font(.subheadline.weight(.semibold))
              .padding(.horizontal, 14).frame(minHeight: 36)
              .glassEffect(.regular.interactive(), in: .capsule)
          }
          .tint(.primary)
        } else {
          menu { label.font(.footnote.weight(.semibold)).foregroundStyle(.primary.opacity(0.78)) }.tint(.primary)
        }
      }
      .dynamicTypeSize(...DynamicTypeSize.accessibility1)
    }
  }

  private var grouping: String? {
    switch grid.mode {
    case .years: tr(S.timeline_grouping_years)
    case .months: tr(S.timeline_grouping_months)
    case .all: nil
    }
  }

  private var text: String { model.count(grouping, strings: tr) }

  private var label: some View {
    HStack(spacing: 4) {
      Text(text).monospacedDigit().lineLimit(1)
        .contentTransition(policy.reduced ? .opacity : .numericText(value: Double(model.results?.answer.total ?? 0)))
        .animation(policy.move(Motion.snappy), value: text)
      Image(systemName: "chevron.down").font(.caption.weight(.bold)).foregroundStyle(.secondary).symbolSays(text)
    }
    .contentShape(.capsule)
  }

  private func menu(_ label: () -> some View) -> some View {
    Menu {
      // Sections of choices, each named, with a checkmark on the one in effect: an inline picker's own section has no name.
      // Ranked results have no dates to group by: Years and Months wait for a sort by date.
      let ranked = model.session?.state.sort == .relevance
      Section {
        choice(tr(S.timeline_grouping_years), grid.mode == .years) { grid.go(.years) }.disabled(ranked)
        choice(tr(S.timeline_grouping_months), grid.mode == .months) { grid.go(.months) }.disabled(ranked)
        choice(tr(S.timeline_grouping_all), grid.mode == .all) { grid.go(.all) }
        // A menu draws no footer: the reason is the section's last line, which cannot be chosen.
        if ranked { Button(tr(S.search_sorted_by_relevance)) {}.disabled(true) }
      } header: {
        Text(tr(S.search_show))
      }
      if let state = model.session?.state {
        Section(tr(S.search_sort_title)) {
          ForEach(state.sorts, id: \.self) { sort in choice(title(sort), state.sort == sort) { model.sort(sort) } }
        }
      }
    } label: {
      label()
    }
    .buttonStyle(.plain)
    .accessibilityLabel(text)
    .accessibilityIdentifier("search-count")
  }

  private func choice(_ title: String, _ isOn: Bool, _ run: @escaping () -> Void) -> some View {
    Button(action: run) {
      if isOn { Label(title, systemImage: "checkmark") } else { Text(title) }
    }
    .accessibilityAddTraits(isOn ? .isSelected : [])
  }

  private func title(_ sort: SearchSort) -> String {
    switch sort {
    case .newest: tr(S.search_sort_newest)
    case .oldest: tr(S.search_sort_oldest)
    case .relevance: tr(S.search_sort_relevance)
    }
  }
}

/// How the Filters page opens: to use, or to arrange.
enum FiltersOpening: String, Identifiable {
  case browse, edit
  var id: String { "filters" }
}

/// What search lays over the page, at the bottom where the tab bar was: the field with ✕ beside it, the
/// room above them for the quick filter bar, and what the answer says when it is not photos: nothing matches, or a
/// failure to retry.
public struct SearchLayer: View {
  private let model: SearchSessionModel
  private let session: SearchSession
  /// Photos are selected: their bar stands where the quick filter bar was, and the field offers to act on them.
  private let isSelecting: Bool
  /// The picker pulled up over the results.
  @State private var sheet: SearchSheet?
  /// The Filters page, and whether it opens in edit mode (a quick filter was held).
  @State private var filtering: FiltersOpening?
  @Namespace private var zoom
  @Environment(\.strings) private var tr
  @Environment(\.motionPolicy) private var policy
  @Environment(\.dynamicTypeSize) private var typeSize
  @Environment(ShellContext.self) private var shell

  public init(_ model: SearchSessionModel, session: SearchSession, isSelecting: Bool) {
    self.model = model
    self.session = session
    self.isSelecting = isSelecting
  }

  public var body: some View {
    ZStack {
      if model.isNothing, !isSelecting { nothing.transition(.opacity) }
      VStack(spacing: 10) {
        Spacer(minLength: 0)
        if model.isTyping {
          typingPanel
        } else if model.isFailed, !isSelecting {
          failure.transition(.opacity)
        }
        VStack(spacing: 10) {
          if !model.isTyping, isSelecting, let grid = model.grid, let bar = model.selectionBar {
            // Selecting replaces the quick filter bar with the selection's own.
            bar(grid).transition(.opacity)
          } else if !isSelecting, !model.isTyping || model.typing.isUntouched, let bar = model.quickBar {
            // Above the keyboard too, until something is typed: the suggestions then take its place. A toggle leaves the keyboard
            // up; a picker and the Filters page put it away while they are open.
            QuickFilterBar(model: model, bar: bar, zoom: zoom, open: { shown in
              model.filtersOpened()
              if shown == .filters {
                filtering = .browse
              } else {
                sheet = shown
              }
            }, edit: {
              model.filtersOpened()
              sheet = nil
              filtering = .edit
            })
              .frame(maxWidth: .infinity, alignment: .leading)
              .transition(.opacity)
          } else if !isSelecting, model.typing.isUntouched {
            // Its room, until the server has said what it can do: the bar then comes where it belongs, without moving the field.
            Color.clear.frame(height: QuickFilterBar.height)
          }
          HStack(spacing: 10) {
            field
            if model.isTyping, !model.leavesAtOnce { hideKeyboard } else { close }
          }
        }
        // One piece on the keyboard: the quick filters, a moment late, rise with the field from where it is.
        .geometryGroup()
      }
      .frame(maxWidth: Approved.Selection.barWidth)
      .padding(.horizontal, 20)
      .padding(.bottom, Approved.Search.bottom)
    }
    .sheet(item: $sheet, onDismiss: typeOn) { shown in
      if case let .picker(id) = shown {
        PickerSheet(model: model, widget: model.widget(id)) {
          sheet = nil
          // The keyboard rises as the sheet goes, not after it.
          typeOn()
        }
      }
    }
    // The Filters page grows out of its button, and goes back into it.
    .fullScreenCover(item: $filtering, onDismiss: typeOn) { opening in
      FiltersPage(model: model, startsEditing: opening == .edit) { filtering = nil }.zoomPage(SearchSheet.filters, in: zoom)
    }
    .animation(policy.fade(Motion.quick), value: model.isNothing)
    .animation(policy.fade(Motion.quick), value: model.quickBar == nil)
    .animation(policy.fade(Motion.quick), value: model.isFailed)
    .animation(policy.fade(Motion.quick), value: isSelecting)
    .animation(policy.fade(Motion.quick), value: model.typing.isUntouched)
    .animation(policy.move(Motion.snappy), value: model.isTyping)
    .onChange(of: model.showsOther, initial: true) { _, other in model.grid?.isDimmed = other }
    .onDisappear { shell.isSearching = false }
    .onAppear {
      // Toasts stand above the field and the bar (6.7.1).
      shell.isSearching = true
      // Typing matches names in the reader's language.
      let tr = tr
      model.typing.words = TypingWords(name: { SearchWords.text($0, tr) }, monthNames: (1...12).map { SearchWords.monthName($0, tr) })
    }
    // The albums and spaces typing moves to are followed by the model while typing is open (`TypingModel.opened`).
    // The scope control names its album or space from their lists, which its page may not have read.
    .task(id: session.scope) { if session.scope.hasScopeControl { await model.typing.readScopes() } }
  }

  /// The field's tokens: one per active filter, then the "…" text or the photo searched for photos like it, with its
  /// picture; never the page's own.
  private var tokens: [FieldTokenShown] {
    var shown = session.state.tokens(in: session.scope).map { token in
      FieldTokenShown(
        key: FieldTokenShown.key(token), text: SearchWords.text(token.text, tr), symbol: token.widget.descriptor.icon, token: token)
    }
    switch session.state.query {
    case let .text(query):
      shown.append(FieldTokenShown(key: FieldTokenShown.query, text: "“\(query)”", symbol: "magnifyingglass", token: nil))
    case let .similar(id):
      let image = model.similar.flatMap { $0.id == id ? $0.image : nil }
      shown.append(FieldTokenShown(
        key: FieldTokenShown.query, text: tr(S.search_mode_similar_to), symbol: "photo", token: nil, picture: image.map(TokenPicture.init)))
    case .none: break
    }
    return shown
  }

  /// Closed for another one that opens in its place, a picker is not the last.
  private func typeOn() {
    if sheet == nil, filtering == nil { model.filtersClosed() }
  }

  private var field: some View {
    let typing = model.typing
    return HStack(spacing: 4) {
      if session.scope.hasScopeControl { scopeControl }
      systemField(typing)
    }
    .frame(height: Approved.Search.field)
    .padding(.leading, session.scope.hasScopeControl ? 6 : 10)
    .padding(.trailing, 10)
    .glassEffect(.regular.interactive(), in: .capsule)
  }

  /// Where an album, space or space-album page searches: its symbol, name and a chevron at the field's leading edge,
  /// outside the tokens. A tap opens typing with `/`, the list of where else to search.
  private var scopeControl: some View {
    let name = SearchWords.scopeName(session.scope, name: model.scopeName(session.scope), tr)
    return Button {
      Haptics.shared.play(.tick)
      model.typing.text = "/"
      model.isTyping = true
    } label: {
      HStack(spacing: 4) {
        // In the label colour, not the accent: over glass on a dark photo the accent reads poorly.
        Image(systemName: session.scope.symbol).imageScale(.small).foregroundStyle(Color.primary).symbolSays(name)
        // As wide as the name, up to the most it may take. Once filters are set, or at accessibility text sizes, the name would
        // leave the tokens and what is typed too little room: the symbol stands for it (the page shows the name above), and
        // VoiceOver still reads it.
        if !typeSize.isAccessibilitySize, tokens.isEmpty {
          Text(name).lineLimit(1).truncationMode(.tail).foregroundStyle(Color.primary)
            .frame(maxWidth: Approved.Search.scopeWidth, alignment: .leading)
            .fixedSize(horizontal: true, vertical: false)
        }
        Image(systemName: "chevron.down").font(.caption2.weight(.bold)).foregroundStyle(Color.secondary).symbolSays(name)
      }
      .font(.subheadline.weight(.semibold))
    }
    .button(.secondary, small: true)
    .fixedSize()
    .accessibilityElement(children: .ignore)
    .accessibilityLabel(name)
    .accessibilityHint(tr(S.search_albums_and_spaces))
    .accessibilityAddTraits(.isButton)
    .accessibilityIdentifier("search-scope")
  }

  private func systemField(_ typing: TypingModel) -> some View {
    SystemSearchField(
      text: Binding(get: { typing.text }, set: { typing.text = $0 }),
      isEditing: Binding(get: { model.isTyping }, set: { model.isTyping = $0 }),
      placeholder: isSelecting
        ? tr(S.search_or_act_on, ["count": .number(model.selectedCount)])
        : SearchWords.placeholder(session.scope, name: model.name(session.scope), tr),
      tokens: tokens,
      removeLabel: { tr(S.filter_remove_chip, ["label": .text($0)]) },
      submit: { model.submit() },
      removed: { shown in model.remove(shown.token) },
      cleared: { model.clear() }
    )
  }

  /// The panel stands between the count above and the field below; at most this tall.
  private var typingPanel: some View {
    GeometryReader { room in
      let sections = model.sections
      VStack {
        Spacer(minLength: 0)
        if !sections.isEmpty { TypingPanel(model: model, sections: sections, room: room.size.height) }
      }
    }
    .padding(.top, Approved.Search.panelTop)
    .transition(policy.reduced ? .opacity : .move(edge: .bottom).combined(with: .opacity))
  }

  /// While typing, with something asked, typed or selected, the round button hides the keyboard: back to the bar, the tokens kept.
  private var hideKeyboard: some View {
    SearchRoundButton(symbol: "chevron.down", label: tr(S.search_hide_keyboard), identifier: "search-hide-keyboard") { model.isTyping = false }
  }

  private var close: some View {
    SearchRoundButton(symbol: "xmark", label: tr(S.close), identifier: "search-close") { model.close() }
      .keyboardShortcut(.cancelAction)
  }

  private var failure: some View {
    HStack(spacing: 12) {
      Notice(tr(S.timeline_failed_title), .problem).font(.subheadline)
      Spacer(minLength: 0)
      Button(tr(S.retry)) { model.retry() }.button(.secondary, small: true).accessibilityIdentifier("search-retry")
    }
    .padding(.horizontal, 16).padding(.vertical, 10)
    .glassEffect(.regular, in: .rect(cornerRadius: Corner.large))
  }

  /// Up to two filters to drop, those bringing most back ("Without 2024 · 23 photos"), where the options can count them;
  /// otherwise all of them.
  private var nothing: some View {
    let filters = session.state.filters, withouts = model.withouts
    let actions: [EmptyMessage.Other] = withouts.isEmpty
      ? (session.state.isEmpty ? [] : [EmptyMessage.Other(tr(S.filter_sheet_clear_filters), identifier: "search-clear") { model.clear() }])
      : withouts.map { without in
        let widget = without.widget.descriptor
        let name = SearchWords.values(widget.accessibilityValue(filters), tr)
        return EmptyMessage.Other(
          tr(S.search_without_filter, ["name": .text(name), "count": .number(without.count)]),
          identifier: "search-without-\(widget.id.rawValue)"
        ) { model.clear(widget.id) }
      }
    return EmptyMessage("magnifyingglass", tr(S.search_mode_no_matches), tr(S.filter_sheet_zero_results), actions: actions)
      .accessibilityElement(children: .contain)
      .accessibilityIdentifier("search-nothing")
  }
}

/// The system's search field, but for Backspace in empty text: the last token goes at once,
/// where the system's would first select it. A token already selected goes as the system's does.
final class TokenField: UISearchTextField {
  var backspacedToken: () -> Void = {}
  /// Typing is open: the keyboard belongs here. A field made with typing already open (search opened from a selection)
  /// may not be in a window yet when asked, and a field out of a window refuses; it takes the keyboard once it is in one.
  var wantsFocus = false
  /// The tokens' words, for VoiceOver: the system reads each token as "￼".
  var spokenTokens: [String] = []

  /// The filters as words, then what is typed: "Anna, Kyoto, dogs".
  override var accessibilityValue: String? {
    get {
      let typed = text ?? ""
      let said = spokenTokens + (typed.isEmpty ? [] : [typed])
      return said.isEmpty ? super.accessibilityValue : said.joined(separator: ", ")
    }
    set { super.accessibilityValue = newValue }
  }

  /// The magnifying glass is `SearchFieldBox`'s: the system's, which it drops at accessibility text sizes, never comes back.
  override func layoutSubviews() {
    if leftView != nil { leftView = nil }
    super.layoutSubviews()
    fitTokens()
  }

  /// A token as it should read, before it is fitted to the field's width (`TokenFit`).
  struct Wanted {
    let key: String
    let text: String
    let icon: UIImage?
  }

  /// The tokens to show, in full; the field shortens them to fit on its one line.
  var wanted: [Wanted] = [] {
    didSet {
      fitted = nil
      // At once, not at the next layout: the field reports an edit or a selection in between, and the coordinator took a
      // token it had just been given and the field did not have yet for one taken away.
      fitTokens()
      setNeedsLayout()
    }
  }

  /// What the tokens were last fitted to: the keys, the width and the text size.
  private var fitted: (keys: [String], room: CGFloat, size: UIContentSizeCategory)?
  private lazy var ruler = TokenRuler()
  /// The words the tokens show now.
  private var fittedTexts: [String] = []

  /// The system's field never shortens its tokens: those wider than the field wrapped below it. Here the longest give way
  /// first, down to their symbol alone, before any wraps. The clear button's room is kept while typing or not, so that the
  /// tokens do not change when typing begins.
  private func fitTokens() {
    let text = textRect(forBounds: bounds), clear = clearButtonRect(forBounds: bounds)
    let room = floor(text.width - (clear.width > 0 ? clear.width + 6 : 34))
    let size = traitCollection.preferredContentSizeCategory
    guard fitted.map({ $0.keys != wanted.map(\.key) || $0.room != room || $0.size != size }) ?? true else { return }
    let wanted = wanted
    let texts: [String]
    if room > 0 {
      fitted = (wanted.map(\.key), room, size)
      let ruler = ruler
      ruler.font = font
      texts = TokenFit.fit(wanted.map(\.text), room: room) { shown in
        ruler.width(shown.map { (wanted[$0.0].icon, $0.1) }, at: traitCollection)
      }
    } else {
      // Not laid out yet: in full, fitted once the field has its width.
      texts = wanted.map(\.text)
    }
    let keys = tokens.map { $0.representedObject as? String }
    guard keys != wanted.map(\.key) || fittedTexts != texts else { return }
    fittedTexts = texts
    tokens = zip(wanted, texts).map { want, text in
      let token = UISearchToken(icon: want.icon, text: text)
      token.representedObject = want.key
      return token
    }
  }

  // Without its glass the system's field still keeps the glass's room before the text: the text would start a wide gap after
  // ours. It starts at the field's leading edge instead.
  override func textRect(forBounds bounds: CGRect) -> CGRect { closer(super.textRect(forBounds: bounds), bounds) }
  override func editingRect(forBounds bounds: CGRect) -> CGRect { closer(super.editingRect(forBounds: bounds), bounds) }
  override func placeholderRect(forBounds bounds: CGRect) -> CGRect { closer(super.placeholderRect(forBounds: bounds), bounds) }

  private func closer(_ rect: CGRect, _ bounds: CGRect) -> CGRect {
    var r = rect
    if effectiveUserInterfaceLayoutDirection == .rightToLeft {
      r.size.width += max(0, bounds.maxX - Self.inset - r.maxX)
    } else {
      let room = max(0, r.minX - bounds.minX - Self.inset)
      r.origin.x -= room
      r.size.width += room
    }
    return r
  }

  private static let inset: CGFloat = 2

  override func didMoveToWindow() {
    super.didMoveToWindow()
    if wantsFocus, window != nil, !isFirstResponder { becomeFirstResponder() }
  }

  override func deleteBackward() {
    let isEmpty = (text ?? "").isEmpty
    let selected = selectedTextRange.map { !$0.isEmpty } ?? false
    guard isEmpty, !selected, !tokens.isEmpty else { return super.deleteBackward() }
    removeToken(at: tokens.count - 1)
    backspacedToken()
  }
}

/// Measures tokens as the system's field draws them, out of sight and wide enough that none is shortened or wraps.
@MainActor final class TokenRuler {
  private let field = UISearchTextField(frame: CGRect(x: 0, y: 0, width: 20_000, height: 44))
  var font: UIFont? {
    get { field.font }
    set { if field.font != newValue { field.font = newValue } }
  }

  /// From the first token's leading edge to the last one's trailing edge.
  func width(_ tokens: [(UIImage?, String)], at traits: UITraitCollection) -> CGFloat {
    field.traitOverrides.preferredContentSizeCategory = traits.preferredContentSizeCategory
    field.tokens = tokens.map { UISearchToken(icon: $0.0, text: $0.1) }
    field.setNeedsLayout()
    field.layoutIfNeeded()
    let rects = field.tokens.indices.compactMap { at -> CGRect? in
      let start = field.positionOfToken(at: at)
      guard let end = field.position(from: start, offset: 1), let range = field.textRange(from: start, to: end) else { return nil }
      let rect = field.firstRect(for: range)
      return rect.isNull || rect.isInfinite ? nil : rect
    }
    guard let first = rects.first, let last = rects.last else { return 0 }
    return max(first.maxX, last.maxX) - min(first.minX, last.minX)
  }
}

/// The field with our own magnifying glass at its leading edge. The system's field drops its glass at accessibility text
/// sizes, with or without a token (B16); ours stays at every size, grows with the text, and stands at the right and mirrored
/// when the language reads from right to left. Its ink is the field's placeholder ink, which reads over the glass.
final class SearchFieldBox: UIView {
  let field = TokenField()
  let glass = UIImageView()

  /// The glass's and the placeholder's ink: the label colour, a little softer than the text typed.
  static let ink = UIColor.label.withAlphaComponent(Approved.Search.placeholderInk)

  override init(frame: CGRect) {
    super.init(frame: frame)
    glass.image = UIImage(systemName: "magnifyingglass")?.imageFlippedForRightToLeftLayoutDirection()
    sizeGlass()
    registerForTraitChanges([UITraitPreferredContentSizeCategory.self]) { (box: SearchFieldBox, _: UITraitCollection) in box.sizeGlass() }
    glass.tintColor = Self.ink
    glass.contentMode = .scaleAspectFit
    glass.isAccessibilityElement = false
    glass.setContentHuggingPriority(.required, for: .horizontal)
    glass.setContentCompressionResistancePriority(.required, for: .horizontal)
    // The system's own glass goes: ours stands in for it at every size.
    field.leftView = nil
    field.leftViewMode = .never
    let row = UIStackView(arrangedSubviews: [glass, field])
    row.axis = .horizontal
    row.alignment = .center
    row.spacing = 6
    row.translatesAutoresizingMaskIntoConstraints = false
    addSubview(row)
    NSLayoutConstraint.activate([
      row.leadingAnchor.constraint(equalTo: leadingAnchor), row.trailingAnchor.constraint(equalTo: trailingAnchor),
      row.topAnchor.constraint(equalTo: topAnchor), row.bottomAnchor.constraint(equalTo: bottomAnchor),
    ])
    setContentHuggingPriority(.defaultLow, for: .horizontal)
    setContentCompressionResistancePriority(.defaultLow, for: .horizontal)
  }

  required init?(coder: NSCoder) { nil }

  /// It grows with the text, up to what the field's height holds.
  private func sizeGlass() {
    let size = min(UIFontMetrics(forTextStyle: .body).scaledValue(for: 17, compatibleWith: traitCollection), Approved.Search.glassMost)
    glass.preferredSymbolConfiguration = UIImage.SymbolConfiguration(pointSize: size)
  }

  /// The placeholder in the glass's ink: the system's grey was hard to read over the photos.
  func setPlaceholder(_ text: String) {
    guard field.placeholder != text else { return }
    field.attributedPlaceholder = NSAttributedString(string: text, attributes: [.foregroundColor: Self.ink])
  }
}

/// A photo's picture on a token, compared by the photo it is of.
struct TokenPicture: Hashable {
  let image: CGImage
  static func == (a: Self, b: Self) -> Bool { a.image === b.image }
  func hash(into hasher: inout Hasher) { hasher.combine(ObjectIdentifier(image)) }
}

/// A token as the field shows it.
struct FieldTokenShown: Hashable {
  static let query = "query"
  let key: String
  let text: String
  let symbol: String
  /// Nil for the "…" text.
  let token: FieldToken?
  /// The photo a similar-photos search is about, in place of the symbol.
  var picture: TokenPicture?

  static func key(_ token: FieldToken) -> String { "\(token.widget.rawValue)|\(token.id)" }
}

/// The system's search field in our glass capsule, with our magnifying glass (`SearchFieldBox`): its clear
/// button and keyboard, and the filters as its tokens. `@ # / >` are typed: no row of them stands over the keyboard. A tap opens the
/// keyboard; Return runs what typing says. A token goes by Backspace in empty text, by a second tap on it once selected, or by VoiceOver's action.
struct SystemSearchField: UIViewRepresentable {
  @Binding var text: String
  @Binding var isEditing: Bool
  let placeholder: String
  let tokens: [FieldTokenShown]
  let removeLabel: (String) -> String
  /// True when something ran: the keyboard goes.
  let submit: () -> Bool
  let removed: (FieldTokenShown) -> Void
  /// The field's ✕: the text and every token go, in one tap (issue 1420). The text is emptied here.
  let cleared: () -> Void

  func makeUIView(context: Context) -> SearchFieldBox {
    let box = SearchFieldBox()
    let field = box.field
    field.delegate = context.coordinator
    field.returnKeyType = .search
    field.enablesReturnKeyAutomatically = false
    field.autocorrectionType = .no
    field.autocapitalizationType = .none
    field.spellCheckingType = .no
    field.inlinePredictionType = .no
    field.borderStyle = .none
    field.backgroundColor = .clear
    field.font = .preferredFont(forTextStyle: .body)
    field.adjustsFontForContentSizeCategory = true
    field.allowsDeletingTokens = true
    // With a filter and nothing typed too: the ✕ is the one way to start the search over.
    field.clearButtonMode = .always
    field.accessibilityIdentifier = "search-field"
    field.setContentHuggingPriority(.defaultLow, for: .horizontal)
    field.setContentCompressionResistancePriority(.defaultLow, for: .horizontal)
    field.addTarget(context.coordinator, action: #selector(Coordinator.changed(_:)), for: .editingChanged)
    let tap = UITapGestureRecognizer(target: context.coordinator, action: #selector(Coordinator.tapped(_:)))
    tap.cancelsTouchesInView = false
    tap.delegate = context.coordinator
    field.addGestureRecognizer(tap)
    context.coordinator.field = field
    field.backspacedToken = { [weak coordinator = context.coordinator, weak field] in
      guard let coordinator, let field else { return }
      coordinator.sync(field)
    }
    return box
  }

  func updateUIView(_ box: SearchFieldBox, context: Context) {
    let field = box.field, coordinator = context.coordinator
    coordinator.parent = self
    if coordinator.shown != tokens {
      coordinator.shown = tokens
      field.spokenTokens = tokens.map(\.text)
      field.wanted = tokens.map { shown in
        let icon = shown.picture.map { Self.round(UIImage(cgImage: $0.image)) } ?? UIImage(systemName: shown.symbol)
        return TokenField.Wanted(key: shown.key, text: shown.text, icon: icon)
      }
      field.accessibilityCustomActions = tokens.map { shown in
        UIAccessibilityCustomAction(name: removeLabel(shown.text)) { [weak coordinator, weak field] _ in
          guard let coordinator, let field, let at = coordinator.shown.firstIndex(of: shown), at < field.tokens.count else { return false }
          field.removeToken(at: at)
          coordinator.sync(field)
          return true
        }
      }
    }
    // Not while the field is telling what was typed: an update SwiftUI makes in the middle of that still reads the text from
    // before it, and wrote it back over the letter just typed (typing "fail" fast gave "fal").
    if !coordinator.isReporting, field.text != text { field.text = text }
    box.setPlaceholder(placeholder)
    field.wantsFocus = isEditing
    if isEditing, !field.isFirstResponder {
      DispatchQueue.main.async { field.becomeFirstResponder() }
    } else if !isEditing, field.isFirstResponder {
      DispatchQueue.main.async { field.resignFirstResponder() }
    }
  }

  func makeCoordinator() -> Coordinator { Coordinator(self) }

  /// A photo as a token's icon: a small square with the app's small corner, the size of the token's symbol.
  static func round(_ image: UIImage) -> UIImage {
    let side: CGFloat = 20
    return UIGraphicsImageRenderer(size: CGSize(width: side, height: side)).image { _ in
      UIBezierPath(roundedRect: CGRect(x: 0, y: 0, width: side, height: side), cornerRadius: 4).addClip()
      let scale = max(side / image.size.width, side / image.size.height)
      let size = CGSize(width: image.size.width * scale, height: image.size.height * scale)
      image.draw(in: CGRect(x: (side - size.width) / 2, y: (side - size.height) / 2, width: size.width, height: size.height))
    }.withRenderingMode(.alwaysOriginal)
  }

  final class Coordinator: NSObject, UITextFieldDelegate, UIGestureRecognizerDelegate {
    var parent: SystemSearchField
    /// The tokens the field was given last.
    var shown: [FieldTokenShown] = []
    weak var field: UISearchTextField?
    /// The token selected when a tap began: a second tap on it takes it away.
    private var selectedAtTouch: Int?
    /// The field is telling what was typed.
    private(set) var isReporting = false

    init(_ parent: SystemSearchField) { self.parent = parent }

    @objc func changed(_ field: UITextField) {
      isReporting = true
      defer { isReporting = false }
      parent.text = field.text ?? ""
      if let field = field as? UISearchTextField { sync(field) }
    }

    func textFieldDidChangeSelection(_ field: UITextField) {
      if let field = field as? UISearchTextField { sync(field) }
    }

    /// Tokens the field no longer has were taken away: Backspace, or the system's own deleting.
    func sync(_ field: UISearchTextField) {
      let keys = Set(field.tokens.compactMap { $0.representedObject as? String })
      let gone = shown.filter { !keys.contains($0.key) }
      guard !gone.isEmpty else { return }
      shown.removeAll { !keys.contains($0.key) }
      for token in gone { parent.removed(token) }
    }

    func textFieldDidBeginEditing(_ field: UITextField) { if !parent.isEditing { parent.isEditing = true } }
    func textFieldDidEndEditing(_ field: UITextField) { if parent.isEditing { parent.isEditing = false } }

    func textFieldShouldReturn(_ field: UITextField) -> Bool {
      parent.text = field.text ?? ""
      let ran = parent.submit()
      if ran || (field.text ?? "").trimmingCharacters(in: .whitespaces).isEmpty { parent.isEditing = false }
      return false
    }

    /// The field's clear button empties the text and takes every filter off: one tap starts the search over. The round ✕ beside
    /// the field closes search.
    func textFieldShouldClear(_ field: UITextField) -> Bool {
      field.text = ""
      parent.text = ""
      parent.cleared()
      return false
    }

    // MARK: A second tap on a selected token

    func gestureRecognizer(_ recognizer: UIGestureRecognizer, shouldReceive touch: UITouch) -> Bool {
      selectedAtTouch = field.flatMap(selectedToken)
      return true
    }

    func gestureRecognizer(_ a: UIGestureRecognizer, shouldRecognizeSimultaneouslyWith b: UIGestureRecognizer) -> Bool { true }

    @objc func tapped(_ recognizer: UITapGestureRecognizer) {
      guard let field, let was = selectedAtTouch, token(at: recognizer.location(in: field), in: field) == was else { return }
      field.removeToken(at: was)
      sync(field)
    }

    private func selectedToken(_ field: UISearchTextField) -> Int? {
      guard let range = field.selectedTextRange, !range.isEmpty else { return nil }
      let picked = field.tokens(in: range)
      guard picked.count == 1, let at = field.tokens.firstIndex(where: { $0 === picked[0] }) else { return nil }
      return at
    }

    private func token(at point: CGPoint, in field: UISearchTextField) -> Int? {
      field.tokens.indices.first { at in
        let start = field.positionOfToken(at: at)
        guard let end = field.position(from: start, offset: 1), let range = field.textRange(from: start, to: end) else { return false }
        return field.firstRect(for: range).insetBy(dx: -4, dy: -8).contains(point)
      }
    }
  }
}

/// How the field of a search comes and goes, a list's too.
extension MotionPolicy {
  /// It fades in where it stands, and the keyboard alone lifts it: a move of its own ran against the keyboard's, past its place
  /// and back. It goes down with the keyboard.
  var searchField: AnyTransition {
    .asymmetric(insertion: .opacity, removal: reduced ? .opacity : .move(edge: .bottom).combined(with: .opacity))
  }

  func searchField(shown: Bool) -> Animation {
    let fade = fade(Motion.quick)
    return shown ? fade : move(Motion.snappy) ?? fade
  }
}

/// Over the shell, always: the open search's layer, and the model told what the shell's session and its page's grid are now.
public struct SearchOverlay: View {
  private let model: SearchSessionModel
  private let session: SearchSession?
  private let grid: TimelineModel?
  @Environment(\.motionPolicy) private var policy

  public init(_ model: SearchSessionModel, session: SearchSession?, grid: TimelineModel?) {
    self.model = model
    self.session = session
    self.grid = grid
  }

  private struct Followed: Equatable {
    let session: SearchSession?
    let grid: ObjectIdentifier?
  }

  public var body: some View {
    ZStack {
      if let session {
        // Moved to another page it is the same layer and stands still.
        SearchLayer(model, session: session, isSelecting: grid?.selecting ?? false)
          .transition(policy.searchField)
      }
    }
    .animation(policy.searchField(shown: session != nil), value: session != nil)
    .onChange(of: Followed(session: session, grid: grid.map(ObjectIdentifier.init)), initial: true) {
      model.follow(session, grid: grid)
    }
  }
}
#endif
