#if canImport(UIKit)
@preconcurrency import AVFoundation
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign
import UIMotion
import UIMusic

/// The film maker: the preview, the photos in it, and how it looks and sounds.
public struct FilmScreen: View {
  @State private var model: FilmModel?
  private let close: (() -> Void)?
  @State private var isChoosingMusic = false
  /// Said when there is no film to make.
  private let tooFew: StringKey
  @Environment(\.strings) private var tr
  @Environment(\.horizontalSizeClass) private var width
  @Environment(\.scenePhase) private var phase

  /// `close` where it is a sheet of its own.
  public init(_ ports: CreatePorts, _ start: FilmStart, close: (() -> Void)? = nil) {
    _model = State(initialValue: FilmModel(ports, start, music: RecapMusic(key: "film.music")))
    self.close = close
    tooFew = FilmStrip.tooFew(ports.films?.takesVideos == true)
  }

  init(_ model: FilmModel) {
    _model = State(initialValue: model)
    close = nil
    tooFew = FilmStrip.tooFew(model.shelf.takesVideos)
  }

  public var body: some View {
    Group {
      if let model { page(model) } else { EmptyMessage("movieclapper", tr(tooFew), "") }
    }
    .navigationTitle(tr(S.create_film)).inlineTitle()
    .toolbar {
      if let close { CancelButton(action: close) }
      if let model {
        ConfirmButton(tr(S.film_make), isEnabled: model.canMake, isBusy: model.sending == .busy) { Task { await model.make() } }
      }
    }
  }

  private func page(_ model: FilmModel) -> some View {
    ScrollView {
      if width == .regular {
        HStack(alignment: .top, spacing: 32) {
          VStack(spacing: 18) { film(model) }
          FilmDesignView(model: model, isChoosingMusic: $isChoosingMusic).frame(width: 320)
        }
        .padding(24)
      } else {
        VStack(spacing: 22) {
          film(model)
          FilmDesignView(model: model, isChoosingMusic: $isChoosingMusic)
        }
        .padding(.vertical, 12)
      }
    }
    .scrollDismissesKeyboard(.interactively)
    .task(id: Wanted(photos: model.chosen, shape: model.shape)) { await model.load() }
    .task(id: model.music.chosen) { await model.music.play() }
    .task(id: model.shelf.isMaking) { await model.shelf.follow() }
    .onChange(of: model.music.chosen) { model.songChanged() }
    .onChange(of: phase) { if phase != .active { model.stop() } }
    // The headphones were pulled out.
    .onReceive(NotificationCenter.default.publisher(for: AVAudioSession.routeChangeNotification)) { note in
      let reason = (note.userInfo?[AVAudioSessionRouteChangeReasonKey] as? UInt).flatMap(AVAudioSession.RouteChangeReason.init)
      if reason == .oldDeviceUnavailable { Task { @MainActor in model.stop() } }
    }
    .onChange(of: isChoosingMusic) { model.chooseMusic(isChoosingMusic) }
    .onChange(of: model.sending) { _, now in
      switch now {
      case .sent: Haptics.shared.play(.confirm)
      case .failed: Haptics.shared.play(.reject)
      case .none, .busy: break
      }
    }
    .onAppear { model.follow() }
    .onDisappear { model.close() }
    .sheet(isPresented: $isChoosingMusic) { RecapMusicSheet(music: model.music, noneMood: tr(S.film_music_none_mood)) }
  }

  private struct Wanted: Hashable { let photos: [RemoteId], shape: Film.Shape }

  @ViewBuilder private func film(_ model: FilmModel) -> some View {
    VStack(alignment: .leading, spacing: 8) {
      if model.sending == .failed { Notice(tr(S.film_send_failed), .problem).accessibilityIdentifier("film-send-failed") }
      FilmList(films: model.shelf.films.filter { model.made.contains($0.id) }, open: model.ports.openPhoto)
    }
    .frame(maxWidth: .infinity, alignment: .leading).padding(.horizontal, 18)
    FilmPreview(model: model).padding(.horizontal, 18)
    FilmStrip(model: model)
  }
}

