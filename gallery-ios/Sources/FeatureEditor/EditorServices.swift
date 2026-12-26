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

/// A photo of this device that is edited here, on its own file.
public struct PhotoHere: Hashable, Sendable {
  public let key: DeviceKey
  public let name: String
  /// For a file that does not say so itself.
  public let taken: Date
  /// The server has it too, and cannot be reached.
  public let isOnServer: Bool
  public let isLive: Bool

  public init(key: DeviceKey, name: String, taken: Date, isOnServer: Bool = false, isLive: Bool = false) {
    self.key = key
    self.name = name
    self.taken = taken
    self.isOnServer = isOnServer
    self.isLive = isLive
  }

  /// Nil for a photo that is not on this device.
  public init?(_ row: ViewerRow) {
    guard let key = row.ref.device else { return nil }
    self.init(
      key: key, name: row.name, taken: Date(timeIntervalSince1970: Double(row.createdAt) / 1000), isOnServer: row.ref.remote != nil,
      isLive: row.isMotion)
  }

  /// `IMG_1234.HEIC` gives `IMG_1234_edited.jpg`, however often it is edited.
  public var editedName: String {
    let stem = (name as NSString).deletingPathExtension
    return (stem.isEmpty ? "photo" : stem.hasSuffix("_edited") ? stem : stem + "_edited") + ".jpg"
  }
}

/// The photo library, for what is edited on this device: a file is read, and another photo is added. None is changed.
public protocol DeviceEditing: Sendable {
  func file(_ key: DeviceKey) async throws -> Data
  /// Asks the user when it was never asked.
  func mayAdd() async -> Bool
  /// Throws `SaveError`.
  func add(_ jpeg: Data, name: String) async throws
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
  /// Nil edits nothing on this device.
  public var device: (any DeviceEditing)?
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
  /// The signature that was last drawn on this device, by whoever is signed in.
  public var signature: () -> Signature? = { nil }
  public var keepSignature: (Signature) -> Void = { _ in }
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
    f.isOnDevice = row.ref.device != nil && device != nil
    f.isEditedOnServer = row.isEdited
    return f
  }
}
