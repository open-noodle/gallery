@testable import CoreAPI
@testable import CoreHTTP
import CoreModel
@testable import CoreSync
import Foundation

/// A value of a test that its closures read and write.
typealias Holder = Shared

/// The core of this app, for the conformance suite.
struct CoreHere: CorePlace {
  let folder = Folder()
  let store = KeptSession()
  var timings = SyncTimings()

  func core(_ address: String) async throws -> OurCore { try await OurCore(folder.url, address, store, timings) }
}

final class OurCore: CoreUnderTest {
  let rig: Rig
  let coordinator: SyncCoordinator
  let zone = LiveValue(TimeZone.gmt)
  let serverChanges = Shared(0)

  init(_ folder: URL, _ address: String, _ store: KeptSession, _ timings: SyncTimings) async throws {
    rig = try await Rig(folder, address, user: nil, store: store)
    coordinator = SyncCoordinator(
      rig.sessions, rig.connection, rig.db, rig.cache, foreground: rig.foreground, zone: zone, log: rig.log, timings: timings,
      onServerChanged: { [serverChanges] in serverChanges.change { $0 += 1 } }
    )
  }

  var session: any SessionPort { rig.sessions }
  var sync: any SyncStatusPort { coordinator }
  func front(_ visible: Bool) { rig.foreground.set(visible) }
  func tables() async throws -> J { try await rig.tables() }

  func close() async {
    await coordinator.stop()
    await rig.close()
  }
}
