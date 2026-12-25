#if canImport(UIKit)
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign
import UIMotion

/// Create, with a stack of its own: the shell's holds routes alone.
public struct CreateFlow: View {
  @State private var model: CreateModel
  @State private var collage: CollageStart?
  @State private var film: FilmStart?
  private let close: () -> Void

  public init(_ ports: CreatePorts, close: @escaping () -> Void) {
    _model = State(initialValue: CreateModel(ports))
    self.close = close
  }

  public var body: some View {
    NavigationStack {
      CreateScreen(model, collage: $collage, film: $film, close: close)
        .navigationDestination(item: $collage) { CollageScreen(model.ports, $0) }
        .navigationDestination(item: $film) { FilmScreen(model.ports, $0) }
    }
  }
}

struct CreateScreen: View {
  @Bindable private var model: CreateModel
  @Binding private var collage: CollageStart?
  @Binding private var film: FilmStart?
  private let close: () -> Void
  @FocusState private var isTyping: Bool
  @Environment(\.strings) private var tr

  init(_ model: CreateModel, collage: Binding<CollageStart?>, film: Binding<FilmStart?>, close: @escaping () -> Void) {
    self.model = model
    _collage = collage
    _film = film
    self.close = close
  }

  var body: some View {
    ScrollView {
      VStack(alignment: .leading, spacing: 30) {
        if let films = model.films?.films, !films.isEmpty { VStack(spacing: 8) { FilmList(films: films, open: model.ports.openPhoto) } }
        describe
        if !model.moments.isEmpty { moments }
        pick
        if let creations = model.ports.creations, creations.isLoaded { suggestions(creations) }
      }
      .padding(.horizontal, 18).padding(.vertical, 12)
      .frame(maxWidth: 760).frame(maxWidth: .infinity)
    }
    .scrollDismissesKeyboard(.interactively)
    .navigationTitle(tr(S.create))
    .toolbar { CancelButton(action: close) }
    .task { await model.run() }
    .task(id: model.ports.films?.isMaking) { await model.ports.films?.follow() }
  }

  private func title(_ key: StringKey) -> some View { Text(tr(key)).font(.title3.bold()).accessibilityAddTraits(.isHeader) }

  // MARK: Describe it

  private func find() {
    isTyping = false
    Task { await model.find() }
  }

  private var describe: some View {
    VStack(alignment: .leading, spacing: 12) {
      title(S.create_describe)
      Text(tr(S.create_describe_hint)).font(.subheadline).foregroundStyle(.secondary)
      TextField(tr(S.create_describe), text: $model.text, prompt: Text(tr(S.create_describe_example)), axis: .vertical)
        .lineLimit(1...4)
        .focused($isTyping)
        .submitLabel(.search)
        // A field of several lines takes Return as a new one.
        .onChange(of: model.text) {
          guard model.text.contains("\n") else { return }
          model.text = model.text.replacingOccurrences(of: "\n", with: " ")
          find()
        }
        .padding(.horizontal, 14).padding(.vertical, 12)
        .background(.fill.tertiary, in: .rect(cornerRadius: 14))
        .accessibilityIdentifier("create-text")
      MainButton(tr(S.create_describe_find), isBusy: model.isFinding, action: find).disabled(!model.canFind).accessibilityIdentifier("create-find")
      if let problem = model.problem { Notice(tr(problem), .problem).accessibilityIdentifier("create-problem") }
      if let found = model.found { FoundView(model: model, found: found, make: { collage = $0 }, makeFilm: { film = $0 }) }
    }
  }

  // MARK: Moments

  private var moments: some View {
    VStack(alignment: .leading, spacing: 12) {
      title(S.create_moments)
      LazyVGrid(columns: [GridItem(.adaptive(minimum: 150), spacing: 14, alignment: .top)], spacing: 16) {
        ForEach(model.moments) { moment in
          Button { collage = CollageStart(moment.photos, title: moment.title, count: CollageMaker.startCount) } label: {
            VStack(alignment: .leading, spacing: 8) {
              HStack(spacing: 2) {
                ForEach(moment.photos.prefix(2)) { CreatePicture(ports: model.ports, photo: $0, size: .page) }
              }
              .aspectRatio(4 / 3, contentMode: .fit)
              .clipShape(.rect(cornerRadius: 18, style: .continuous))
              Text(moment.title).font(.subheadline.weight(.medium)).multilineTextAlignment(.leading)
            }
          }
          .buttonStyle(PressStyle())
          .accessibilityElement(children: .ignore)
          .accessibilityLabel(moment.title).accessibilityAddTraits(.isButton)
          .accessibilityIdentifier("create-moment")
          .overlay(alignment: .topTrailing) {
            if let start = model.film(of: moment) {
              Button { film = start } label: {
                Image(systemName: "movieclapper").font(.subheadline.weight(.semibold)).foregroundStyle(.black)
                  .frame(width: 34, height: 34).background(.white.opacity(0.9), in: .circle)
                  .padding(5).contentShape(.circle)
              }
              .buttonStyle(PressStyle())
              .accessibilityLabel(tr(S.film_of, ["title": .text(moment.title)]))
              .accessibilityIdentifier("create-moment-film")
            }
          }
        }
      }
    }
  }

