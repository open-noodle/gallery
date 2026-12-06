#if canImport(UIKit)
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign
import UIMotion

/// A card that follows the finger 1:1 and tilts, shows its stamp up to the threshold, and is thrown or springs back
/// (`cleanup_deck.dart`). Used by single photos and by series; `decide` says whether the throw is taken.
struct DeckCard<Content: View>: View {
  let id: String
  let stamp: (DeckThrow) -> String?
  /// False rubber-bands the card back.
  let decide: (DeckThrow) -> Bool
  /// Where it comes back from after an undo.
  var returning: DeckThrow?
  var allowsUp = true
  @ViewBuilder let content: () -> Content
  @State private var drag = CGSize.zero
  @State private var gone: DeckThrow?
  @State private var crossed: DeckThrow?
  @State private var size = CGSize(width: 1, height: 1)
  @Environment(\.motionPolicy) private var policy
  @Environment(\.layoutDirection) private var direction

  private var rtl: Bool { direction == .rightToLeft }

  var body: some View {
    let shown = DeckRules.stamp(drag, card: size, rightToLeft: rtl)
    content()
      .overlay(alignment: .top) {
        if let (way, amount) = shown, let words = stamp(way), amount > 0.05 {
          Text(words.uppercased())
            .font(.title2.weight(.heavy))
            .foregroundStyle(color(way))
            .padding(.horizontal, 12).padding(.vertical, 6)
            .overlay(RoundedRectangle(cornerRadius: Corner.small).strokeBorder(color(way), lineWidth: 3))
            .rotationEffect(.degrees(way == .forward ? -12 : way == .back ? 12 : 0))
            .opacity(amount)
            .padding(.top, 40)
            .accessibilityHidden(true)
        }
      }
      .onGeometryChange(for: CGSize.self) { $0.size } action: { size = $0 }
      .offset(offset)
      .rotationEffect(.radians(policy.reduced ? 0 : DeckRules.tilt * Double(drag.width / max(size.width, 1))))
      .opacity(gone != nil && policy.reduced ? 0 : 1)
      .gesture(dragging)
      .onAppear { arrive() }
  }

  private var offset: CGSize {
    guard let gone else { return drag }
    return far(gone)
  }

  /// About 1.3 times the long side, so it is off every screen.
  private func far(_ way: DeckThrow) -> CGSize {
    let reach = max(size.width, size.height) * 1.3
    switch way {
    case .forward: return CGSize(width: rtl ? -reach : reach, height: drag.height)
    case .back: return CGSize(width: rtl ? reach : -reach, height: drag.height)
    case .up: return CGSize(width: drag.width, height: -reach)
    }
  }

  private func color(_ way: DeckThrow) -> Color {
    switch way {
    case .forward: .green
    case .back: .red
    case .up: .pink
    }
  }

  private var dragging: some Gesture {
    DragGesture(minimumDistance: 8)
      .onChanged { value in
        guard gone == nil else { return }
        var t = value.translation
        // Down never decides, and up only follows partly where it means nothing.
        if t.height > 0 { t.height *= 0.3 }
        if !allowsUp, t.height < 0 { t.height *= 0.3 }
        drag = t
        let over = DeckRules.decide(t, velocity: .zero, card: size, rightToLeft: rtl)
        if over != crossed {
          if over != nil { Haptics.shared.play(.threshold) }
          crossed = over
        }
      }
      .onEnded { value in
        crossed = nil
        var way = DeckRules.decide(drag, velocity: value.velocity, card: size, rightToLeft: rtl)
        if way == .up, !allowsUp { way = nil }
        if let way { throwCard(way) } else { springBack() }
      }
  }

  func throwCard(_ way: DeckThrow) {
    guard decide(way) else {
      Haptics.shared.play(.reject)
      springBack()
      return
    }
    withAnimation(policy.reduced ? policy.fade() : Motion.flight.animation) { gone = way }
  }

