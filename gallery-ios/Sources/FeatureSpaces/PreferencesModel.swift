import CoreAPI
import CoreModel
import Foundation
import Observation

/// What the viewer chooses for themselves in a space: their timeline, and what of theirs the other members see. Every member
/// has these, whatever their role. Reads only while `run` does.
@MainActor @Observable
public final class PreferencesModel {
  public enum Choice: Hashable, CaseIterable, Sendable {
    case timeline, personNames, favorites

    /// Nil for the one that is synced.
    var preference: MemberPreference? {
      switch self {
      case .timeline: nil
      case .personNames: .sharePersonNames
      case .favorites: .shareFavorites
      }
    }
  }

  public let id: RemoteId
  public private(set) var space: Space?
  public private(set) var status = SpacesStatus.unknown
  /// Chosen here, shown at once: until the server refuses, or until the space says so itself.
  public private(set) var asked: [Choice: Bool] = [:]
  /// One at a time: the switches wait for the answer.
  public private(set) var isBusy = false

  @ObservationIgnored let ports: SpacesPorts
  @ObservationIgnored private var reading: Task<Void, Never>?

  public init(_ id: RemoteId, _ ports: SpacesPorts) {
    self.id = id
    self.ports = ports
  }

  /// Most of these are not synced, so what another device chose is read from the server each time they are shown.
  public func run() async {
    reading = Task { [ports, id] in _ = await ports.spaces.refresh(id) }
    await withTaskGroup(of: Void.self) { group in
      group.addTask { for await now in self.ports.spaces.space(self.id) { await self.set(now) } }
      group.addTask { for await now in self.ports.status() { await self.set(now) } }
    }
  }

  private func set(_ now: Space?) {
    if space != now { space = now }
    if !isBusy { asked = asked.filter { $0.value != said($0.key) } }
  }

  private func set(_ now: SpacesStatus) { if status != now { status = now } }

  /// What the space says, nil where the server did not: an older one has no such choice.
  private func said(_ choice: Choice) -> Bool? {
    guard let space else { return nil }
    guard let preference = choice.preference else { return space.showsInTimeline }
    return space.preferences[preference]
  }

  /// Those this server has.
  public var choices: [Choice] { Choice.allCases.filter { said($0) != nil } }

  public func isOn(_ choice: Choice) -> Bool { asked[choice] ?? said(choice) ?? false }

  public var access: AlbumAccess { spaceAccess(.setPreferences, space?.role, status.context) }

  /// Why the server did not do it, or nil; then it is as it was.
  public func set(_ choice: Choice, _ on: Bool) async -> AppError? {
    guard !isBusy, isOn(choice) != on else { return nil }
    isBusy = true
    asked[choice] = on
    // An answer asked for before the choice would be written over it.
    await reading?.value
    let change: SpaceChange = choice.preference.map { .prefer(id, $0, on) } ?? .showInTimeline(id, on)
    let error = await ports.spaces.start(change).value.error
    if error != nil || said(choice) == on { asked[choice] = nil }
    isBusy = false
    return error
  }
}
