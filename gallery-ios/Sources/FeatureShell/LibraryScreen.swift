import CoreModel
import Foundation
import GalleryStrings
import SwiftUI

/// A row of the Library: a page that features bring.
public struct LibraryRow: Identifiable {
  public let id: String
  public let symbol: String
  public let title: StringKey
  public let route: Route
  /// Instead of pushing `route`: a page with a stack of its own, shown over the shell.
  public let open: (@MainActor () -> Void)?
  /// The row stands for this place of the bar, and is only there while the bar does not show it: a bar the user arranged
  /// without Albums or Spaces has it in the Library instead.
  public let place: ShellPlace?
  /// Instead of the title and symbol: a feature's own label, such as cleanup's with today's count.
  public let label: (@MainActor () -> AnyView)?
  /// Beside the title, such as how many photos a list has; nil while that is not known.
  public let detail: (@MainActor () -> String?)?
  /// The title as it is said where it is not a plain key, such as "Anna's photos".
  public let text: String?

  public init(
    _ id: String, _ symbol: String, _ title: StringKey, _ route: Route, place: ShellPlace? = nil, text: String? = nil,
    open: (@MainActor () -> Void)? = nil, label: (@MainActor () -> AnyView)? = nil, detail: (@MainActor () -> String?)? = nil
  ) {
    self.open = open
    self.label = label
    self.detail = detail
    self.text = text
    self.id = id
    self.symbol = symbol
    self.title = title
    self.route = route
    self.place = place
  }

  /// Those to show beside a bar with these places.
  public static func shown(_ rows: [LibraryRow], bar: [ShellPlace]) -> [LibraryRow] {
    rows.filter { row in row.place.map { !bar.contains($0) } ?? true }
  }
}

/// A shelf of the Library that stands for a place of the bar (Albums, Spaces) is there only while the bar does not show it: the
/// one in the dock is not repeated, and a dock as it came has both Albums and Spaces, on a phone as on an iPad. The
/// Collections page asks this for the sections the user has not touched (`LibraryServices.untouchedShown`).
public enum LibraryShelf {
  public static func isShown(_ place: ShellPlace, bar: [ShellPlace]) -> Bool { !bar.contains(place) }
}

#if canImport(UIKit)
import UIDesign

/// What the page's widgets bring to the Library while they are arranged (#1425): the page dims its rows and lets a tap on
/// empty space or Escape end it; the header gets the page's buttons; the scroll view is wrapped with what edit mode reads of
/// it (where it scrolls, the lifted copy over it).
public struct LibraryEditing {
  public let isEditing: @MainActor () -> Bool
  public let leave: @MainActor () -> Void
  /// Beside the account's picture: Edit, or + Add and Done.
  public let header: HeaderExtra?
  public let scroll: @MainActor (AnyView) -> AnyView

  public init(
    isEditing: @escaping @MainActor () -> Bool, leave: @escaping @MainActor () -> Void, header: HeaderExtra?,
    scroll: @escaping @MainActor (AnyView) -> AnyView
  ) {
    self.isEditing = isEditing
    self.leave = leave
    self.header = header
    self.scroll = scroll
  }
}

/// The Library's first page (the prototype's shelves with the pinned row): the page's widgets on top (the Collections grid,
/// which the app hands in; its sections draw nothing where they have nothing), then the quiet group with a row for each page.
public struct LibraryScreen: View {
  private let model: ShellModel
  private let rows: [LibraryRow]
  private let top: @MainActor () -> AnyView
  private let editing: LibraryEditing?
  @Environment(\.strings) private var tr

  public init(
    _ model: ShellModel, rows: [LibraryRow], editing: LibraryEditing? = nil,
    top: @escaping @MainActor () -> AnyView = { AnyView(EmptyView()) }
  ) {
    self.model = model
    self.rows = rows
    self.editing = editing
    self.top = top
  }

  public var body: some View {
    let bar = model.bar.places
    let shown = LibraryRow.shown(rows, bar: bar)
    let isEditing = editing?.isEditing() ?? false
    let scroll = ScrollView {
      VStack(alignment: .leading, spacing: 0) {
        top()
        if !shown.isEmpty {
          VStack(spacing: 0) {
            ForEach(Array(shown.enumerated()), id: \.element.id) { index, row in item(row, last: index == shown.count - 1) }
          }
          .background(Color(.secondarySystemGroupedBackground), in: .rect(cornerRadius: Corner.large, style: .continuous))
          // While the widgets are arranged the pages stay in sight, dimmed, and do nothing.
          .opacity(isEditing ? 0.4 : 1)
          .disabled(isEditing)
          .padding(.horizontal, 16).padding(.top, ShelfTitle.above).padding(.bottom, 30)
        }
      }
      .frame(maxWidth: 1100)
      .frame(maxWidth: .infinity)
      // In edit mode a tap on empty space ends it: behind everything, so a widget or a row is not empty space.
      .background { if isEditing { Color.clear.contentShape(.rect).onTapGesture { editing?.leave() } } }
    }
    (editing.map { $0.scroll(AnyView(scroll)) } ?? AnyView(scroll))
      .scrollsUnderHeader()
      .background { ZStack { Color(.systemGroupedBackground); PageTint() }.ignoresSafeArea() }
      .background { if isEditing { escape } }
      .navigationTitle(tr(S.collections))
      .shellToolbar(avatar: true, extra: editing?.header)
      // Read-only mode arranges nothing.
      .onChange(of: model.bar.readOnly) { _, now in if now { editing?.leave() } }
  }

  /// Escape on a keyboard ends edit mode.
  private var escape: some View {
    Button(tr(S.done)) { editing?.leave() }.keyboardShortcut(.cancelAction).opacity(0).accessibilityHidden(true)
  }

  @ViewBuilder private func item(_ row: LibraryRow, last: Bool) -> some View {
    Group {
      if let open = row.open {
        Button(action: open) { line(row, last: last) }
      } else {
        NavigationLink(value: row.route) { line(row, last: last) }
      }
    }
    .buttonStyle(.plain)
  }

  /// The prototype's `RowLink`: a tinted symbol, the name, a count, a chevron.
  private func line(_ row: LibraryRow, last: Bool) -> some View {
    HStack(spacing: 14) {
      if let label = row.label {
        label().frame(maxWidth: .infinity, alignment: .leading)
      } else {
        Image(systemName: row.symbol).font(.body.weight(.medium)).foregroundStyle(.tint).frame(width: 28).accessibilityHidden(true)
        Text(row.text ?? tr(row.title))
        Spacer(minLength: 8)
        if let detail = row.detail?() { Text(detail).foregroundStyle(.secondary).monospacedDigit() }
      }
      Image(systemName: "chevron.forward").font(.footnote.weight(.semibold)).foregroundStyle(.tertiary)
        .flipsForRightToLeftLayoutDirection(true).accessibilityHidden(true)
    }
    .padding(.horizontal, 16).padding(.vertical, 6).frame(minHeight: 50).contentShape(Rectangle())
    .overlay(alignment: .bottom) { if !last { Divider().padding(.leading, 58) } }
    .accessibilityElement(children: .combine)
    .accessibilityIdentifier("library-\(row.id)")
  }
}
#endif
