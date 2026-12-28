import Foundation
import Testing
@testable import CoreModel

/// Who may use which tool of the editor, every actor against every kind of photo on every kind of server. The
/// expectations are the table below, written from the server's gates and never from `editorTools`:
///
/// - `AssetService.editAsset` and `GalleryAssetService.setAdjust` / `setTrim` refuse what is not theirs (Live Photos and motion
///   photos, panoramas, GIFs, SVGs; videos for crop and adjust; images and videos under 2 s for trim);
/// - `Permission.AssetEditCreate` is the owner (`checkOwnerAccess`) or, on Gallery, a space's Owner or Editor over a member's
///   photo (`access-grants.ts` `spaceAssetEdit`); a space viewer, a partner and anyone else are refused;
/// - a server offers only what it has (`EditorSupport`), and the viewer offers nothing in trash or the locked folder.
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

  enum Server: String, CaseIterable { case stockOld, stock, gallery58, gallery510 }

  static let support: [Server: EditorSupport] = [
    .stockOld: EditorSupport(version: (2, 5, 9, nil), declaredSyncTypes: nil),
    .stock: EditorSupport(version: (3, 4, 2, nil), declaredSyncTypes: nil),
    .gallery58: EditorSupport(version: (5, 8, 0, nil), declaredSyncTypes: ["SharedSpacesV1", "AssetEditsV1"]),
    .gallery510: EditorSupport(version: (5, 10, 0, nil), declaredSyncTypes: ["SharedSpacesV1", "AssetEditsV1"]),
  ]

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

  /// T transform, A adjust, R trim, - none. On Gallery 5.10 (all three exist).
  static let onGallery: [Kind: [Actor: String]] = {
    func row(_ marks: String) -> [Actor: String] { Dictionary(uniqueKeysWithValues: zip(Actor.allCases, marks.split(separator: " ").map(String.init))) }
    //                          owner sOwner sEditor sViewer partner stranger
    return [
      .image: row("TA TA TA - - -"),
      .video: row("R R R - - -"),
      .shortVideo: row("- - - - - -"),
      .motion: row("- - - - - -"),
      .animated: row("- - - - - -"),
      .panorama: row("- - - - - -"),
    ]
  }()

  /// What each server offers its owner, image then video.
  static let byServer: [Server: (image: String, video: String)] = [
    .stockOld: ("-", "-"), .stock: ("T", "-"), .gallery58: ("T", "-"), .gallery510: ("TA", "R"),
  ]

  static func marks(_ tools: [EditorTool: ToolState]) -> String {
    let s = (tools[.transform] != .hidden ? "T" : "") + (tools[.adjust] != .hidden ? "A" : "") + (tools[.trim] != .hidden ? "R" : "")
    return s.isEmpty ? "-" : s
  }

  @Test func everyActorEveryKindOnGallery() throws {
    let support = try #require(Self.support[.gallery510])
    for kind in Kind.allCases {
      for actor in Actor.allCases {
        let want = try #require(Self.onGallery[kind]?[actor])
        #expect(Self.marks(editorTools(Self.facts(actor, kind), support)) == want, "\(actor) \(kind)")
      }
    }
  }

  /// These wait for the server's own answer, and Markup needs none for a photo of this device.
  @Test func whatTheServerMustSayFirstIsNotOfferedYet() throws {
    let tools = editorTools(Self.facts(.owner, .image), try #require(Self.support[.gallery510]))
    #expect(tools[.looks] == .hidden && tools[.portrait] == .hidden && tools[.markup] == .hidden)
    var here = Self.facts(.owner, .image)
    (here.isOnServer, here.isOnDevice) = (false, true)
    #expect(editorTools(here, .none)[.markup] == .available)
  }

  @Test func everyServerOffersWhatItHas() throws {
    for server in Server.allCases {
      let support = try #require(Self.support[server]), want = try #require(Self.byServer[server])
      #expect(Self.marks(editorTools(Self.facts(.owner, .image), support)) == want.image, "\(server)")
      #expect(Self.marks(editorTools(Self.facts(.owner, .video), support)) == want.video, "\(server)")
      // Without the server's answer only the owner edits, and a space's people only where it answers.
      #expect(Self.marks(editorTools(Self.facts(.stranger, .image), support)) == "-")
    }
  }

  /// Offline shows what would be offered, disabled; read-only, trash, the locked folder and a photo only on this device offer
  /// nothing.
  @Test func statesNeverWidenWhatIsOffered() throws {
    let support = try #require(Self.support[.gallery510])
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
    func s(_ v: (Int, Int, Int, Int?), _ types: Set<String>? = nil) -> EditorSupport {
      EditorSupport(version: (v.0, v.1, v.2, v.3), declaredSyncTypes: types)
    }
    #expect(s((2, 5, 9, nil)) == .none)
    #expect(s((2, 6, 0, nil)) == EditorSupport(edits: true))
    #expect(s((5, 7, 1, nil)) == EditorSupport(edits: true))
    #expect(s((5, 8, 0, nil)) == EditorSupport(edits: true, asksWhoMayEdit: true))
    #expect(s((5, 9, 0, 0)) == EditorSupport(edits: true, trim: true, asksWhoMayEdit: true))
    #expect(s((5, 9, 0, 1)) == EditorSupport(edits: true, trim: true, adjust: true, asksWhoMayEdit: true))
    #expect(s((5, 9, 0, nil)).adjust && s((5, 11, 1, nil)).trim)
    #expect(!s((5, 11, 1, nil), ["SharedSpacesV1"]).edits, "a server that declares its types and not edits has none")
    #expect(!s((5, 0, 0, nil)).asksWhoMayEdit && !s((4, 9, 0, nil)).trim, "stock Immich is below 5")
  }
}