  private func springBack() {
    withAnimation(policy.move(Motion.bouncy)) { drag = .zero }
  }

  /// Undo: the card flies back in from where it went.
  private func arrive() {
    guard let returning, !policy.reduced else { return }
    gone = returning
    withAnimation(Motion.gentle.animation) {
      gone = nil
      drag = .zero
    }
  }
}

/// The deck of single photos: the top card, the next one behind it, and the buttons under them (39.2).
struct PhotoDeck: View {
  let model: SessionModel
  let details: (CleanupAsset) -> Void
  @Environment(\.strings) private var tr
  @Environment(\.motionPolicy) private var policy

  var body: some View {
    VStack(spacing: 12) {
      ZStack {
        if let behind = model.behind {
          PhotoCard(model: model, asset: behind, details: details)
            .scaleEffect(0.94).opacity(0.6).allowsHitTesting(false).accessibilityHidden(true)
        }
        if let top = model.top {
          DeckCard(
            id: top.id, stamp: { stamp($0) },
            decide: { way in
              let mark = DeckRules.mark(way)
              Task { @MainActor in
                // The card leaves first; the mark follows when it is off.
                try? await Task.sleep(for: .seconds(policy.reduced ? Motion.quick : Motion.base))
                model.mark(top.id, mark)
              }
              if mark == .favorite { Haptics.shared.play(.toggle) }
              return true
            },
            returning: model.returning?.id == top.id ? model.returning?.from : nil
          ) {
            PhotoCard(model: model, asset: top, details: details)
          }
          .id(top.id)
          .accessibilityElement(children: .combine)
          .accessibilityLabel(label(top))
          .accessibilityActions {
            ForEach(CleanupMark.allCases, id: \.self) { mark in
              Button(mark.name(tr)) { model.mark(top.id, mark) }
            }
            Button(tr(S.details)) { details(top) }
          }
        } else if model.state.loadingMore {
          Skeleton()
        }
      }
      .frame(maxWidth: .infinity, maxHeight: .infinity)
      DeckButtons(model: model, current: model.top, details: details)
    }
    .padding(.horizontal, 16)
    .padding(.bottom, 8)
  }

  private func stamp(_ way: DeckThrow) -> String? {
    switch way {
    case .forward: tr(S.keep)
    case .back: tr(S.trash)
    case .up: "♥"
    }
  }

  private func label(_ asset: CleanupAsset) -> String {
    let taken = model.words.taken(asset)
    return [tr(S.cleanup_photo_position, ["index": .number(model.state.decided + 1), "total": .number(model.state.total)]),
            taken.date, asset.city ?? ""].filter { !$0.isEmpty }.joined(separator: ", ")
  }
}

/// Undo, Trash, Favorite, Keep, Open in library. A button throws the card the way its swipe would.
struct DeckButtons: View {
  let model: SessionModel
  let current: CleanupAsset?
  let details: (CleanupAsset) -> Void
  @Environment(\.strings) private var tr

  var body: some View {
    HStack(spacing: 8) {
      round("arrow.uturn.backward", tr(S.undo), .secondary) { model.undo() }.disabled(!model.canUndo)
      round("xmark", tr(S.trash), .red) { if let current { model.mark(current.id, .trash) } }
      round("heart.fill", tr(S.favorite), .pink) { if let current { model.mark(current.id, .favorite) } }
      round("checkmark", tr(S.keep), .green) { if let current { model.mark(current.id, .keep) } }
      if model.feature.hooks.openInLibrary != nil {
        round("arrow.up.left.and.arrow.down.right", tr(S.cleanup_open_in_library), .secondary) {
          if let current { model.feature.hooks.openInLibrary?(current) }
        }
      }
    }
    .disabled(current == nil)
    .frame(maxWidth: .infinity)
    .dynamicTypeSize(...DynamicTypeSize.accessibility2)
  }

