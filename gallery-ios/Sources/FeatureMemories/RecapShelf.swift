import CoreAPI
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign
import UIMotion

/// Which recap is open.
struct OpenRecap: Identifiable, Hashable {
  let year: Int?
  var id: Int { year ?? 0 }
}

#if canImport(UIKit)
/// All time, and then every year, the newest first. Nothing where the server has no recaps.
struct RecapShelf: View {
  let list: RecapList, words: RecapWords, pictures: MemoryPictures, open: (Int?) -> Void

  var body: some View {
    if !list.years.isEmpty {
      VStack(alignment: .leading, spacing: 0) {
        ShelfTitle(words.strings(S.recaps))
        ScrollView(.horizontal) {
          LazyHStack(spacing: MemoryShape.cardGap) {
            RecapCard(title: words.title(nil), text: words.photos(list.allTimeCount), width: 210) { open(nil) } picture: {
              HStack(spacing: 0) {
                ForEach(list.years.compactMap(\.cover).prefix(4), id: \.self) { RecapPicture(photo: $0, size: .card, pictures: pictures) }
              }
            }
            .accessibilityIdentifier("recap-all-time")
            ForEach(list.years) { year in
              RecapCard(title: "\(year.year)", text: words.number(year.count), width: 126) { open(year.year) } picture: {
                if let cover = year.cover { RecapPicture(photo: cover, size: .card, pictures: pictures) }
              }
              .accessibilityLabel("\(year.year), \(words.photos(year.count))")
              .accessibilityIdentifier("recap-\(year.year)")
            }
          }
          .padding(.horizontal, 16)
        }
        .scrollIndicators(.hidden)
        .frame(height: 176)
      }
      .padding(.bottom, 8)
      .accessibilityElement(children: .contain)
      .accessibilityIdentifier("recap-shelf")
    }
  }
}

private struct RecapCard<Picture: View>: View {
  let title: String, text: String, width: Double, open: () -> Void
  @ViewBuilder let picture: Picture

  var body: some View {
    Button(action: open) {
      Color(white: 0.2)
        .overlay { picture }
        .overlay { LinearGradient(colors: [.clear, .black.opacity(0.7)], startPoint: UnitPoint(x: 0.5, y: 0.4), endPoint: .bottom) }
        .overlay(alignment: .bottomLeading) {
          VStack(alignment: .leading, spacing: 1) {
            Text(title).font(.title3.weight(.bold))
            Text(text).font(.footnote.weight(.medium))
          }
          .lineLimit(1)
          .minimumScaleFactor(0.7)
          .dynamicTypeSize(...DynamicTypeSize.accessibility1)
          .foregroundStyle(.white)
          .padding(12)
        }
        .frame(width: width, height: 176)
        .clipShape(.rect(cornerRadius: MemoryShape.cardCorner, style: .continuous))
        .contentShape(.rect(cornerRadius: MemoryShape.cardCorner, style: .continuous))
    }
    .buttonStyle(.plain)
    .accessibilityElement(children: .combine)
    .accessibilityAddTraits(.isButton)
  }
}
#endif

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
