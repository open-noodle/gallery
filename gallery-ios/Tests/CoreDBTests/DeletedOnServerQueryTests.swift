import CoreModel
import Foundation
import Testing
@testable import CoreDB

/// The offer of what the server deleted is read at every backup status: from the trash's own index, the deleted ones' table and
/// the device's checksum index, never by reading every asset or every photo.
struct DeletedOnServerQueryTests {
  @Test func itScansNoTable() throws {
    let path = FileManager.default.temporaryDirectory.appendingPathComponent("gone-\(UUID().uuidString).db").path
    defer { try? FileManager.default.removeItem(atPath: path) }
    let sql = try Sql(path: path)
    try Migrations.core.run(sql)
    let plan = try sql.query("EXPLAIN QUERY PLAN " + deletedOnServerStatement, [(any Bindable)?](repeating: nil, count: 2)) { $0.text(3) }
    #expect(plan.contains { $0.contains("USING INDEX remote_asset_trashed") || $0.contains("USING COVERING INDEX remote_asset_trashed") }, "\(plan)")
    #expect(plan.contains { $0.hasPrefix("SEARCH g USING PRIMARY KEY") }, "\(plan)")
    #expect(plan.contains { $0.hasPrefix("SEARCH d USING") && $0.contains("INDEX device_asset_checksum") }, "\(plan)")
    let scans = plan.filter { $0.hasPrefix("SCAN") && $0 != "SCAN x" && $0 != "SCAN sync_state" }
    #expect(scans.isEmpty, "\(plan)")
  }
}
