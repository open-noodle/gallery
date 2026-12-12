import CoreDevice
import CoreModel
import Foundation
import GalleryPhotos
import Photos
import Synchronization
import Testing

/// What uploads rest on (slice 8). PhotoKit hands the files of the app over on one queue: while somebody takes one slowly, no other
/// is read by anybody, hashing included. So a file is read as a whole before it is sent (`Staging`), and never as slowly as a
/// connection takes it.
extension OnePhotoLibrary {
  @Suite(.enabled(if: PHPhotoLibrary.authorizationStatus(for: .readWrite) == .authorized), .timeLimit(.minutes(2)))
  struct SendingTests {
    let reader = SystemPhotoReader()

    @Test func whileOneReadingWaitsNoOtherIsServedAndThenAllGoOn() async throws {
      let first = try await Person.photo(), second = try await Person.photo()
      let gate = DispatchSemaphore(value: 0), began = Mutex(false), others = Mutex(0)
      let slow = Task {
        try await reader.read(DeviceKey(first), .current, network: false, progress: { _ in }) { _ in
          if began.withLock({ was in defer { was = true }; return !was }) { _ = gate.wait(timeout: .now() + 20) }
        }
      }
      while !began.withLock({ $0 }) { try await Task.sleep(for: .milliseconds(10)) }
      let other = Task {
        try await reader.read(DeviceKey(second), .current, network: false, progress: { _ in }) { data in others.withLock { $0 += data.count } }
      }
      try await Task.sleep(for: .seconds(2))
      #expect(others.withLock { $0 } == 0, "one queue; when this fails, Staging may read several at once")
      gate.signal()
      try await slow.value
      try await other.value
      #expect(others.withLock { $0 } > 0)
    }

    /// What has been given up leaves the queue to the others as soon as its block was taken.
    @Test func aReadingThatWasGivenUpIsInNobodysWay() async throws {
      let first = try await Person.photo(), second = try await Person.photo()
      let began = Mutex(false), others = Mutex(0)
      let task = Task {
        try await reader.read(DeviceKey(first), .current, network: false, progress: { _ in }) { _ in
          began.withLock { $0 = true }
          throw CancellationError()
        }
      }
      while !began.withLock({ $0 }) { try await Task.sleep(for: .milliseconds(10)) }
      task.cancel()
      await #expect(throws: CancellationError.self) { try await task.value }
      try await reader.read(DeviceKey(second), .current, network: false, progress: { _ in }) { data in others.withLock { $0 += data.count } }
      #expect(others.withLock { $0 } > 0)
    }
  }
}
