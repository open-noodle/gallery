import Foundation
import Testing
@testable import CoreModel

/// Who may change what, every actor against every edit under every condition. The expectations are the table below,
/// written from Flutter's gates (`ownedAssetsActionProvider`, `people_details.widget.dart`, `driftSpaceEditableProvider`) and
/// never from `editAccess` itself.
struct EditRightsTests {
  /// How the viewer stands to the photo and to the person on it.
  enum Actor: String, CaseIterable {
    /// Their own photo, their own person.
    case owner
    /// A photo that reached them through a space, its people the space's, in that role.
    case spaceOwner, spaceEditor, spaceViewer
    /// A partner's photo; its people are the partner's own.
    case partner
    /// Opened from a shared link, nobody signed in.
    case sharedLink
  }

  /// A: allowed. -: hidden. With the server and everything enabled. Offline turns every A into "disabled, offline"; read-only
  /// mode and a shared link hide everything; tags and ratings turned off hide theirs; a server without spaces hides the edits of
  /// a space's people, and the picture of everybody.
  static let table: [FactEdit: [Actor: Bool]] = {
    func row(_ marks: String) -> [Actor: Bool] {
      Dictionary(uniqueKeysWithValues: zip(Actor.allCases, marks.split(separator: " ").map { $0 == "A" }))
    }
    //                             owner sOwner sEditor sViewer partner link
    return [
      .description: row("A - - - - -"),
      .dateTime: row("A - - - - -"),
      .rating: row("A - - - - -"),
      .addTag: row("A - - - - -"),
      .removeTag: row("A - - - - -"),
      .location: row("A - - - - -"),
      .nameOnPhoto: row("A - - - - -"),
      .personName: row("A A A - - -"),
      .personBirthday: row("A A A - - -"),
      .personPicture: row("A A A - - -"),
    ]
  }()

  static let space = RemoteId(high: 9, low: 9)

  static func facts(
    _ actor: Actor, online: Bool, readOnly: Bool, tags: Bool, ratings: Bool, spaces: Bool, roleKnown: Bool = true
  ) -> EditFacts {
    let id = RemoteId(high: 1, low: 2)
    var f = EditFacts(isOnline: online, isReadOnly: readOnly, tagsEnabled: tags, ratingsEnabled: ratings, hasSpaces: spaces)
    switch actor {
    case .owner:
      f.ownsPhoto = true
      f.person = Person(PersonRef(id), name: "Ann")
    case .spaceOwner, .spaceEditor, .spaceViewer:
      f.person = Person(PersonRef(id, space: space), name: "Ann")
      let role: SpaceRole = actor == .spaceOwner ? .owner : actor == .spaceEditor ? .editor : .viewer
      f.spaceRole = roleKnown ? role : nil
    case .partner:
      f.person = Person(PersonRef(id), name: "Ann", isOthers: true)
    case .sharedLink:
      f.isSharedLink = true
      f.person = Person(PersonRef(id), name: "Ann", isOthers: true)
    }
    return f
  }

  /// What the table and its sentence say for one case.
  static func expected(
    _ edit: FactEdit, _ actor: Actor, online: Bool, readOnly: Bool, tags: Bool, ratings: Bool, spaces: Bool
  ) -> EditAccess {
    guard table[edit]?[actor] == true, !readOnly, actor != .sharedLink else { return .hidden }
    if (edit == .addTag || edit == .removeTag) && !tags { return .hidden }
    if edit == .rating && !ratings { return .hidden }
    let isSpacePerson = [.spaceOwner, .spaceEditor, .spaceViewer].contains(actor)
    if (edit == .personName || edit == .personBirthday) && isSpacePerson && !spaces { return .hidden }
    if edit == .personPicture && !spaces { return .hidden }
    return online ? .allowed : .disabled(.offline)
  }

  @Test func everyActorAgainstEveryEditUnderEveryCondition() {
    var cases = 0
    let both = [true, false]
    for edit in FactEdit.allCases {
      for actor in Actor.allCases {
        for online in both {
          for readOnly in both {
            for tags in both {
              for ratings in both {
                for spaces in both {
                  let got = editAccess(edit, Self.facts(actor, online: online, readOnly: readOnly, tags: tags, ratings: ratings, spaces: spaces))
                  let want = Self.expected(edit, actor, online: online, readOnly: readOnly, tags: tags, ratings: ratings, spaces: spaces)
                  #expect(
                    got == want,
                    "\(edit) by \(actor), online \(online), read-only \(readOnly), tags \(tags), ratings \(ratings), spaces \(spaces)")
                  cases += 1
                }
              }
            }
          }
        }
      }
    }
    #expect(cases == FactEdit.allCases.count * Actor.allCases.count * 32)
  }

  /// A space whose role is not known yet: the server decides, so the edit is offered (Flutter resolves optimistically). Only for
  /// a space's people; nothing of the photo.
  @Test func anUnknownRoleLeavesItToTheServer() {
    for actor in [Actor.spaceOwner, .spaceEditor, .spaceViewer] {
      let f = Self.facts(actor, online: true, readOnly: false, tags: true, ratings: true, spaces: true, roleKnown: false)
      for edit in FactEdit.allCases {
        let want: EditAccess = edit == .personName || edit == .personBirthday || edit == .personPicture ? .allowed : .hidden
        #expect(editAccess(edit, f) == want, "\(edit) by \(actor)")
      }
    }
  }

  /// The people on one's own photo that the server resolved to a space are the space's; the strip leaves them alone.
  @Test func aSpacesPersonOnOnesOwnPhotoIsNotRenamedFromThePhoto() {
    var f = Self.facts(.owner, online: true, readOnly: false, tags: true, ratings: true, spaces: true)
    f.person = Person(PersonRef(RemoteId(high: 1, low: 2), space: Self.space), name: "")
    #expect(editAccess(.nameOnPhoto, f) == .hidden)
  }

  /// The person page needs somebody to be about.
  @Test func withoutAPersonNoPersonIsEdited() {
    var f = Self.facts(.owner, online: true, readOnly: false, tags: true, ratings: true, spaces: true)
    f.person = nil
    #expect(editAccess(.personName, f) == .hidden)
    #expect(editAccess(.nameOnPhoto, f) == .hidden)
    #expect(editAccess(.description, f) == .allowed)
  }
}
