import CoreModel
import CoreREST
import Foundation

/// The trash on the server: `POST /trash/empty` and `POST /trash/restore`, each answering how many photos it changed.
public struct LibraryTrashCalls: LibraryTrash {
  private let api: TrashAPI

  public init(_ caller: ApiCaller) { api = TrashAPI(caller) }

  public func empty() async throws -> Int { try await api.emptyTrash().count }
  public func restoreAll() async throws -> Int { try await api.restoreTrash().count }
}
