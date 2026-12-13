import Foundation
import Testing
@testable import CoreHTTP

struct LaterTests {
  /// A cancellation that comes while a caller starts to wait. Resumed twice, the process ends.
  @Test func aCallerCancelledWhileItStartsToWaitIsAnsweredOnce() async {
    for _ in 0..<20_000 {
      let later = Later<Int>()
      let task = Task.detached { try await later.value() }
      let cancelling = Task.detached { task.cancel() }
      await cancelling.value
      await #expect(throws: CancellationError.self) { try await task.value }
    }
  }

  @Test func everyCallerIsAnsweredOnceWhateverComesFirst() async throws {
    for round in 0..<2_000 {
      let later = Later<Int>()
      let tasks = (0..<4).map { _ in Task.detached { try await later.value() } }
      let finishing = Task.detached { later.finish(.success(round)) }
      tasks[0].cancel()
      tasks[1].cancel()
      await finishing.value
      for task in tasks[2...] { #expect(try await task.value == round) }
      for task in tasks[..<2] {
        do { #expect(try await task.value == round) } catch { #expect(error is CancellationError) }
      }
      #expect(try await later.value() == round)
    }
  }
}
