import CoreGraphics
import CoreModel

/// The photos of a page on screen with their looks. The last picture of each is kept: the page is drawn again for every small
/// change of one of them.
@MainActor final class LookedPhotos {
  private struct Key: Equatable {
    let image: ObjectIdentifier
    let view: Collage.View
    let look: CollageMaker.LookChoice
    let box: Collage.Box
    let scale: Double
  }
  private var made: [RemoteId: (key: Key, image: CGImage?)] = [:]
  /// How often one was worked out, for tests.
  private(set) var count = 0

  /// Nil for a photo without a look, which is drawn as it is.
  func part(_ drawing: CollageDrawing, _ maker: CollageMaker, at index: Int, _ image: CGImage?, pixels: Double) -> CGImage? {
    let id = maker.chosen[index], look = maker.look(of: id), view = maker.view(of: id)
    guard let image, look.look != nil else { return nil }
    let key = Key(image: ObjectIdentifier(image), view: view, look: look, box: drawing.frames[index].box, scale: drawing.scale * pixels)
    if let last = made[id], last.key == key { return last.image }
    count += 1
    let part = drawing.part(image, at: index, view, look, pixels: pixels)
    made[id] = (key, part)
    return part
  }
}
