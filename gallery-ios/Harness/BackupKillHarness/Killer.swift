import Foundation
import Synchronization

/// Where the process may be killed: every named point it passes is written to a file, in order, and at the chosen one the
/// process sends itself SIGKILL. Nothing of this is in any module the app links; the points are the ports and hooks the app
/// has anyway (the engine's steps, the device index's store, the photo reader).
final class Killer: Sendable {
  struct Target: Hashable, Sendable {
    let point: String
    let nth: Int
  }

  private let target: Target?
  private let counts = Mutex<[String: Int]>([:])
  private let file: FileHandle?

  init(target: Target?, record: URL?) {
    self.target = target
    if let record {
      if !FileManager.default.fileExists(atPath: record.path) { FileManager.default.createFile(atPath: record.path, contents: nil) }
      let handle = try? FileHandle(forWritingTo: record)
      _ = try? handle?.seekToEnd()
      file = handle
    } else {
      file = nil
    }
  }

  /// Passes `name`. Never returns when it is the chosen point.
  func point(_ name: String) {
    let nth = counts.withLock { counts in
      counts[name, default: 0] += 1
      return counts[name] ?? 0
    }
    // One write(2) per line, unbuffered: what was written is in the kernel when the process dies.
    file?.write(Data("\(name)\n".utf8))
    guard let target, target.point == name, target.nth == nth else { return }
    file?.write(Data("KILLED \(name) #\(nth)\n".utf8))
    kill(getpid(), SIGKILL)
    // SIGKILL is not delivered later than this, but nothing after it may run if it were.
    while true { pause() }
  }
}

/// What the harness is doing: a photo is read by the hasher and by the uploader, and the point says which.
final class Phase: Sendable {
  private let value = Mutex("start")
  var name: String { value.withLock { $0 } }
  func set(_ name: String) { value.withLock { $0 = name } }
}
