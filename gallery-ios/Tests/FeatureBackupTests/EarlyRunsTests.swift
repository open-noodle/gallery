import CoreAPI
import CoreBackup
import Synchronization
import Testing
@testable import FeatureBackup

/// Found in review: a launch in the background brings no screen up, so the backup was not there when the system handed over a
/// task, which ended at once and asked for no other. Nothing ran in the background after the app had been ended.
struct EarlyRunsTests {
  final class Run: Execution {
    let finished = Mutex<[Bool]>([])
    func finish(_ isDone: Bool) { finished.withLock { $0.append(isDone) } }
    func progress(_ done: Int64, of all: Int64) {}
  }

  final class Backup: Sendable {
    let calls = Mutex<[String]>([])
  }

  final class Asked: Sendable {
    let count = Mutex(0)
  }

  private func runs() -> (EarlyRuns<Backup>, Asked) {
    let asked = Asked()
    let runs = EarlyRuns<Backup>(
      began: { backup, kind, _ in backup.calls.withLock { $0.append("began \(kind)") } },
      expired: { backup, kind in backup.calls.withLock { $0.append("expired \(kind)") } },
      needed: { asked.count.withLock { $0 += 1 } }
    )
    return (runs, asked)
  }

  @Test func aTaskBeforeTheBackupWaitsForItAndAsksForIt() {
    let (runs, asked) = runs()
    let run = Run(), backup = Backup()
    _ = runs.arrived(.refresh, run)
    #expect(run.finished.withLock { $0 }.isEmpty)
    #expect(asked.count.withLock { $0 } == 1)
    runs.attach(backup)
    #expect(backup.calls.withLock { $0 } == ["began refresh"])
    runs.attach(backup)
    #expect(backup.calls.withLock { $0 } == ["began refresh"], "once")
  }

  @Test func oneTheSystemTakesBackBeforeTheBackupCameEndsAndIsNotBegun() {
    let (runs, _) = runs()
    let run = Run(), backup = Backup()
    let expire = runs.arrived(.processing, run)
    expire()
    #expect(run.finished.withLock { $0 } == [false])
    runs.attach(backup)
    #expect(backup.calls.withLock { $0 }.isEmpty)
  }

  @Test func onceTheBackupIsThereATaskBeginsAtOnceAndItsExpiryGoesToIt() {
    let (runs, asked) = runs()
    let run = Run(), backup = Backup()
    runs.attach(backup)
    let expire = runs.arrived(.processing, run)
    expire()
    #expect(backup.calls.withLock { $0 } == ["began processing", "expired processing"])
    #expect(asked.count.withLock { $0 } == 0)
    #expect(run.finished.withLock { $0 }.isEmpty)
  }
}