/// How far the films are, and the way to those that are ready.
struct FilmList: View {
  let films: [MadeFilm], open: @MainActor (RemoteId) -> Void
  @Environment(\.strings) private var tr

  var body: some View {
    ForEach(films) { film in
      HStack(spacing: 14) {
        switch film.stage {
        case .making: ProgressView().frame(width: 28)
        case .failed: Image(systemName: "exclamationmark.circle").foregroundStyle(.red).frame(width: 28)
        case .ready: Image(systemName: "checkmark.circle").foregroundStyle(.green).frame(width: 28)
        }
        VStack(alignment: .leading, spacing: 2) {
          Text(film.title.isEmpty ? tr(S.film) : film.title).font(.subheadline.weight(.medium))
          switch film.stage {
          case .making: Text(tr(S.film_making)).font(.footnote).foregroundStyle(.secondary)
          case .failed: Text(tr(S.film_failed)).font(.footnote).foregroundStyle(.secondary)
          case .ready: EmptyView()
          }
        }
        .accessibilityElement(children: .combine)
        Spacer(minLength: 8)
        if case let .ready(video) = film.stage {
          Button(tr(S.film_view)) { open(video) }.button(.secondary, small: true).accessibilityIdentifier("film-view")
        }
      }
      .padding(.horizontal, 14).padding(.vertical, 10)
      .background(.fill.tertiary, in: .rect(cornerRadius: 14))
      .accessibilityIdentifier("film-made")
    }
  }
}

private func clock(_ seconds: Double) -> String { Duration.seconds(seconds.rounded()).formatted(.time(pattern: .minuteSecond)) }

private struct FilmPreview: View {
  let model: FilmModel
  @Environment(\.strings) private var tr

  var body: some View {
    let film = model.film, size = model.shape.size
    VStack(spacing: 8) {
      picture(film)
      .accessibilityHidden(true)
      .overlay { pulse }
      .overlay(alignment: .bottom) {
        GeometryReader { bar in
          Rectangle().fill(.tint).frame(width: bar.size.width * min(1, model.time / max(film.length, 0.1)))
        }
        .frame(height: 4).background(.white.opacity(0.3)).accessibilityHidden(true)
      }
      .overlay {
        Button { model.isPlaying ? model.stop() : model.play() } label: {
          Image(systemName: model.isPlaying ? "pause.fill" : "play.fill")
            .font(.title2).foregroundStyle(.white)
            .frame(width: 48, height: 48).background(.black.opacity(0.6), in: .circle)
            .opacity(model.isPlaying ? 0.4 : 1)
            .padding(12)
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .bottomLeading)
            .contentShape(.rect)
        }
        .buttonStyle(.plain)
        .accessibilityLabel(tr(model.isPlaying ? S.pause : S.play))
        .accessibilityIdentifier("film-play")
      }
      .aspectRatio(size.width / size.height, contentMode: .fit)
      .clipShape(.rect(cornerRadius: 14, style: .continuous))
      .frame(maxHeight: 460)
      // The time that passed comes first in every language: isolated from right-to-left text.
      Text(verbatim: "\u{2066}\(clock(model.time)) / \(clock(film.length))\u{2069}")
        .font(.footnote.monospacedDigit()).foregroundStyle(.secondary).accessibilityIdentifier("film-time")
    }
  }

  private func picture(_ film: Film) -> some View {
    // Read here: what the canvas draws with is not watched.
    let frames = model.chosen.map { model.frames[$0] }, time = model.shown, clips = model.clips, still = Set(clips.map(\.index))
    let title = model.glimpse == nil ? model.titlePicture : nil
    func layer(_ layers: FilmDrawing.Layers) -> some View {
      Canvas { context, size in
        context.withCGContext { FilmDrawing.draw(film, frames: frames, still: still, title: title, at: time, layers: layers, $0, size) }
      }
    }
    let shots = film.shots(at: time)
    // A video lies on its still picture, and under the next photo that fades in over it.
    return ZStack {
      if clips.isEmpty { layer(.all) } else {
        layer(.lower).zIndex(0)
        layer(.upper).zIndex(2)
        layer(.over).zIndex(4)
        ForEach(clips) { clip in
          if let place = shots.firstIndex(where: { $0.index == clip.index }), let player = model.playing.players[clip.id] as? SystemFilmPlayer {
            FilmClipView(layer: player.layer, fills: Film.fills(model.shape.size, with: clip.photo.size))
              .opacity(model.playing.ready.contains(clip.id) ? shots[place].opacity : 0).zIndex(place == 0 ? 1 : 3)
          }
        }
      }
    }
  }

  private var pulse: some View {
    TimelineView(.animation(paused: !model.isPlaying)) { now in
      Color.clear.onChange(of: now.date) { model.tick(now.date) }
    }
    .accessibilityHidden(true)
    .allowsHitTesting(false)
  }
}

