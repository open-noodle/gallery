import CoreAPI
import CoreGraphics
import CoreModel
import Foundation
import Observation

/// Pictures of faces while the app runs, for `FaceView`: the files, few, and the faces as drawn, so that a page opened again
/// draws them with its first frame. One per account; People and Search draw from the same one.
@MainActor @Observable public final class Faces {
  @ObservationIgnored let files: FaceFiles
  @ObservationIgnored private let pictures: any FacePictures
  @ObservationIgnored private var drawn: [String: CGImage] = [:]
  @ObservationIgnored private var drawnOrder: [String] = []
  @ObservationIgnored private var drawnBytes = 0
  private var chosen: [PersonRef: ChosenFace] = [:]
  static let mostDrawnBytes = 48 << 20

  public init(_ pictures: any FacePictures) {
    self.pictures = pictures
    files = FaceFiles(pictures)
  }

  /// `data` is their picture from now on, wherever it is drawn. The server cuts its own a moment after it was told, so its
  /// answer of `version`, and what older lists name, is drawn with this; a later version is asked for again.
  public func choose(_ ref: PersonRef, _ data: Data, version: String?) {
    chosen[ref] = ChosenFace(turn: (chosen[ref]?.turn ?? 0) + 1, data: data, version: version)
    pictures.keep(data, of: ref, version: version)
  }

  /// ISO dates of one form order as text.
  func chosen(_ ref: PersonRef, _ version: String?) -> ChosenFace? {
    guard let found = chosen[ref] else { return nil }
    if let version, let last = found.version, version > last { return nil }
    return found
  }

  /// One of their faces, for choosing it.
  public func face(_ face: RemoteId, of ref: PersonRef) async -> Data? { await pictures.picture(ofFace: face, of: ref) }

  func face(_ key: String) -> CGImage? { drawn[key] }

  func keep(_ key: String, _ image: CGImage) {
    guard drawn[key] == nil else { return }
    drawn[key] = image
    drawnOrder.append(key)
    drawnBytes += image.bytesPerRow * image.height
    while drawnBytes > Self.mostDrawnBytes, drawnOrder.count > 1, let old = drawn.removeValue(forKey: drawnOrder.removeFirst()) {
      drawnBytes -= old.bytesPerRow * old.height
    }
  }
}

struct ChosenFace {
  let turn: Int
  let data: Data
  let version: String?
}

/// The files of faces, as the server sent them. A page shows dozens.
actor FaceFiles {
  private let faces: any FacePictures
  private var kept: [String: Data] = [:]
  private var order: [String] = []
  static let most = 300

  init(_ faces: any FacePictures) { self.faces = faces }

  func data(_ ref: PersonRef, _ version: String?) async -> Data? {
    let key = "\(ref.space?.description ?? "")/\(ref.id)/\(version ?? "")"
    if let data = kept[key] { return data }
    guard let data = await faces.picture(of: ref, version: version) else { return nil }
    kept[key] = data
    order.append(key)
    if order.count > Self.most { kept[order.removeFirst()] = nil }
    return data
  }
}
