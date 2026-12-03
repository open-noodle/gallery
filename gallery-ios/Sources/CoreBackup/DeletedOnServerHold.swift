import CoreAPI
import CoreModel
import Foundation

// Photos deleted on the server that are still on this device wait for the user's answer (owner, 2026-12-03): the user deleted
// them on purpose, so backup does not upload them again while they are offered. Delete takes them off the device; Keep puts
// them in `kept_off`. Until then they count in no group of the backup screen, only on its card.

/// What `BackupFacts.deletedOnServer` lists, less what the user keeps off the server and what is on its way to it again: the
/// journal knows that the server took the bytes again, or may have, before any sync does. What the user asked to upload
/// (a manual request) is on its way too.
func offeredDeletedOnServer(_ session: Session, _ facts: any BackupFacts, _ journal: Journal) async throws -> [DeletedOnServer] {
  guard let found = try await facts.deletedOnServer(session), !found.isEmpty else { return [] }
  let account = session.account
  let accepted = Set(try await journal.accepted(account).map(\.sha1))
  var busy = Set(try await journal.keptOff(account))
  busy.formUnion(try await journal.handed(account).map(\.device))
  busy.formUnion(try await journal.manual(account).map(\.device))
  busy.formUnion(try await journal.attempts(account).filter { $0.phase != .failed && $0.phase != .attached }.map(\.device))
  return found.filter { !busy.contains($0.device) && !accepted.contains($0.sha1) }
}

/// Of those offered, the ones backup would otherwise upload: deleted for good, so not in the server's trash.
func heldForAnswer(_ session: Session, _ facts: any BackupFacts, _ journal: Journal) async throws -> Set<DeviceKey> {
  Set(try await offeredDeletedOnServer(session, facts, journal).filter { !$0.isInTrash }.map(\.device))
}
