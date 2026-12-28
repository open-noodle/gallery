import CoreAPI
import SwiftUI
import UIDesign
import UIMotion

/// A photo that fills the place it is given.
struct RecapPicture: View {
  let photo: RecapPhoto, size: MemoryPictures.Size, pictures: MemoryPictures
  @State private var image: CGImage?
  @Environment(\.displayScale) private var scale
  @Environment(\.motionPolicy) private var motion

  var body: some View {
    GeometryReader { box in
      Color(rgb: MemoryPictures.color(photo.photo))
        .overlay { if let image = image ?? pictures.peek(photo.photo, size) { Image(decorative: image, scale: 1).resizable().scaledToFill() } }
        .frame(width: box.size.width, height: box.size.height)
        .clipped()
        .task(id: photo) {
          let side = Int(max(box.size.width, box.size.height) * scale)
          guard let found = await pictures.get(photo.photo, size, side: side), !Task.isCancelled else { return }
          withAnimation(motion.fade()) { image = found }
        }
    }
    .accessibilityHidden(true)
  }
}

struct RecapFace: View {
  let person: RecapPerson, load: RecapPorts.Face
  @State private var image: CGImage?
  @Environment(\.displayScale) private var scale

  var body: some View {
    GeometryReader { box in
      Circle().fill(.white.opacity(0.15))
        .overlay {
          if let image { Image(decorative: image, scale: 1).resizable().scaledToFill() } else { Image(systemName: "person.fill").foregroundStyle(.white.opacity(0.6)) }
        }
        .clipShape(.circle)
        .task(id: person.id) { image = try? await load(person.id, Int(box.size.width * scale)) }
    }
    .aspectRatio(1, contentMode: .fit)
    .accessibilityHidden(true)
  }
}
