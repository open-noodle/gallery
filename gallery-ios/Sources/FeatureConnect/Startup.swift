import CoreAPI
import CoreREST
import GalleryStrings
import Observation
import SwiftUI
import UIDesign

/// Comes up in the end: a start that fails waits to be retried, and one before the first unlock tries again by itself.
@MainActor @Observable
public final class Startup<Core: Sendable> {
  public enum State {
    case starting
    case failed(any Error)
    case ready(Core)
  }

  public private(set) var state = State.starting
  @ObservationIgnored private let make: @Sendable () async throws -> Core
  @ObservationIgnored private let clearAll: @MainActor () throws -> Void
  /// The error says only that the device was not unlocked yet.
  @ObservationIgnored private let saysLocked: (any Error) -> Bool
  @ObservationIgnored private let isUnlocked: @MainActor () -> Bool
  @ObservationIgnored private let onFailure: @MainActor (any Error) -> Void
  @ObservationIgnored private var isRunning = false
  @ObservationIgnored private var isLocked = false

  public init(
    saysLocked: @escaping (any Error) -> Bool, isUnlocked: @escaping @MainActor () -> Bool, onFailure: @escaping @MainActor (any Error) -> Void,
    clear: @escaping @MainActor () throws -> Void, make: @escaping @Sendable () async throws -> Core
  ) {
    self.saysLocked = saysLocked
    self.isUnlocked = isUnlocked
    self.onFailure = onFailure
    clearAll = clear
    self.make = make
  }

  public func start() {
    if case .ready = state { return }
    guard !isRunning else { return }
    isRunning = true
    isLocked = false
    state = .starting
    Task {
      defer { isRunning = false }
      for attempt in 1...2 {
        do {
          return state = .ready(try await make())
        } catch {
          guard saysLocked(error) else { return fail(error) }
          if !isUnlocked() { return isLocked = true }
          // Unlocked meanwhile, which nothing would tell of again. One that still says so is broken.
          if attempt == 2 { fail(error) }
        }
      }
    }
  }

  public func unlocked() { if isLocked { start() } }

  public func clear() {
    do {
      try clearAll()
      start()
    } catch {
      fail(error)
    }
  }

  private func fail(_ error: any Error) {
    onFailure(error)
    state = .failed(error)
  }
}

/// What the failure screen says, and whether clearing the app's data is offered: it wipes the keychain, so it cannot help when the
/// keychain is what fails.
struct StartupFailureWords {
  let message: StringKey
  let offersClear: Bool

  init(_ problem: StartupProblem) {
    switch problem {
    case .keychain: (message, offersClear) = (S.startup_keychain_failed, false)
    case .storageFull: (message, offersClear) = (S.startup_storage_full, false)
    case .other: (message, offersClear) = (S.scaffold_body_error_unrecoverable, true)
    }
  }
}

/// The app cannot come up: its storage does not open, or is of a later version, or the keychain refuses.
public struct StartupFailureScreen: View {
  private let words: StartupFailureWords
  private let failure: String
  private let log: SharedText
  private let retry: () -> Void
  private let copy: () -> Void
  private let clear: () -> Void
  @State private var isConfirming = false
  @Environment(\.strings) private var tr

  public init(
    _ problem: StartupProblem, failure: String, log: SharedText, retry: @escaping () -> Void, copy: @escaping () -> Void,
    clear: @escaping () -> Void
  ) {
    words = StartupFailureWords(problem)
    self.failure = failure
    self.log = log
    self.retry = retry
    self.copy = copy
    self.clear = clear
  }

  public var body: some View {
    Form {
      Section { Notice(tr(words.message), .problem).accessibilityIdentifier("startup-failure") }
      Section {
        Text(failure).font(.footnote.monospaced()).environment(\.layoutDirection, .leftToRight).textSelection(.enabled)
      }
      Section { MainButton(tr(S.retry), action: retry) }
      Section {
        Button(tr(S.copy_to_clipboard), action: copy)
        ShareLink(item: log, preview: SharePreview(tr(S.logs))) { Text(tr(S.share_logs)) }
        if words.offersClear { Button(tr(S.reset_sqlite_clear_app_data), role: .destructive) { isConfirming = true } }
      }
    }
    .formWidth()
    .pageColor()
    .confirmationDialog(tr(S.reset_sqlite_clear_app_data), isPresented: $isConfirming, titleVisibility: .visible) {
      Button(tr(S.confirm), role: .destructive, action: clear)
      Button(tr(S.cancel), role: .cancel) {}
    } message: {
      Text(tr(S.reset_sqlite_confirmation))
    }
  }
}
