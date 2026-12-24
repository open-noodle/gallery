/// The editor's tools.
public enum EditorTool: String, CaseIterable, Hashable, Sendable {
  /// One-tap looks and Auto: Gallery's, and offered once the server's answer has shown that it knows their values.
  case looks
  /// Crop, rotate and mirror: Immich's edits.
  case transform
  /// The colour sliders and invert: Gallery's.
  case adjust
  /// Blur and light by depth: Gallery's, and offered once the server's answer has shown that it knows them.
  case portrait
  /// Gallery's.
  case trim
}

/// What a server can edit. Absent means hidden, never an error (CLAUDE.md, rule 6).
public struct EditorSupport: Hashable, Sendable {
  /// `PUT /assets/{id}/edits`: Immich from 2.6.0, as Flutter asks (`syncAssetEditsV1`), and every Gallery.
  public var edits: Bool
  /// `PUT /assets/{id}/trim`: Gallery from 5.9.0-rc.0. Before that a trim was an edit action this app does not send.
  public var trim: Bool
  /// `PUT /assets/{id}/adjust`: Gallery from 5.9.0-rc.1.
  public var adjust: Bool
  /// `canEdit` on a photo and `POST /assets/editable`: Gallery from 5.8.0. Without them only the owner edits.
  public var asksWhoMayEdit: Bool

  public init(edits: Bool = false, trim: Bool = false, adjust: Bool = false, asksWhoMayEdit: Bool = false) {
    self.edits = edits
    self.trim = trim
    self.adjust = adjust
    self.asksWhoMayEdit = asksWhoMayEdit
  }

  public static let none = EditorSupport()

  /// `prerelease` is a release candidate's number, which comes before its release. Declared sync types decide whether the
  /// server keeps Immich's edits where it declares them.
  public init(version: (major: Int, minor: Int, patch: Int, prerelease: Int?), declaredSyncTypes: Set<String>?) {
    func atLeast(_ major: Int, _ minor: Int, _ patch: Int, rc: Int? = nil) -> Bool {
      let have = (version.major, version.minor, version.patch, version.prerelease ?? .max)
      return have >= (major, minor, patch, rc ?? .max)
    }
    // Fork servers count from 5; stock Immich is below (ServerFacts.capabilities).
    let gallery = (version.major, version.minor, version.patch, version.prerelease ?? .max) > (5, 0, 0, .max)
    let edits = declaredSyncTypes.map { $0.contains("AssetEditsV1") } ?? atLeast(2, 6, 0)
    self.init(
      edits: edits, trim: gallery && atLeast(5, 9, 0, rc: 0), adjust: gallery && atLeast(5, 9, 0, rc: 1),
      asksWhoMayEdit: gallery && atLeast(5, 8, 0))
  }
}

/// What is known of one photo when the editor is offered or opened.
public struct EditorFacts: Hashable, Sendable {
  public enum Kind: Hashable, Sendable {
    case image, video
    /// A Live Photo or motion photo; the server refuses to edit either part.
    case motion
    /// A GIF and the like.
    case animated
    /// Panoramas (equirectangular, `.insp`) and SVGs, which the server refuses.
    case unsupported
  }

  public var kind: Kind
  public var isOnServer: Bool
  public var isOwner: Bool
  /// The server's own answer (`canEdit`, `POST /assets/editable`) where it gives one; it covers space editors (#734).
  public var serverSaysEditable: Bool?
  /// Of the untrimmed video.
  public var durationSeconds: Double?
  public var isTrashed = false
  public var isLocked = false
  public var isOffline = false
  public var isReadOnly = false

  public init(kind: Kind, isOnServer: Bool = true, isOwner: Bool, serverSaysEditable: Bool? = nil, durationSeconds: Double? = nil) {
    self.kind = kind
    self.isOnServer = isOnServer
    self.isOwner = isOwner
    self.serverSaysEditable = serverSaysEditable
    self.durationSeconds = durationSeconds
  }

  /// Who may edit follows the server: the owner, and a space's owners and editors where it says so. Without its answer,
  /// only the owner (stock Immich, older Gallery).
  public var mayEdit: Bool { serverSaysEditable ?? isOwner }
}

public enum ToolState: Hashable, Sendable {
  case hidden
  /// Shown, disabled, and says it needs the server.
  case offline
  case available
}

/// Which tool a photo offers. Trash and the locked folder offer none, as the viewer's bars (appendix B).
public func editorTools(_ facts: EditorFacts, _ support: EditorSupport) -> [EditorTool: ToolState] {
  var tools: [EditorTool: ToolState] = [:]
  for tool in EditorTool.allCases {
    tools[tool] = .hidden
    guard facts.isOnServer, !facts.isReadOnly, !facts.isTrashed, !facts.isLocked, facts.mayEdit else { continue }
    let offered = switch tool {
    case .looks, .portrait: false
    case .transform: facts.kind == .image && support.edits
    case .adjust: facts.kind == .image && support.adjust
    case .trim: facts.kind == .video && support.trim && TrimRange.canTrim(durationSeconds: facts.durationSeconds ?? 0)
    }
    if offered { tools[tool] = facts.isOffline ? .offline : .available }
  }
  return tools
}

extension Dictionary where Key == EditorTool, Value == ToolState {
  /// Whether Edit is offered at all.
  public var offersAny: Bool { values.contains { $0 != .hidden } }
}
