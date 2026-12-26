#if canImport(UIKit)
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
  @Environment(\.strings) private var tr
  @Environment(\.horizontalSizeClass) private var width
  @Environment(\.scenePhase) private var phase

  /// `close` where it is a sheet of its own.
  public init(_ ports: CreatePorts, _ start: FilmStart, close: (() -> Void)? = nil) {
    _model = State(initialValue: FilmModel(ports, start, music: RecapMusic(key: "film.music")))
    self.close = close
  }

  init(_ model: FilmModel) {
    _model = State(initialValue: model)
    close = nil
  }

  public var body: some View {
    Group {
      if let model { page(model) } else { EmptyMessage("movieclapper", tr(S.film_too_few), "") }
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
    .onChange(of: isChoosingMusic) { model.chooseMusic(isChoosingMusic) }
    .onChange(of: model.sending) { _, now in
      switch now {
      case .sent: Haptics.shared.play(.confirm)
      case .failed: Haptics.shared.play(.reject)
      case .none, .busy: break
      }
    }
    .onDisappear { model.music.close() }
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

private struct FilmPreview: View {
  let model: FilmModel
  @Environment(\.strings) private var tr

  private static func clock(_ seconds: Double) -> String {
    Duration.seconds(seconds.rounded()).formatted(.time(pattern: .minuteSecond))
  }

  var body: some View {
    let film = model.film, size = model.shape.size
    VStack(spacing: 8) {
      // Read here: what the canvas draws with is not watched.
      let frames = model.chosen.map { model.frames[$0] }, title = model.titlePicture, time = model.shown
      Canvas { context, size in
        context.withCGContext { FilmDrawing.draw(film, frames: frames, title: title, at: time, $0, size) }
      }
      .accessibilityHidden(true)
      .overlay { clock }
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
      Text(verbatim: "\u{2066}\(Self.clock(model.time)) / \(Self.clock(film.length))\u{2069}")
        .font(.footnote.monospacedDigit()).foregroundStyle(.secondary).accessibilityIdentifier("film-time")
    }
  }

  private var clock: some View {
    TimelineView(.animation(paused: !model.isPlaying)) { now in
      Color.clear.onChange(of: now.date) { model.tick(now.date) }
    }
    .accessibilityHidden(true)
    .allowsHitTesting(false)
  }
}

/// The photos there are. A tap takes one out of the film, or back to where it was.
private struct FilmStrip: View {
  let model: FilmModel
  @Environment(\.strings) private var tr

  var body: some View {
    VStack(alignment: .leading, spacing: 8) {
      Text(
        model.chosen.count < Film.minPhotos
          ? tr(S.film_too_few) : tr(S.film_count, ["count": .number(model.chosen.count), "total": .number(Film.maxPhotos)])
      )
      .font(.footnote).foregroundStyle(.secondary).padding(.horizontal, 18).accessibilityIdentifier("film-count")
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
      StripPicture(image: model.small[photo.id], isChosen: isChosen).opacity(isChosen ? 1 : 0.5)
    }
    .buttonStyle(PressStyle())
    .task { await model.loadSmall(photo) }
    .accessibilityLabel(tr(S.collage_photo_number, ["number": .number(index + 1)]))
    .accessibilityAddTraits(isChosen ? .isSelected : [])
    .accessibilityIdentifier("film-choice-\(index)")
  }
}

/// Title, music, pace and shape.
private struct FilmDesignView: View {
  let model: FilmModel
  @Binding var isChoosingMusic: Bool
  @Environment(\.strings) private var tr

  var body: some View {
    VStack(alignment: .leading, spacing: 22) {
      section(S.collage_title) {
        TextField(tr(S.collage_title), text: Binding { model.title } set: { model.setTitle($0) })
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