private struct FilmClipView: UIViewRepresentable {
  let layer: AVPlayerLayer, fills: Bool

  final class Holder: UIView {
    var video: AVPlayerLayer? {
      didSet {
        guard video !== oldValue else { return }
        if oldValue?.superlayer === layer { oldValue?.removeFromSuperlayer() }
        if let video { layer.addSublayer(video) }
        setNeedsLayout()
      }
    }

    override func layoutSubviews() {
      super.layoutSubviews()
      CATransaction.begin()
      CATransaction.setDisableActions(true)
      video?.frame = bounds
      CATransaction.commit()
    }
  }

  func makeUIView(context: Context) -> Holder {
    let view = Holder()
    view.isUserInteractionEnabled = false
    return view
  }

  func updateUIView(_ view: Holder, context: Context) {
    layer.videoGravity = fills ? .resizeAspectFill : .resizeAspect
    view.video = layer
  }

  static func dismantleUIView(_ view: Holder, coordinator: ()) { view.video = nil }
}

/// The photos there are. A tap takes one out of the film, or back to where it was.
private struct FilmStrip: View {
  let model: FilmModel
  @Environment(\.strings) private var tr

  static func tooFew(_ takesVideos: Bool) -> StringKey { takesVideos ? S.film_items_too_few : S.film_too_few }

  var body: some View {
    VStack(alignment: .leading, spacing: 8) {
      Text(
        model.chosen.count < Film.minPhotos
          ? tr(Self.tooFew(model.shelf.takesVideos)) : tr(model.shelf.takesVideos ? S.film_items_count : S.film_count, ["count": .number(model.chosen.count), "total": .number(Film.maxPhotos)])
      )
      .font(.footnote).foregroundStyle(.secondary).padding(.horizontal, 18).accessibilityIdentifier("film-count")
      if model.isTooLong { Notice(tr(S.film_too_long), .problem).padding(.horizontal, 18).accessibilityIdentifier("film-too-long") }
      ScrollView(.horizontal, showsIndicators: false) {
        LazyHStack(spacing: 8) {
          ForEach(Array(model.photos.enumerated()), id: \.element.id) { index, photo in cell(index, photo) }
        }
        .padding(.horizontal, 18)
      }
      .frame(height: 68)
    }
  }

  private func cell(_ index: Int, _ photo: CreatePhoto) -> some View {
    let isChosen = model.chosen.contains(photo.id)
    return Button {
      Haptics.shared.play(.tick)
      model.toggle(photo.id)
    } label: {
      StripPicture(image: model.small[photo.id], isChosen: isChosen)
        .overlay(alignment: .bottomLeading) {
          if photo.seconds != nil {
            Image(systemName: "video.fill").font(.system(size: 9)).foregroundStyle(.white).padding(4).background(.black.opacity(0.6), in: .circle).padding(3)
          }
        }
        .opacity(isChosen ? 1 : 0.5)
    }
    .buttonStyle(PressStyle())
    .task { await model.loadSmall(photo) }
    .accessibilityLabel(tr(S.collage_photo_number, ["number": .number(index + 1)]))
    .accessibilityValue(photo.seconds == nil ? "" : tr(S.video))
    .accessibilityAddTraits(isChosen ? .isSelected : [])
    .accessibilityIdentifier("film-choice-\(index)")
  }
}

