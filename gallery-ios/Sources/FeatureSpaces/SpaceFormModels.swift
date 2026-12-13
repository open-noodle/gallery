import CoreAPI
import CoreModel
import Foundation
import Observation

/// A new space: its name, if given a description, and its color (`spaces.page.dart`; the web's create dialog has the color).
@MainActor @Observable
public final class CreateSpaceModel {
  public var name = ""
  public var description = ""
  public var color = SpaceColor.primary
  /// Put in it as soon as it is made, as the create-album sheet does.
  public private(set) var photos: [AssetRef] = []
  public private(set) var isCreating = false
  /// What adding the photos came to, when there were any.
  public private(set) var added: AddResult?
  @ObservationIgnored let ports: SpacesPorts

  public init(_ ports: SpacesPorts) { self.ports = ports }

  public var canCreate: Bool { !name.trimmed.isEmpty && !isCreating }

  /// Those chosen before stay, once each.
  public func add(_ more: [AssetRef]) {
    let had = Set(photos.map(\.row))
    photos += more.filter { !had.contains($0.row) }
  }

  public func remove(_ photo: AssetRef) { photos.removeAll { $0.row == photo.row } }

  /// Nil while it is being made already. The space is made first; its photos go in after, and what became of them is `added`.
  public func create() async -> SpaceResult? {
    guard canCreate else { return nil }
    isCreating = true
    defer { isCreating = false }
    let made = await ports.spaces.start(.create(name: name, description: description, color: color)).value
    if made.error == nil, let id = made.created, !photos.isEmpty { added = await ports.spaces.add(photos, to: id).value }
    return made
  }
}

/// Name, description and color of a space (`space_edit_sheet.widget.dart`). What was not changed is not sent: a space without a
/// description has none on the server, and a rename must not give it an empty one.
@MainActor @Observable
public final class EditSpaceModel {
  public var name: String
  public var description: String
  public var color: SpaceColor
  public private(set) var isSaving = false
  @ObservationIgnored private let original: Space
  @ObservationIgnored private let save: (SpaceEdit) async -> AppError?

  /// The longest the server takes (`SharedSpaceUpdateDto`), as the Flutter app limits them.
  public static let mostName = 100
  public static let mostDescription = 500

  public init(_ space: Space, save: @escaping (SpaceEdit) async -> AppError?) {
    original = space
    self.save = save
    name = space.name
    description = space.description
    color = space.color ?? .primary
  }

  public var edit: SpaceEdit {
    SpaceEdit(
      name: name.trimmed == original.name ? nil : name, description: description == original.description ? nil : description,
      color: color == (original.color ?? .primary) ? nil : color
    )
  }

  public var canSave: Bool {
    !name.trimmed.isEmpty && name.count <= Self.mostName && description.count <= Self.mostDescription && !isSaving && edit != SpaceEdit()
  }

  /// Nil when the server did it.
  public func commit() async -> AppError? {
    guard canSave else { return nil }
    isSaving = true
    defer { isSaving = false }
    return await save(edit)
  }
}

extension String {
  var trimmed: String { trimmingCharacters(in: .whitespacesAndNewlines) }
}
