import CoreAPI
import CoreModel
import Foundation
import GalleryStrings
import UIMotion

/// Whether Edit is offered for a photo, before the editor asks the server everything. The owner's photos are known at
/// once; for anybody else's the server is asked once (`POST /assets/editable`), where it can be, because a space's owners and
/// editors may edit their members' photos (#734). Until it answers, Edit is not offered.
@MainActor public final class EditorEntry {
  public let services: EditorServices
  /// Told when the server's answer about a photo arrived, so the viewer can show Edit.
  public var onKnown: @MainActor (RemoteId) -> Void = { _ in }
  private var known: [RemoteId: Bool] = [:]
  private var asking: Set<RemoteId> = []

  public init(_ services: EditorServices) { self.services = services }

  /// Offered, possibly disabled while offline.
  public func offers(_ row: ViewerRow) -> Bool {
    let facts = services.facts(row, serverSaysEditable: answer(row))
    return editorTools(facts, services.support()).offersAny
  }

  /// The photo to edit on this device; nil when the server edits it, or nobody does.
  public func onDevice(_ row: ViewerRow) -> PhotoHere? {
    editPlace(services.facts(row)) == .device ? PhotoHere(row) : nil
  }

  /// The photo to edit on this device should the server turn out to be away; nil when only the server can edit it.
  public func fallback(_ row: ViewerRow) -> PhotoHere? {
    var facts = services.facts(row)
    facts.isOffline = true
    return editPlace(facts) == .device ? PhotoHere(row) : nil
  }

  /// The server's answer for somebody else's photo; asks for it the first time.
  private func answer(_ row: ViewerRow) -> Bool? {
    guard let id = row.ref.remote, row.owner != services.user() else { return nil }
    guard services.support().asksWhoMayEdit else { return nil }
    if let said = known[id] { return said }
    ask(id)
    // Not offered until the server says so.
    return false
  }

  private func ask(_ id: RemoteId) {
    guard !asking.contains(id), !services.isOffline() else { return }
    asking.insert(id)
    let server = services.server
    Task { [weak self] in
      let said = try? await server.editable([id])
      guard let self else { return }
      asking.remove(id)
      guard let said else { return }
      known[id] = said.contains(id)
      if said.contains(id) { onKnown(id) }
    }
  }

  /// The answers of another account or server are not this one's.
  public func forget() {
    known = [:]
    asking = []
  }
}
