import CoreAPI
import CoreGraphics
import CoreModel
import Foundation
import GalleryStrings
import UIDesign
import UIMotion

/// The photo without its edits, which crop, rotate and the colour preview work on.
public protocol EditorPictures: Sendable {
  /// At most `longest` pixels on its longest side, after its EXIF orientation.
  func original(_ id: RemoteId, longest: Int) async throws -> CGImage
  /// How near everything on it is, white nearest. The server makes it when first asked, which can take a few seconds.
  func depth(_ id: RemoteId) async throws -> CGImage
}

/// Frames of a video for the trim strip, from the untrimmed original.
public protocol VideoFrames: Sendable {
  /// One per time, in seconds of the original, `height` pixels high; a frame that cannot be read is nil.
  func frames(_ id: RemoteId, at times: [Double], height: Int) async throws -> [CGImage?]
}

/// What the editor asks of the rest. The app makes one.
@MainActor public struct EditorServices {
  public let server: any EditorServer
  /// Nil waits for nothing after a save, as a server without events would make it.
  public let readiness: (any EditReadiness)?
  public let pictures: any EditorPictures
  public let frames: (any VideoFrames)?
  public let strings: Strings
  public let toasts: Toasts
  public var user: () -> RemoteId? = { nil }
  public var support: () -> EditorSupport = { .none }
  /// The server makes depth maps (Spatial Scene). A photo with a portrait has its own without it.
  public var makesDepth: () -> Bool = { false }
  public var isOffline: () -> Bool = { false }
  /// Read-only mode: nothing can be changed.
  public var isReadOnly: () -> Bool = { false }
  public var feel: (Haptic) -> Void = { _ in }
  /// The guide lines as they were last chosen on this device.
  public var cropGuide: () -> CropGuideChoice = { CropGuideChoice() }
  public var keepCropGuide: (CropGuideChoice) -> Void = { _ in }
  /// How long a save waits for the server's edited files before it closes anyway (Flutter's 10 s).
  public var readyWait: Duration = .seconds(10)

  public init(
    server: any EditorServer, readiness: (any EditReadiness)?, pictures: any EditorPictures, frames: (any VideoFrames)?,
    strings: Strings, toasts: Toasts
  ) {
    self.server = server
    self.readiness = readiness
    self.pictures = pictures
    self.frames = frames
    self.strings = strings
    self.toasts = toasts
  }

  /// What the row says, before the server was asked.
  func facts(_ row: ViewerRow, serverSaysEditable: Bool? = nil) -> EditorFacts {
    let kind: EditorFacts.Kind = row.isMotion ? .motion : row.isAnimated ? .animated : row.isVideo ? .video : .image
    // A trimmed video plays its trimmed length: it was long enough to be trimmed.
    let seconds = row.durationMs.map { Double($0) / 1000 }.map { row.isEdited ? max($0, TrimRange.shortestVideo) : $0 }
    var f = EditorFacts(
      kind: kind, isOnServer: row.ref.remote != nil, isOwner: row.owner != nil && row.owner == user(),
      serverSaysEditable: serverSaysEditable, durationSeconds: seconds)
    f.isTrashed = row.isTrashed
    f.isLocked = row.visibility == .locked
    f.isOffline = isOffline()
    f.isReadOnly = isReadOnly()
    return f
  }
}