  private func round(_ symbol: String, _ title: String, _ tint: Color, action: @escaping () -> Void) -> some View {
    Button(action: action) {
      // Five must fit the narrowest phone: the row never makes the page wider than the screen.
      Image(systemName: symbol).font(.title3.weight(.semibold)).frame(maxWidth: 52, minHeight: 44)
    }
    .photoButton(tint: tint)
    .accessibilityLabel(title)
  }
}

/// One photo on its card: the picture, the queue's signal, and the info strip.
struct PhotoCard: View {
  let model: SessionModel
  let asset: CleanupAsset
  let details: (CleanupAsset) -> Void
  @Environment(\.strings) private var tr

  private var isScreenshot: Bool { model.target.queue == .screenshots }

  var body: some View {
    ZStack(alignment: .bottom) {
      Color.black
      // The picture fills what the card is given and never sizes it: a filled photo is wider than the screen.
      Color.clear.overlay {
        CleanupPicture(asset: asset, pictures: model.pictures, fit: isScreenshot)
          .aspectRatio(isScreenshot ? shape : nil, contentMode: .fit)
      }
      .clipped()
      // Over the photo, under the words at the bottom.
      if asset.isVideo, let load = model.feature.ports.video {
        CardVideo(asset: asset, load: load).id(asset.id)
      }
      VStack(alignment: .leading, spacing: 6) {
        signal
        InfoStrip(model: model, asset: asset) { details(asset) }
      }
      .padding(12)
      .frame(maxWidth: .infinity, alignment: .leading)
      .background(LinearGradient(colors: [.clear, .black.opacity(0.65)], startPoint: .top, endPoint: .bottom))
      if asset.isVideo, let duration = asset.duration {
        Label(model.words.duration(duration), systemImage: "play.fill")
          .font(.caption.bold()).foregroundStyle(.white).padding(8).background(.black.opacity(0.5), in: .capsule)
          .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topTrailing).padding(12)
      }
    }
    .clipShape(.rect(cornerRadius: Corner.large))
    .contentShape(.rect)
    .onTapGesture { details(asset) }
  }

  /// A phone screen when the shape is unknown.
  private var shape: CGFloat {
    guard let w = asset.width, let h = asset.height, w > 0, h > 0 else { return 9 / 19.5 }
    return CGFloat(w) / CGFloat(h)
  }

  @ViewBuilder private var signal: some View {
    switch model.target.queue {
    case .blurry:
      HStack(spacing: 8) {
        if let reason = model.words.reason(asset.reason) {
          Text(reason).font(.caption.bold()).padding(.horizontal, 8).padding(.vertical, 3).background(.orange, in: .capsule)
        }
        if let sharpness = asset.sharpness {
          ProgressView(value: min(max(sharpness, 0), 110), total: 110).frame(maxWidth: 120).tint(.white)
            .accessibilityLabel(tr(S.cleanup_sharpness)).accessibilityValue(Int(sharpness).text(tr))
        }
      }
      .foregroundStyle(.white)
    case .spaceHogs:
      Text(model.words.size(asset.bytes)).font(.largeTitle.weight(.bold)).foregroundStyle(.white)
    default: EmptyView()
    }
  }
}

/// The date line, city and time, and the chips: size, "In an album", details.
struct InfoStrip: View {
  let model: SessionModel
  let asset: CleanupAsset
  let details: () -> Void
  @Environment(\.strings) private var tr

  var body: some View {
    let taken = model.words.taken(asset)
    VStack(alignment: .leading, spacing: 4) {
      Text(headline(taken.date)).font(.headline).foregroundStyle(.white)
      Text([asset.city, taken.time, shapeText].compactMap { $0 }.joined(separator: " · "))
        .font(.subheadline).foregroundStyle(.white.opacity(0.85))
      ViewThatFits(in: .horizontal) {
        HStack(spacing: 6) { chips }
        VStack(alignment: .leading, spacing: 6) { chips }
      }
    }
  }

