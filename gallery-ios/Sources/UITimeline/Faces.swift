import CoreAPI
import CoreGraphics
import CoreModel
import Foundation

/// Pictures of faces while the app runs, for `FaceView`: the files, few, and the faces as drawn, so that a page opened again
/// draws them with its first frame. One per account; People and Search draw from the same one.
@MainActor public final class Faces {
  let files: FaceFiles
  private var drawn: [String: CGImage] = [:]
  private var drawnOrder: [String] = []
  private var drawnBytes = 0
  static let mostDrawnBytes = 48 << 20

  public init(_ pictures: any FacePictures) { files = FaceFiles(pictures) }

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