  // MARK: By hand

  private var pick: some View {
    VStack(alignment: .leading, spacing: 12) {
      title(S.create_pick)
      Text(tr(model.films == nil ? S.create_pick_hint : S.create_pick_hint_film)).font(.subheadline).foregroundStyle(.secondary)
      Button(tr(S.photos), systemImage: "photo.on.rectangle") { model.ports.openPhotos() }.button(.secondary).accessibilityIdentifier("create-pick")
    }
  }
}

extension CreateScreen {
  private func suggestions(_ creations: CreationsModel) -> some View {
    VStack(alignment: .leading, spacing: 12) {
      Text(tr(S.creations)).font(.title3.bold()).accessibilityAddTraits(.isHeader)
      Text(tr(S.creations_hint)).font(.subheadline).foregroundStyle(.secondary)
      NavigationLink { CreationsScreen(creations) } label: { Label(tr(S.creations), systemImage: "wand.and.stars") }.button(.secondary)
        .accessibilityIdentifier("create-creations")
    }
  }
}

/// What the server understood, and the photos it found.
private struct FoundView: View {
  let model: CreateModel, found: Described, make: (CollageStart) -> Void, makeFilm: (FilmStart) -> Void
  @Environment(\.strings) private var tr

  private static func symbol(_ kind: Described.Kind) -> String {
    switch kind {
    case .person: "person"
    case .place: "mappin.and.ellipse"
    case .time: "calendar"
    case .favorite: "heart"
    case .search: "magnifyingglass"
    }
  }

  var body: some View {
    VStack(alignment: .leading, spacing: 14) {
      FlowLayout(spacing: 8) {
        ForEach(Array(found.parts.enumerated()), id: \.offset) { _, part in
          Label(part.isUsed ? part.label : tr(S.create_describe_unused, ["text": .text(part.label)]), systemImage: Self.symbol(part.kind))
            .font(.subheadline)
            .padding(.horizontal, 12).padding(.vertical, 7)
            .background(.fill.tertiary, in: .capsule)
            .foregroundStyle(part.isUsed ? .primary : .secondary)
        }
      }
      ForEach(Array(model.unclear.enumerated()), id: \.offset) { _, part in
        VStack(alignment: .leading, spacing: 8) {
          Text(tr(S.create_describe_which, ["name": .text(part.text)])).font(.subheadline.weight(.medium))
          FlowLayout(spacing: 8) {
            ForEach(part.options, id: \.self) { name in
              Button(name) { Task { await model.choose(name, for: part) } }.button(.secondary, small: true).accessibilityIdentifier("create-person")
            }
          }
        }
      }
      if !found.photos.isEmpty {
        LazyVGrid(columns: [GridItem(.adaptive(minimum: 54), spacing: 3)], spacing: 3) {
          ForEach(found.photos) { CreatePicture(ports: model.ports, photo: $0, size: .small).aspectRatio(1, contentMode: .fit) }
        }
        .clipShape(.rect(cornerRadius: 12, style: .continuous))
        .accessibilityHidden(true)
      }
      if let start = model.collage {
        MainButton(tr(S.create_collage)) { make(start) }.accessibilityIdentifier("create-collage")
        if let film = model.film {
          Button(tr(S.create_film), systemImage: "movieclapper") { makeFilm(film) }.button(.secondary, wide: true).accessibilityIdentifier("create-film")
        }
      } else {
        Text(tr(found.photos.isEmpty ? S.create_describe_nothing : S.create_describe_only_one)).font(.subheadline)
          .accessibilityIdentifier("create-nothing")
      }
    }
  }
}

/// A photo that fills its place, blurred until it is here.
struct CreatePicture: View {
  let ports: CreatePorts, photo: CreatePhoto, size: CreatePictureSize
  @State private var image: CGImage?

  var body: some View {
    Color(.secondarySystemFill)
      .overlay { if let image { Image(decorative: image, scale: 1).resizable().scaledToFill().transition(.opacity) } }
      .clipped()
      .task(id: photo.id) {
        guard let found = try? await ports.picture(photo, size), !Task.isCancelled else { return }
        withAnimation(MotionPolicy.system.fade()) { image = found }
      }
  }
}
#endif
