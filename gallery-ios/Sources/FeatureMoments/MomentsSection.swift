#if canImport(UIKit)
import CoreAPI
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign

/// The details' section of a video's moments, right under its people: a film chip per person with a face in it; the
/// chosen one's moments in time order, the surest best view starred; a tap pauses the video there. Inline rather than a sheet,
/// which would cover the video the moments seek.
public struct MomentsSection: View {
  let model: VideoMoments
  let video: RemoteId?
  @Environment(\.strings) private var strings
  @Environment(\.accent) private var accent
  @ScaledMetric(relativeTo: .body) private var face: CGFloat = 28
  @ScaledMetric(relativeTo: .body) private var tile: CGFloat = 72

  public init(_ model: VideoMoments, video: RemoteId?) {
    self.model = model
    self.video = video
  }

  public var body: some View {
    if let video, model.video == video, !model.people.isEmpty {
      Section {
        ScrollView(.horizontal, showsIndicators: false) {
          HStack(spacing: 8) { ForEach(model.people) { chip($0) } }.padding(.vertical, 2)
        }
        // All in sight, a swipe is the viewer's, as over the row of people.
        .scrollBounceBehavior(.basedOnSize, axes: .horizontal)
        if let open = model.open {
          moments(of: model.people.first { $0.id == open })
        }
      }
    }
  }

  private func chip(_ someone: VideoMoments.Someone) -> some View {
    let isOpen = model.open == someone.id
    let name = someone.name.isEmpty ? strings(S.unknown) : someone.name
    return Button {
      model.toggle(someone.id)
    } label: {
      HStack(spacing: 6) {
        Face(model: model, person: someone.id, side: face)
        Image(systemName: isOpen ? "film.fill" : "film").accessibilityHidden(true)
        Text(name).lineLimit(1)
      }
      .padding(.vertical, 2)
    }
    .button(.secondary)
    .tint(isOpen ? accent.color : .secondary)
    .accessibilityLabel(name)
    .accessibilityHint(strings(S.video_person_sightings_show))
    .accessibilityAddTraits(isOpen ? .isSelected : [])
  }

  @ViewBuilder private func moments(of someone: VideoMoments.Someone?) -> some View {
    switch model.row {
    case .loading:
      ProgressView().frame(maxWidth: .infinity)
    case .none:
      Text(strings(S.video_person_sightings_none)).foregroundStyle(.secondary)
    case let .moments(all, starred):
      VStack(alignment: .leading, spacing: 8) {
        HStack {
          Text(strings(S.video_face_sightings_count, ["count": .number(all.count)])).font(.footnote).foregroundStyle(.secondary)
          Spacer()
          Button(strings(S.close), systemImage: "xmark") { model.close() }
            .labelStyle(.iconOnly).buttonStyle(.borderless)
        }
        ScrollView(.horizontal, showsIndicators: false) {
          LazyHStack(alignment: .top, spacing: 8) {
            ForEach(all) { moment in Moment(model: model, moment: moment, starred: moment.id == starred, side: tile) }
          }
        }
        .scrollBounceBehavior(.basedOnSize, axes: .horizontal)
        .accessibilityLabel(someone?.name ?? "")
      }
    }
  }
}

/// A person's picture in their chip.
private struct Face: View {
  let model: VideoMoments
  let person: RemoteId
  let side: CGFloat
  @State private var picture: CGImage?

  var body: some View {
    ZStack {
      Circle().fill(.quaternary)
      if let picture { Image(decorative: picture, scale: 1).resizable().scaledToFill() }
    }
    .frame(width: side, height: side)
    .clipShape(Circle())
    .accessibilityHidden(true)
    .task(id: person) {
      let face = model.hooks.face
      let found = await face(person)
      if !Task.isCancelled { picture = found }
    }
  }
}

/// One moment: its crop, its time under it, a star on the surest best view.
private struct Moment: View {
  let model: VideoMoments
  let moment: VideoMoment
  let starred: Bool
  let side: CGFloat
  @State private var picture: CGImage?
  @Environment(\.strings) private var strings
  @Environment(\.displayScale) private var scale

  var body: some View {
    let time = MomentRules.time(moment.time)
    Button {
      model.tap(moment)
    } label: {
      VStack(spacing: 4) {
        ZStack(alignment: .topTrailing) {
          RoundedRectangle(cornerRadius: Corner.small, style: .continuous).fill(.quaternary)
          if let picture {
            Image(decorative: picture, scale: 1).resizable().scaledToFill()
              .frame(width: side, height: side).clipShape(.rect(cornerRadius: Corner.small, style: .continuous))
          }
          if starred {
            Image(systemName: "star.fill").font(.caption2).foregroundStyle(.yellow).padding(4)
              .background(.black.opacity(0.4), in: Circle()).padding(3)
          }
        }
        .frame(width: side, height: side)
        Text(time).font(.caption.monospacedDigit()).foregroundStyle(.secondary)
      }
      .accessibilityHidden(true)
    }
    .buttonStyle(.plain)
    .accessibilityElement(children: .ignore)
    .accessibilityLabel(strings(S.video_face_sightings_show_at, ["time": .text(time)]))
    .accessibilityAddTraits(.isButton)
    .task(id: moment.id) {
      let found = await model.crop(moment, side: Int(side * scale * 2))
      if !Task.isCancelled { picture = found }
    }
  }
}
#endif
