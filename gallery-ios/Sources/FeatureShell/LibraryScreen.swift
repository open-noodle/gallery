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

/// A shelf of the Library. Like a row, one that stands for a place of the bar is there only while the bar does not show it: the
/// one in the dock is not repeated, and a dock as it came has both Albums and Spaces, on a phone as on an iPad.
public struct LibraryShelf {
  public let place: ShellPlace?
  public let view: @MainActor () -> AnyView

  public init(place: ShellPlace? = nil, _ view: @escaping @MainActor () -> AnyView) {
    self.place = place
    self.view = view
  }

  public static func shown(_ shelves: [LibraryShelf], bar: [ShellPlace]) -> [LibraryShelf] {
    shelves.filter { shelf in shelf.place.map { !bar.contains($0) } ?? true }
  }
}

#if canImport(UIKit)
import UIDesign

/// The Library's first page (the prototype's shelves with the pinned row): shelves on top, each drawing nothing where it
/// has nothing, then the quiet group with a row for each page.
public struct LibraryScreen: View {
  private let model: ShellModel
  private let rows: [LibraryRow]
  private let shelves: [LibraryShelf]
  @Environment(\.strings) private var tr

  public init(_ model: ShellModel, rows: [LibraryRow], shelves: [LibraryShelf]) {
    self.model = model
    self.rows = rows
    self.shelves = shelves
  }

  public var body: some View {
    let bar = model.bar.places
    let shown = LibraryRow.shown(rows, bar: bar)
    let tops = LibraryShelf.shown(shelves, bar: bar)
    ScrollView {
      VStack(alignment: .leading, spacing: 0) {
        ForEach(tops.indices, id: \.self) { tops[$0].view() }
        if !shown.isEmpty {
          VStack(spacing: 0) {
            ForEach(Array(shown.enumerated()), id: \.element.id) { index, row in item(row, last: index == shown.count - 1) }
          }
          .background(Color(.secondarySystemGroupedBackground), in: .rect(cornerRadius: Corner.large, style: .continuous))
          .padding(.horizontal, 16).padding(.top, ShelfTitle.above).padding(.bottom, 30)
        }
      }
      .frame(maxWidth: 1100)
      .frame(maxWidth: .infinity)
    }
    .scrollsUnderHeader()
    .background { ZStack { Color(.systemGroupedBackground); PageTint() }.ignoresSafeArea() }
    .navigationTitle(tr(S.collections))
    .shellToolbar(avatar: true)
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
