import CoreAPI
import CoreModel
import Foundation
import Synchronization

/// A photo of the library as a file, with its edits: to be shared. From iCloud when it is only there.
public struct PhotoExport: DeviceFiles {
  private let reader: any PhotoReader

  public init(_ reader: any PhotoReader) { self.reader = reader }

  public func write(
    _ key: DeviceKey, video: Bool, to url: URL, progress: @escaping @Sendable (Double) -> Void
  ) async throws {
    guard FileManager.default.createFile(atPath: url.path, contents: nil) else { throw CocoaError(.fileWriteUnknown) }
    let handle = try FileHandle(forWritingTo: url)
    // One that was cancelled may still hand on a block.
    let open = Mutex<FileHandle?>(handle)
    defer { try? open.withLock { handle in defer { handle = nil }; return handle }?.close() }
    try await reader.read(key, video ? .pairedVideo : .current, network: true, progress: progress) { data in
      try open.withLock { try $0?.write(contentsOf: data) }
    }
  }
}
