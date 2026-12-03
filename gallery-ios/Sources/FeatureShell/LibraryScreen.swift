import CoreModel
import Foundation
import GalleryStrings

/// A row of the Library: a page that features bring.
public struct LibraryRow: Identifiable {
  public let id: String
  public let symbol: String
  public let title: StringKey
  public let route: Route
  /// Instead of pushing `route`: a page with a stack of its own, shown over the shell.
  public let open: (@MainActor () -> Void)?
  /// The row stands for this place of the bar, and is only there while the bar does not show it: a phone's bar has Albums or
  /// Spaces, the Library the other.
  public let place: ShellPlace?

  public init(
    _ id: String, _ symbol: String, _ title: StringKey, _ route: Route, place: ShellPlace? = nil, open: (@MainActor () -> Void)? = nil
  ) {
    self.open = open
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

#if canImport(UIKit)
import SwiftUI
import UIDesign

/// The Library's first page: shelves on top, then a row for each page.
public struct LibraryScreen: View {
  private let model: ShellModel
  private let rows: [LibraryRow]
  private let shelves: [AnyView]
  @Environment(\.strings) private var tr

  public init(_ model: ShellModel, rows: [LibraryRow], shelves: [AnyView]) {
    self.model = model
    self.rows = rows
    self.shelves = shelves
  }

  public var body: some View {
    List {
      ForEach(shelves.indices, id: \.self) { shelves[$0].listRowSeparator(.hidden) }
      Section {
        ForEach(LibraryRow.shown(rows, bar: model.bar.places)) { row in
          Group {
            if let open = row.open {
              Button(action: open) { Label(tr(row.title), systemImage: row.symbol) }
            } else {
              NavigationLink(value: row.route) { Label(tr(row.title), systemImage: row.symbol) }
            }
          }
          .accessibilityIdentifier("library-\(row.id)")
        }
      }
    }
    .navigationTitle(tr(S.library))
    .shellToolbar()
  }
}
#endif
