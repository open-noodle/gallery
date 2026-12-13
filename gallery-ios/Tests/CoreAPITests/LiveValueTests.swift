import Foundation
import Testing
@testable import CoreAPI

struct LiveValueTests {
  /// Cancelling one who reads the values and changing them wait for each other's lock when they meet.
  @Test(.timeLimit(.minutes(2))) func cancellingAReaderWhileTheValueChangesNeverWaitsForEver() async {
    let value = LiveValue(0)
    await withTaskGroup(of: Void.self) { group in
      for lane in 0..<8 {
        group.addTask {
          for i in 0..<1_500 {
            let reader = Task { for await _ in value.values() { await Task.yield() } }
            value.set(lane * 10_000 + i)
            if i % 3 == 0 { await Task.yield() }
            value.set(-i)
            reader.cancel()
            value.set(i)
            await reader.value
          }
        }
      }
    }
  }

  @Test func aReaderThatEndedIsForgotten() async throws {
    let value = LiveValue(0)
    #expect(await value.first { $0 == 0 } == 0)
    let reader = Task { for await _ in value.values() {} }
    reader.cancel()
    await reader.value
    for _ in 0..<2_000 where value.readers > 0 { try await Task.sleep(for: .milliseconds(1)) }
    #expect(value.readers == 0)
  }
}
