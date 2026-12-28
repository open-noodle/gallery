#if canImport(UIKit)
import CoreAPI
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign
import UIMotion
import UITimeline

/// What opens over the search: one widget's picker, or the Filters page.
enum SearchSheet: Hashable, Identifiable {
  case picker(SearchWidgetID)
  case filters

  var id: String {
    switch self {
    case let .picker(widget): widget.rawValue
    case .filters: "filters"
    }
  }
}

/// The quick filter bar: a glass capsule above the field, the Filters button first, then up to five quick
/// filters, icons only. It draws what `SearchQuickBar` says and names no widget: each is its descriptor.
struct QuickFilterBar: View {
  let model: SearchSessionModel
  let bar: SearchQuickBar
  /// Where the Filters page zooms from.
  let zoom: Namespace.ID
  let open: (SearchSheet) -> Void
  /// A long press on a quick filter: the Filters page, in edit mode.
  var edit: () -> Void = {}
  /// The press that opened edit mode is not also a tap.
  @State private var held = false
  @Environment(\.strings) private var tr
  @Environment(\.motionPolicy) private var policy
  @Environment(\.accent) private var accent
  @Environment(\.colorScheme) private var scheme

  static let side: CGFloat = 44
  private static let inset: CGFloat = 3
  static let height = side + 2 * inset

  var body: some View {
    HStack(spacing: 2) {
      filters
      Rectangle().fill(.separator).frame(width: 1, height: 26).padding(.horizontal, 3).accessibilityHidden(true)
      ForEach(bar.filters, id: \.id) { icon($0) }
    }
    .padding(Self.inset)
    .glassEffect(.regular.interactive(), in: .capsule)
    .animation(policy.move(Motion.snappy), value: bar)
    .accessibilityElement(children: .contain)
    .accessibilityIdentifier("search-quick-bar")
  }

  /// The app's "narrowed" symbol; filled with the accent, with a badge, while filters outside the bar are on.
  private var filters: some View {
    let on = bar.elsewhere > 0
    return Button {
      Haptics.shared.play(.tick)
      open(.filters)
    } label: {
      Image(systemName: on ? "line.3.horizontal.decrease.circle.fill" : "line.3.horizontal.decrease")
        .font(.system(size: on ? 22 : 18, weight: .semibold))
        .foregroundStyle(on ? AnyShapeStyle(.tint) : AnyShapeStyle(.primary))
        .frame(width: Self.side, height: Self.side)
        .contentShape(.circle)
    }
    .buttonStyle(.plain)
    .zoomSource(SearchSheet.filters, in: zoom, radius: Self.side / 2)
    // Outside the zoom's round clip, which cut it in half (issue 1420), and inside the button's square, so inside the bar.
    .overlay(alignment: .topTrailing) { if on { badge(bar.elsewhere) } }
    .accessibilityLabel(tr(S.filters))
    .accessibilityValue(on ? tr(S.active_count, ["count": .number(bar.elsewhere)]) : "")
    .accessibilityIdentifier("search-filters")
  }

  private func icon(_ shown: SearchWidgetState) -> some View {
    let widget = shown.id.descriptor
    let filters = model.session?.state.filters ?? SearchFilters()
    let values = widget.accessibilityValue(filters)
    return Button {
      if held { return held = false }
      Haptics.shared.play(.tick)
      if widget.kind == .toggle { model.flip(widget) } else { open(.picker(widget.id)) }
    } label: {
      look(widget, shown, filters)
        .frame(width: Self.side, height: Self.side)
        .overlay(alignment: .topTrailing) {
          // With more than one face chosen, a badge counts them all.
          let count = widget.tokens(filters).count
          if shown.isActive, widget.activeFace(filters) != nil, count >= 2 { badge(count) }
        }
        .contentShape(.circle)
    }
    .buttonStyle(.plain)
    .simultaneousGesture(LongPressGesture().onEnded { _ in
      held = true
      Haptics.shared.play(.longPress)
      edit()
    })
    .disabled(!shown.isEnabled)
    .opacity(shown.isEnabled ? 1 : 0.35)
    .accessibilityAction(named: tr(S.search_edit_filters)) { edit() }
    .accessibilityLabel(SearchWords.key(widget.name, tr))
    .accessibilityValue(SearchWords.values(values, tr))
    .accessibilityAddTraits(shown.isActive ? .isSelected : [])
    .accessibilityIdentifier("quick-\(widget.id.rawValue)")
  }

  @ViewBuilder private func look(_ widget: SearchWidget, _ shown: SearchWidgetState, _ filters: SearchFilters) -> some View {
    let rgb = accent.rgb(scheme)
    if shown.isActive, let face = widget.activeFace(filters) {
      // The first chosen face, ringed in the accent; with more chosen, a badge counts them all (`icon`).
      FaceCircle(model: model, profile: face, side: 30)
        .padding(2.5)
        .overlay(Circle().strokeBorder(.tint, lineWidth: 2.5))
    } else if shown.isActive {
      Circle().fill(.tint)
        .overlay {
          Image(systemName: widget.symbol(filters)).font(.system(size: 18, weight: .semibold)).foregroundStyle(Color.on(rgb: rgb))
        }
        .transition(.scale.combined(with: .opacity))
    } else {
      Image(systemName: widget.icon).font(.system(size: 18, weight: .medium)).foregroundStyle(.primary)
    }
  }

  /// In the top trailing corner of a button's square, a little in from its edges: whole, and inside the bar's glass, whatever
  /// the number and the text size.
  private func badge(_ n: Int) -> some View {
    Text("\(n)").font(.caption2.weight(.bold)).monospacedDigit()
      .foregroundStyle(Color.on(rgb: accent.rgb(scheme)))
      .padding(.horizontal, 4).frame(minWidth: 17, minHeight: 17)
      .background(Capsule().fill(.tint))
      .fixedSize()
      .padding(2)
      .allowsHitTesting(false)
      .transition(.scale.combined(with: .opacity))
      .animation(policy.move(Motion.bouncy), value: n)
      .accessibilityHidden(true)
  }
}

/// A chosen person's face as search draws it: People's own pictures, lent through the session, else a symbol.
struct FaceCircle: View {
  let model: any TypingHost
  let profile: PersonProfile?
  var isPet = false
  let side: CGFloat

  var body: some View {
    if let faces = model.faces, let ref = profile?.ref {
      FaceView(faces, ref: ref, version: nil, isPet: isPet, side: side)
    } else {
      ZStack {
        Circle().fill(.quaternary)
        Image(systemName: isPet ? "pawprint.fill" : "person.fill").font(.system(size: side * 0.4)).foregroundStyle(.secondary)
      }
      .frame(width: side, height: side)
      .accessibilityHidden(true)
    }
  }
}

extension PersonProfile {
  /// The person whose picture it is: a space's person by its space, never the owner's endpoint.
  var ref: PersonRef? {
    guard let id = RemoteId(id) else { return nil }
    switch kind {
    case .person: return PersonRef(id)
    case .spacePerson: return space.flatMap(RemoteId.init).map { PersonRef(id, space: $0) }
    }
  }
}
#endif
