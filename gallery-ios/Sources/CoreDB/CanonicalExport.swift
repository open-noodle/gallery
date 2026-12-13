import CoreModel
import Foundation

/// A value of the canonical export.
public enum CanonicalValue: Equatable, Sendable {
  case null
  case bool(Bool)
  case int(Int64)
  case real(Double)
  case text(String)
  /// JSON text to be read as a value, not as a string.
  case json(String)
}

extension Sql {
  /// The remote tables as `fixtures/sync/README.md` writes them, so that two apps with different storage compare equal. Only
  /// non-empty tables are listed.
  ///
  /// `idText` names an id and `bytesText` a checksum or thumbhash: fixtures use short names for some, and the runner that mapped
  /// those to UUIDs and bytes maps them back here.
  public func canonicalExport(
    idText: (RemoteId) -> String = \.description, bytesText: (Data) -> String = { $0.base64EncodedString() }
  ) throws -> [String: [[String: CanonicalValue]]] {
    var out: [String: [[String: CanonicalValue]]] = [:]
    for table in RemoteTable.allCases {
      let columns = table.columns.filter { $0.canonical != nil }
      let rows = try query("SELECT \(columns.map(\.name).joined(separator: ", ")) FROM \(table.table)") { row in
        Dictionary(uniqueKeysWithValues: columns.enumerated().map { i, column in
          (column.canonical ?? "", canonical(table, column, row, Int32(i), idText, bytesText))
        })
      }
      if rows.isEmpty { continue }
      let key = table.key.compactMap { name in columns.first { $0.name == name }?.canonical }
      out[table.table] = rows.sorted { a, b in
        for name in key {
          let order = compare(a[name] ?? .null, b[name] ?? .null)
          if order != 0 { return order < 0 }
        }
        return false
      }
    }
    return out
  }

  private func canonical(
    _ table: RemoteTable, _ column: Column, _ row: Row, _ i: Int32, _ idText: (RemoteId) -> String, _ bytesText: (Data) -> String
  ) -> CanonicalValue {
    if row.isNull(i) { return .null }
    switch column.kind {
    case .id: return .text(idText(row.id(i)))
    case .bool: return .bool(row.bool(i))
    case .day: return .text(dayText(row.long(i)))
    case .bytes: return .text(bytesText(row.blob(i)))
    case .json: return .json(row.text(i))
    // Flutter stores this one order as an integer column of its own, not as an enum.
    case .enum where table == .sharedSpaceAlbum && column.name == "asset_order": return .int(row.text(i) == "asc" ? 0 : 1)
    case .enum, .text: return .text(row.text(i))
    case .int, .time: return .int(row.long(i))
    case .real: return .real(row.real(i))
    }
  }
}

/// yyyy-MM-dd in the Gregorian calendar of all years, as Dart and SQLite have it. Foundation's is Julian before 1582.
func dayText(_ day: Int64) -> String {
  // Howard Hinnant's civil_from_days: 400 years at a time, from 1 March of year 0.
  let shifted = day + 719_468
  let era = (shifted >= 0 ? shifted : shifted - 146_096) / 146_097
  let ofEra = shifted - era * 146_097
  let year = (ofEra - ofEra / 1460 + ofEra / 36_524 - ofEra / 146_096) / 365
  let ofYear = ofEra - (365 * year + year / 4 - year / 100)
  let march = (5 * ofYear + 2) / 153
  let month = march < 10 ? march + 3 : march - 9
  func digits(_ value: Int64, _ count: Int) -> String {
    let text = String(value)
    return String(repeating: "0", count: max(0, count - text.count)) + text
  }
  let civil = year + era * 400 + (month <= 2 ? 1 : 0)
  return "\(digits(civil, 4))-\(digits(month, 2))-\(digits(ofYear - (153 * march + 2) / 5 + 1, 2))"
}

/// Null first, then numbers, then strings by UTF-16 code unit.
private func compare(_ a: CanonicalValue, _ b: CanonicalValue) -> Int {
  func split(_ value: CanonicalValue) -> (Int, Double, String) {
    switch value {
    case .null: (0, 0, "")
    case .bool(let value): (1, value ? 1 : 0, "")
    case .int(let value): (1, Double(value), "")
    case .real(let value): (1, value, "")
    case .text(let value), .json(let value): (2, 0, value)
    }
  }
  let (x, y) = (split(a), split(b))
  if x.0 != y.0 { return x.0 - y.0 }
  if x.1 != y.1 { return x.1 < y.1 ? -1 : 1 }
  if x.2.utf16.elementsEqual(y.2.utf16) { return 0 }
  return x.2.utf16.lexicographicallyPrecedes(y.2.utf16) ? -1 : 1
}
