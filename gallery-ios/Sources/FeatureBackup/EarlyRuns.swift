import CoreAPI
import CoreBackup
import Synchronization

/// Tasks the system hands over before the backup is there. A launch in the background brings no screen up, and the backup is
/// built once the app starts: they wait for it, and ask for it, until the system takes them back (otherwise they
/// ended at once and asked for no other, so nothing ran in the background after the app had been ended).
final class EarlyRuns<Backup: Sendable>: Sendable {
  private struct Waiting {
    let id: Int
    let kind: RunKind
    let execution: any Execution
  }

  private struct State {
    var backup: Backup?
    var waiting: [Waiting] = []
    var next = 0
  }

  private let state = Mutex(State())
  private let began: @Sendable (Backup, RunKind, any Execution) -> Void
  private let expired: @Sendable (Backup, RunKind) -> Void
  private let needed: @Sendable () -> Void

  init(
    began: @escaping @Sendable (Backup, RunKind, any Execution) -> Void, expired: @escaping @Sendable (Backup, RunKind) -> Void,
    needed: @escaping @Sendable () -> Void
  ) {
    self.began = began
    self.expired = expired
    self.needed = needed
  }

  /// Returns what to do when the system takes it back.
  func arrived(_ kind: RunKind, _ execution: any Execution) -> @Sendable () -> Void {
    let (backup, id): (Backup?, Int) = state.withLock { state in
      if let backup = state.backup { return (backup, -1) }
      state.next += 1
      state.waiting.append(Waiting(id: state.next, kind: kind, execution: execution))
      return (nil, state.next)
    }
    if let backup {
      began(backup, kind, execution)
      return { [expired] in expired(backup, kind) }
    }
    needed()
    return { [weak self] in self?.expire(id, kind) }
  }

  func attach(_ backup: Backup) {
    let waiting = state.withLock { state in
      state.backup = backup
      defer { state.waiting = [] }
      return state.waiting
    }
    for run in waiting { began(backup, run.kind, run.execution) }
  }

  private func expire(_ id: Int, _ kind: RunKind) {
    let (backup, run): (Backup?, Waiting?) = state.withLock { state in
      guard let at = state.waiting.firstIndex(where: { $0.id == id }) else { return (state.backup, nil) }
      return (nil, state.waiting.remove(at: at))
    }
    if let run { return run.execution.finish(false) }
    // It began meanwhile.
    if let backup { expired(backup, kind) }
  }
}