/// Which part of each video is in the film, and whether they are heard.
private struct FilmClipList: View {
  let model: FilmModel, clips: [FilmClip]
  @Environment(\.strings) private var tr

  var body: some View {
    VStack(alignment: .leading, spacing: 10) {
      Toggle(isOn: Binding { model.isHeard } set: { model.setHeard($0) }) {
        VStack(alignment: .leading, spacing: 2) {
          Text(tr(S.film_clip_sound))
          Text(tr(S.film_clip_sound_hint)).font(.footnote).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
        }
      }
      .accessibilityIdentifier("film-clip-sound")
      ForEach(clips) { clip in row(clip) }
    }
  }

  private func row(_ clip: FilmClip) -> some View {
    let part = clip.part, hold = model.film.hold
    let name = tr(S.collage_photo_number, ["number": .number((model.photos.firstIndex(of: clip.photo) ?? 0) + 1)])
    func holds(_ count: Int) { model.setClip(clip.id, .init(start: part.start, holds: count)) }
    return HStack(spacing: 12) {
      StripPicture(image: model.small[clip.id], isChosen: false)
        .task { await model.loadSmall(clip.photo) }
        .accessibilityLabel(name)
      VStack(alignment: .leading, spacing: 4) {
        if part.room > 0 {
          Text(tr(S.film_clip_start, ["time": .text(clock(part.start))])).font(.subheadline.monospacedDigit()).accessibilityHidden(true)
          Slider(
            value: Binding { part.start } set: { model.setClip(clip.id, .init(start: min(part.room, max(0, $0)), holds: part.holds)) }, in: 0...part.room
          )
          .accessibilityLabel(name)
          .accessibilityValue(tr(S.film_clip_start, ["time": .text(clock(part.start))]))
          .accessibilityIdentifier("film-clip-start-\(clip.index)")
        }
        HStack(spacing: 4) {
          Text(tr(S.film_clip_seconds, ["seconds": .number(Int((Double(part.holds) * hold).rounded()))]))
            .font(.subheadline.monospacedDigit()).accessibilityIdentifier("film-clip-seconds-\(clip.index)")
          Spacer(minLength: 4)
          step("minus", S.film_clip_shorter, isEnabled: part.holds > 1) { holds(part.holds - 1) }.accessibilityIdentifier("film-clip-shorter-\(clip.index)")
          step("plus", S.film_clip_longer, isEnabled: part.holds < Film.Clip.most(clip.photo.seconds ?? 0, hold)) { holds(part.holds + 1) }
            .accessibilityIdentifier("film-clip-longer-\(clip.index)")
        }
      }
    }
    .padding(10)
    .background(.fill.tertiary, in: .rect(cornerRadius: 14))
  }

  private func step(_ symbol: String, _ name: StringKey, isEnabled: Bool, _ action: @escaping () -> Void) -> some View {
    Button {
      Haptics.shared.play(.tick)
      action()
    } label: { Image(systemName: symbol).frame(width: 44, height: 44).contentShape(.rect) }
      .buttonStyle(PressStyle()).foregroundStyle(isEnabled ? AnyShapeStyle(.tint) : AnyShapeStyle(.tertiary)).disabled(!isEnabled)
      .accessibilityLabel(tr(name))
  }
}

/// Title, music, the videos, pace and shape.
private struct FilmDesignView: View {
  let model: FilmModel
  @Binding var isChoosingMusic: Bool
  @Environment(\.strings) private var tr

