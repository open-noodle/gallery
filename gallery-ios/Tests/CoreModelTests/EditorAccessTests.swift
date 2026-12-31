import Testing
@testable import CoreModel

/// What each release's editor has, and that no state of a photo widens what is offered. Who may use which tool is the cases of
/// `gallery-android/fixtures/native_actions` (`NativeActionFixtureTests`).
struct EditorAccessTests {
  enum Actor: String, CaseIterable {
    case owner
    /// Gallery answers `canEdit: true` for a space's owners and editors over a member's photo.
    case spaceOwner, spaceEditor
    /// Gallery answers `canEdit: false`.
    case spaceViewer, partner
    /// Stock Immich says nothing; not the owner.
    case stranger
  }

  enum Kind: String, CaseIterable { case image, video, shortVideo, motion, animated, panorama }

  static func facts(_ actor: Actor, _ kind: Kind) -> EditorFacts {
    let k: EditorFacts.Kind = switch kind {
    case .image: .image
    case .video, .shortVideo: .video
    case .motion: .motion
    case .animated: .animated
    case .panorama: .unsupported
    }
    let said: Bool? = switch actor {
    case .owner, .spaceOwner, .spaceEditor: true
    case .spaceViewer, .partner: false
    case .stranger: nil
    }
    return EditorFacts(
      kind: k, isOwner: actor == .owner, serverSaysEditable: actor == .owner ? nil : said,
      durationSeconds: kind == .video ? 12 : kind == .shortVideo ? 1.5 : nil)
  }

  /// Offline shows what would be offered, disabled; read-only, trash, the locked folder and a photo only on this device offer
  /// nothing.
  @Test func statesNeverWidenWhatIsOffered() {
    let support = EditorSupport(edits: true, trim: true, adjust: true, asksWhoMayEdit: true)
    for kind in Kind.allCases {
      for actor in Actor.allCases {
        let base = editorTools(Self.facts(actor, kind), support)
        var f = Self.facts(actor, kind)
        f.isOffline = true
        let offline = editorTools(f, support)
        for tool in EditorTool.allCases { #expect(offline[tool] == (base[tool] == .available ? .offline : .hidden)) }
        for state in ["readOnly", "trashed", "locked", "deviceOnly"] {
          var g = Self.facts(actor, kind)
          switch state {
          case "readOnly": g.isReadOnly = true
          case "trashed": g.isTrashed = true
          case "locked": g.isLocked = true
          default: g.isOnServer = false
          }
          #expect(!editorTools(g, support).offersAny, "\(actor) \(kind) \(state)")
        }
      }
    }
  }

  /// Each Gallery release added one part; the server's version and declared types decide (rule 6: absent means hidden).
  @Test func versionsDecideTheParts() {
    func s(_ v: (Int, Int, Int, Int?), _ types: Set<String>? = nil, _ kind: ServerKind = .gallery) -> EditorSupport {
      EditorSupport(kind, version: (v.0, v.1, v.2, v.3), declaredSyncTypes: types)
    }
    #expect(s((2, 5, 9, nil)) == .none)
    #expect(s((2, 6, 0, nil)) == EditorSupport(edits: true))
    #expect(s((5, 7, 1, nil)) == EditorSupport(edits: true))
    #expect(s((5, 8, 0, nil)) == EditorSupport(edits: true, asksWhoMayEdit: true))
    #expect(s((5, 9, 0, 0)) == EditorSupport(edits: true, trim: true, asksWhoMayEdit: true))
    #expect(s((5, 9, 0, 1)) == EditorSupport(edits: true, trim: true, adjust: true, asksWhoMayEdit: true))
    #expect(s((5, 9, 0, nil)).adjust && s((5, 11, 1, nil)).trim)
    #expect(!s((5, 11, 1, nil), ["SharedSpacesV1"]).edits, "a server that declares its types and not edits has none")
    #expect(s((6, 0, 0, nil), nil, .stock) == EditorSupport(edits: true), "Immich has Immich's tools, whatever its number")
  }
}
