import Foundation

// Who may change what about a photo or a person. Pure: the server decides in the end, and this only says what is
// offered. What is not known grants nothing, except a space role, which the server decides as Flutter's
// `driftSpaceEditableProvider` lets it.

/// Every change of facts the details, the person page and a selection offer.
public enum FactEdit: String, CaseIterable, Sendable {
  case description, dateTime, rating, addTag, removeTag, location
  /// Add a name, or rename, from the people of a photo.
  case nameOnPhoto
  /// From the person's own page.
  case personName, personBirthday
  /// Which of their faces is their picture.
  case personPicture
}

public enum EditAccess: Hashable, Sendable {
  case hidden
  /// Shown, greyed, and saying why.
  case disabled(DisabledReason)
  case allowed

  public var isOffered: Bool { self != .hidden }
}

public enum DisabledReason: Hashable, Sendable { case offline }

/// What the answer depends on.
public struct EditFacts: Sendable {
  /// The photo is the viewer's own. False for a person's page, which has no photo.
  public var ownsPhoto: Bool
  /// The person it is about, for the edits of people.
  public var person: Person?
  /// The viewer's role in the person's space; nil while it is not known.
  public var spaceRole: SpaceRole?
  /// Opened from a shared link: nobody is signed in.
  public var isSharedLink: Bool
  public var isOnline: Bool
  /// 12.5.
  public var isReadOnly: Bool
  /// The user's preferences on the server.
  public var tagsEnabled: Bool
  public var ratingsEnabled: Bool
  /// A Gallery server: it has spaces, and their people.
  public var hasSpaces: Bool

  public init(
    ownsPhoto: Bool = false, person: Person? = nil, spaceRole: SpaceRole? = nil, isSharedLink: Bool = false,
    isOnline: Bool = true, isReadOnly: Bool = false, tagsEnabled: Bool = false, ratingsEnabled: Bool = false,
    hasSpaces: Bool = false
  ) {
    self.ownsPhoto = ownsPhoto
    self.person = person
    self.spaceRole = spaceRole
    self.isSharedLink = isSharedLink
    self.isOnline = isOnline
    self.isReadOnly = isReadOnly
    self.tagsEnabled = tagsEnabled
    self.ratingsEnabled = ratingsEnabled
    self.hasSpaces = hasSpaces
  }
}

/// The facts of a photo are its owner's, as in Flutter (`ownedAssetsActionProvider`); a space's editors may on the web
/// (`canEdit`), which the owner has not decided for the apps. A person is the viewer's own, or a space's, whose owners and editors
/// name them. On another's photo the people are read-only (`people_details.widget.dart`).
public func editAccess(_ edit: FactEdit, _ f: EditFacts) -> EditAccess {
  if f.isSharedLink || f.isReadOnly { return .hidden }
  let offered: Bool
  switch edit {
  case .description, .dateTime, .location: offered = f.ownsPhoto
  case .rating: offered = f.ownsPhoto && f.ratingsEnabled
  case .addTag, .removeTag: offered = f.ownsPhoto && f.tagsEnabled
  case .nameOnPhoto:
    offered = f.ownsPhoto && f.person.map { $0.ref.space == nil && !$0.isOthers } == true
  case .personName, .personBirthday:
    guard let person = f.person else { return .hidden }
    if person.ref.space == nil {
      offered = !person.isOthers
    } else {
      offered = f.hasSpaces && (f.spaceRole == nil || f.spaceRole == .owner || f.spaceRole == .editor)
    }
  case .personPicture:
    // Whoever names them chooses it, as on the web. Only a Gallery server lists their faces.
    return f.hasSpaces ? editAccess(.personName, f) : .hidden
  }
  if !offered { return .hidden }
  return f.isOnline ? .allowed : .disabled(.offline)
}