  var body: some View {
    VStack(alignment: .leading, spacing: 22) {
      section(S.collage_title) {
        ShortField(tr(S.collage_title), limit: FilmModel.longestTitle, text: Binding { model.title } set: { model.setTitle($0) })
          .submitLabel(.done)
          .padding(.horizontal, 14).padding(.vertical, 12)
          .background(.fill.tertiary, in: .rect(cornerRadius: 14))
          .accessibilityIdentifier("film-title")
      }
      section(S.recap_music) {
        Button { isChoosingMusic = true } label: {
          HStack(spacing: 14) {
            Image(systemName: model.music.chosen == nil ? "speaker.slash" : "music.note").foregroundStyle(.tint)
            Text(song).foregroundStyle(.primary).lineLimit(1)
            Spacer(minLength: 8)
            Image(systemName: "chevron.up.chevron.down").font(.footnote).foregroundStyle(.secondary)
          }
          .padding(.horizontal, 14).padding(.vertical, 12)
          .background(.fill.tertiary, in: .rect(cornerRadius: 14))
        }
        .buttonStyle(PressStyle())
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier("film-music")
      }
      let clips = model.clips
      if !clips.isEmpty { section(S.videos) { FilmClipList(model: model, clips: clips) } }
      section(S.film_pace) {
        Picker(tr(S.film_pace), selection: Binding { model.pace } set: { model.setPace($0) }) {
          ForEach(Film.Pace.allCases, id: \.self) { Text(tr(Self.name($0))).tag($0) }
        }
        .pickerStyle(.segmented).labelsHidden().accessibilityIdentifier("film-pace")
      }
      section(S.collage_shape) {
        HStack(spacing: 10) { ForEach(Film.Shape.allCases, id: \.self) { shape($0) } }
      }
      Text(tr(S.film_hint)).font(.footnote).foregroundStyle(.secondary)
    }
    .padding(.horizontal, 18)
  }

  private func section(_ title: StringKey, @ViewBuilder _ content: () -> some View) -> some View {
    VStack(alignment: .leading, spacing: 8) {
      Text(tr(title)).font(.headline).accessibilityAddTraits(.isHeader)
      content()
    }
  }

  private var song: String {
    switch model.music.chosen {
    case nil: tr(S.recap_music_none)
    case let .own(own): own.name
    case let .loop(track): track.words(tr).name
    }
  }

  private static func name(_ pace: Film.Pace) -> StringKey {
    switch pace {
    case .quick: S.film_pace_quick
    case .easy: S.film_pace_easy
    case .slow: S.film_pace_slow
    }
  }

  private func shape(_ shape: Film.Shape) -> some View {
    let (name, label) = switch shape {
    case .landscape: (S.film_shape_landscape, "16:9")
    case .square: (S.film_shape_square, "1:1")
    case .portrait: (S.film_shape_portrait, "9:16")
    }
    return Button {
      Haptics.shared.play(.tick)
      model.setShape(shape)
    } label: {
      VStack(spacing: 5) {
        RoundedRectangle(cornerRadius: 3).stroke(lineWidth: 2)
          .aspectRatio(shape.size.width / shape.size.height, contentMode: .fit).frame(width: 26, height: 26)
        Text(verbatim: label).font(.caption2.monospacedDigit())
      }
      .foregroundStyle(.primary)
      .frame(maxWidth: .infinity, minHeight: 62)
      .background(.fill.tertiary, in: .rect(cornerRadius: 12))
      .overlay { if model.shape == shape { RoundedRectangle(cornerRadius: 12).strokeBorder(.tint, lineWidth: 3) } }
    }
    .buttonStyle(PressStyle())
    .accessibilityElement(children: .ignore)
    .accessibilityLabel(tr(name))
    .accessibilityAddTraits(model.shape == shape ? [.isButton, .isSelected] : .isButton)
    .accessibilityIdentifier("film-shape-\(shape.rawValue)")
  }
}
#endif