  private func headline(_ date: String) -> String {
    guard model.isRewind, let year = CleanupWords.day(asset)?.year else { return date }
    return model.words.yearLine(year, today: model.today)
  }

  private var shapeText: String? {
    guard model.target.queue == .screenshots, let w = asset.width, let h = asset.height else { return nil }
    return "\(w)×\(h)"
  }

  @ViewBuilder private var chips: some View {
    if asset.bytes > 0 { chip(model.words.size(asset.bytes)) }
    if asset.inAlbum { chip(tr(S.cleanup_chip_in_album)) }
    Button(action: details) { Label(tr(S.details), systemImage: "info.circle").font(.caption.bold()) }
      .button(.secondary, small: true)
      .accessibilityIdentifier("cleanup-details")
  }

  private func chip(_ text: String) -> some View {
    Text(text).font(.caption.bold()).foregroundStyle(.white).padding(.horizontal, 8).padding(.vertical, 3)
      .background(.white.opacity(0.2), in: .capsule)
  }
}

/// Button mode: the photo edge to edge, sideways moves between photos without marking, a bar of large labelled buttons.
struct ButtonDeck: View {
  let model: SessionModel
  let details: (CleanupAsset) -> Void
  @Environment(\.strings) private var tr

  var body: some View {
    ZStack(alignment: .bottom) {
      if let shown = model.shown {
        PhotoCard(model: model, asset: shown, details: details)
          .overlay { MarkLayer(mark: model.state.marks[shown.id]) }
          .gesture(DragGesture(minimumDistance: 20).onEnded { drag in
            guard abs(drag.translation.width) > abs(drag.translation.height) else { return }
            model.move(drag.translation.width < 0 ? 1 : -1)
          })
          .accessibilityAction(named: tr(S.next)) { model.move(1) }
          .accessibilityAction(named: tr(S.previous)) { model.move(-1) }
      }
      HStack(spacing: 10) {
        bar("xmark", tr(S.trash), .red) { model.markShown(.trash) }
        bar("heart.fill", tr(S.favorite), .pink) { model.markShown(.favorite) }
        bar("checkmark", tr(S.keep), .green) { model.markShown(.keep) }
        bar("arrow.uturn.backward", tr(S.undo), .secondary) { model.undo() }.disabled(!model.canUndo)
      }
      .padding(10)
      .glassEffect(.regular, in: .capsule)
      .padding(.bottom, 16)
    }
    .padding(.horizontal, 12)
  }

  private func bar(_ symbol: String, _ title: String, _ tint: Color, action: @escaping () -> Void) -> some View {
    Button(action: action) {
      VStack(spacing: 2) {
        Image(systemName: symbol).font(.title3.weight(.semibold))
        Text(title).font(.caption2).lineLimit(1)
      }
      .frame(minWidth: 56, minHeight: 44)
    }
    .tint(tint)
    .dynamicTypeSize(...DynamicTypeSize.accessibility1)
  }
}

/// The first session's lesson: right keeps, left trashes, up favorites; nothing is deleted before Done.
struct Lesson: View {
  let rows: [(String, String)]
  let line: String
  let close: () -> Void
  @Environment(\.strings) private var tr

  var body: some View {
    VStack(alignment: .leading, spacing: 14) {
      ForEach(rows, id: \.0) { row in
        HStack {
          Text(row.0).font(.title2).frame(width: 44).accessibilityHidden(true)
          Text(row.1).font(.headline)
        }
      }
      Text(line).font(.subheadline)
      Button(tr(S.cleanup_overlay_got_it), action: close).button(.main)
        .accessibilityIdentifier("cleanup-lesson-close")
    }
    .padding(24)
    .glassEffect(.regular, in: .rect(cornerRadius: Corner.large))
    .padding(24)
    .accessibilityElement(children: .contain)
    .accessibilityAddTraits(.isModal)
  }
}
#endif
