#if canImport(UIKit)
import CoreAPI
import CoreGraphics
import CoreModel
import Foundation
import GalleryImages
import SwiftUI
import UIDesign

// Rows more than one feature draws, so that Search lists albums and faces as their own pages do: lifted
// out of Albums and People, never copied.

/// An album or a space as a row: its cover, its name and a line under it. The page it opens can grow out of the cover.
public struct AlbumRow: View {
  private let thumbs: Thumbs
  private let cover: RowKey?
  private let color: UInt32
  private let name: String
  private let line: String
  private let zoom: AnyHashable?
  private let space: Namespace.ID?
  private let identifier: String
  private let pinned: String?
  private let open: () -> Void
  @Environment(\.dynamicTypeSize) private var type

  /// `color` is the cover's, 0xRRGGBB. `zoom` is the id the opened page zooms from, in `space`. `pinned`, the words of a pin after
  /// the name, for an album that is pinned.
  public init(
    _ thumbs: Thumbs, cover: RowKey?, color: UInt32, name: String, line: String, zoom: AnyHashable? = nil,
    in space: Namespace.ID? = nil, identifier: String = "album", pinned: String? = nil, open: @escaping () -> Void
  ) {
    self.thumbs = thumbs
    self.cover = cover
    self.color = color
    self.name = name
    self.line = line
    self.zoom = zoom
    self.space = space
    self.identifier = identifier
    self.pinned = pinned
    self.open = open
  }

  public var body: some View {
    Button {
      if !Fingers.several { open() }
    } label: {
      HStack(spacing: 14) {
        let picture = PhotoCover(thumbs, cover, color: color)
          .frame(width: 56, height: 56)
          .clipShape(.rect(cornerRadius: Corner.medium, style: .continuous))
        if let zoom { picture.zoomSource(zoom, in: space, radius: Corner.medium) } else { picture }
        VStack(alignment: .leading, spacing: 2) {
          HStack(alignment: .firstTextBaseline, spacing: 5) {
            Text(name).font(.body.weight(.medium)).lineLimit(type.isAccessibilitySize ? 3 : 2)
            if let pinned {
              Image(systemName: "pin.fill").font(.footnote).foregroundStyle(.tint).accessibilityLabel(pinned)
                .accessibilityIdentifier("album-pin")
            }
          }
          Text(line).font(.footnote).foregroundStyle(.secondary).lineLimit(type.isAccessibilitySize ? 3 : 1)
        }
        Spacer(minLength: 0)
      }
      .contentShape(.rect)
    }
    .buttonStyle(.plain)
    .accessibilityElement(children: .combine)
    .accessibilityAddTraits(.isButton)
    .accessibilityIdentifier(identifier)
  }
}

// MARK: faces

/// A face in a circle; a plain symbol until its picture came, or where there is none. Its words are the cell's.
public struct FaceView: View {
  private let faces: Faces
  private let ref: PersonRef
  private let version: String?
  private let isPet: Bool
  private let side: CGFloat
  @State private var picture: CGImage?
  @Environment(\.displayScale) private var scale

  /// `version` changes when the face does: a person's `updatedAt`.
  public init(_ faces: Faces, ref: PersonRef, version: String?, isPet: Bool, side: CGFloat) {
    self.faces = faces
    self.ref = ref
    self.version = version
    self.isPet = isPet
    self.side = side
  }

  public init(_ faces: Faces, person: Person, side: CGFloat) {
    self.init(faces, ref: person.ref, version: person.updatedAt, isPet: person.isPet, side: side)
  }

  public var body: some View {
    let chosen = faces.chosen(ref, version)
    let key = key + (chosen.map { "#\($0.turn)" } ?? "")
    ZStack {
      Circle().fill(.quaternary)
      if let picture = faces.face(key) ?? picture {
        Image(decorative: picture, scale: 1).resizable().scaledToFill()
      } else {
        Image(systemName: isPet ? "pawprint.fill" : "person.fill").font(.system(size: side * 0.4)).foregroundStyle(.secondary)
      }
    }
    .frame(width: side, height: side)
    .clipShape(Circle())
    .accessibilityHidden(true)
    // A bigger circle asks again, for a sharper picture.
    .task(id: key) {
      guard faces.face(key) == nil else { return }
      let px = Int(side * scale)
      var file = chosen?.data
      if file == nil { file = await faces.files.data(ref, version) }
      guard let data = file else { return }
      let decoded = await Task.detached(priority: .userInitiated) { PictureFile(data).decode(long: px) }.value
      guard !Task.isCancelled, let decoded else { return }
      faces.keep(key, decoded)
      picture = decoded
    }
  }

  private var key: String { "\(ref.id)\(ref.space?.description ?? "")\(version ?? "")\(Int(side * scale))" }
}

/// A face with its name under it, and a count below where one is given: the Library's row of people and search's People
/// picker draw them alike.
public struct FaceCell<Face: View>: View {
  private let face: Face
  private let name: String
  private let side: CGFloat
  private let detail: String?

  public init(_ name: String, side: CGFloat, detail: String? = nil, @ViewBuilder face: () -> Face) {
    self.face = face()
    self.name = name
    self.side = side
    self.detail = detail
  }

  public var body: some View {
    VStack(spacing: 4) {
      face
      Text(name.isEmpty ? " " : name).font(.caption).lineLimit(1).frame(width: side + 8)
      if let detail { Text(detail).font(.caption2).foregroundStyle(.secondary).monospacedDigit().lineLimit(1) }
    }
  }
}
#endif
