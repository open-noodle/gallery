import CoreAPI
import CoreModel
import Foundation
import GalleryStrings
import Observation
import UIMotion

/// Rotates the photos of a selection (Gallery's batch rotation, web's `RotateAction`). Each photo keeps its crop and mirror
/// and is turned further; what the user may not edit is skipped and counted; a refusal counts as failed and leaves that photo
/// as it was. Nothing is said to be rotated before the server took it.
@MainActor @Observable public final class BatchRotation {
  @ObservationIgnored public let services: EditorServices
  public private(set) var isRunning = false

  public struct Outcome: Hashable, Sendable {
    public var rotated = 0
    public var failed = 0
    /// Not the user's to edit, or not a still photo.
    public var skipped = 0
  }

  public init(_ services: EditorServices) { self.services = services }

  /// Offered where the server has Immich's edits; disabled offline like every change (4.12).
  public var isOffered: Bool { services.support().edits && !services.isReadOnly() }

  @discardableResult
  public func rotate(_ rows: [ViewerRow], quarterTurns: Int) async -> Outcome {
    var outcome = Outcome()
    guard !isRunning, !rows.isEmpty else { return outcome }
    if services.isOffline() {
      services.toasts.say(services.strings(S.offline))
      return outcome
    }
    isRunning = true
    defer { isRunning = false }
    let server = services.server
    let support = services.support()
    // Still photos only; whose they are is the server's answer where it gives one.
    let photos = rows.filter { services.facts($0).kind == .image && $0.ref.remote != nil }
    let others = photos.filter { $0.owner == nil || $0.owner != services.user() }.compactMap(\.ref.remote)
    var granted: Set<RemoteId> = []
    if support.asksWhoMayEdit, !others.isEmpty {
      granted = (try? await server.editable(others)) ?? []
    }
    var chosen: [RemoteId] = []
    for row in photos {
      guard let id = row.ref.remote else { continue }
      let said: Bool? = support.asksWhoMayEdit ? (row.owner == services.user() ? true : granted.contains(id)) : nil
      if editorTools(services.facts(row, serverSaysEditable: said), support)[.transform] != .hidden { chosen.append(id) }
    }
    outcome.skipped = rows.count - chosen.count
    for id in chosen {
      do {
        let list = try await server.edits(id)
        // Its list is replaced whole: an edit this app cannot send back would be lost.
        if list.hasUnknown {
          outcome.failed += 1
          continue
        }
        let edits = rotatedEdits(list.edits, quarterTurns: quarterTurns)
        if edits.isEmpty { try await server.removeEdits(id) } else { try await server.setEdits(id, edits) }
        outcome.rotated += 1
      } catch {
        outcome.failed += 1
      }
    }
    say(outcome)
    return outcome
  }

  private func say(_ outcome: Outcome) {
    let s = services.strings
    // One toast holds all of it: a second would replace the first.
    var lines: [String] = []
    if outcome.rotated > 0 { lines.append(s(S.rotated_count, ["count": .number(outcome.rotated)])) }
    if outcome.failed > 0 { lines.append(s(S.rotate_error)) }
    if outcome.skipped > 0 { lines.append(s(S.assets_skipped_not_editable, ["count": .number(outcome.skipped)])) }
    services.feel(outcome.failed > 0 || outcome.rotated == 0 ? .reject : .confirm)
    if !lines.isEmpty { services.toasts.say(lines.joined(separator: "\n")) }
  }
}
