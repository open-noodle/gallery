#if canImport(UIKit)
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign
import UIMotion

/// The suggestions, with a stack of their own: opened from a card of the memories row, `start` is the one that was tapped.
public struct CreationsFlow: View {
  private let model: CreationsModel, start: RemoteId?, close: () -> Void

  public init(_ model: CreationsModel, start: RemoteId? = nil, close: @escaping () -> Void) {
    (self.model, self.start, self.close) = (model, start, close)
  }

  public var body: some View {
    NavigationStack { CreationsScreen(model, start: start).toolbar { CancelButton(action: close) } }
  }
}

/// Every suggestion with why it is there, and what can be done with it.
struct CreationsScreen: View {
  private let model: CreationsModel, start: RemoteId?
  @State private var showsRules = false
  @State private var film: FilmStart?
  @Environment(\.strings) private var tr

  init(_ model: CreationsModel, start: RemoteId? = nil) { (self.model, self.start) = (model, start) }

  var body: some View {
    ScrollViewReader { reader in
      ScrollView {
        if model.items.isEmpty { empty } else { list }
      }
      .onAppear { if let start { reader.scrollTo(start, anchor: .top) } }
    }
    .navigationTitle(tr(S.creations)).inlineTitle()
    .toolbar {
      ToolbarItem(placement: .primaryAction) {
        Button(tr(S.creation_rules), systemImage: "slider.horizontal.3") { showsRules = true }.accessibilityIdentifier("creation-rules")
      }
    }
    .navigationDestination(isPresented: $showsRules) { RulesScreen(model.ports) }
    .navigationDestination(item: $film) { start in if let ports = model.ports.create() { FilmScreen(ports, start) } }
    .refreshable { await model.load() }
    .task { await model.load() }
    // The answered ones have gone when the page is opened again.
    .onDisappear { if !showsRules, film == nil { model.clearAnswered() } }
  }

  private var list: some View {
    VStack(alignment: .leading, spacing: 26) {
      Text(tr(S.creations_hint)).font(.subheadline).foregroundStyle(.secondary)
      LazyVGrid(columns: [GridItem(.adaptive(minimum: 300), spacing: 28, alignment: .top)], spacing: 36) {
        ForEach(model.items) { CreationCard(model: model, item: $0, makeFilm: { film = $0 }).id($0.id) }
      }
      if let problem = model.problem { Notice(tr(problem), .problem) }
    }
    .padding(.horizontal, 18).padding(.vertical, 12)
    .frame(maxWidth: 1100).frame(maxWidth: .infinity)
  }

  @ViewBuilder private var empty: some View {
    if !model.isLoaded, model.problem == nil {
      ProgressView().frame(maxWidth: .infinity).padding(.top, 120)
    } else {
      EmptyMessage(
        "wand.and.stars", tr(S.creations), tr(model.problem ?? S.creations_empty), action: (tr(S.creation_rules), { showsRules = true })
      )
      .padding(.top, 60)
    }
  }
}

private struct CreationCard: View {
  let model: CreationsModel, item: CreationsModel.Item, makeFilm: (FilmStart) -> Void
  @Environment(\.strings) private var tr

  var body: some View {
    let words = CreationWords(tr), title = words.title(item.creation.picture)
    VStack(alignment: .leading, spacing: 12) {
      CreationArt(image: model.images[item.id], label: title)
        .task(id: item.id) { await model.draw(item.creation) }
      VStack(alignment: .leading, spacing: 3) {
        Text(title).font(.title3.bold()).accessibilityAddTraits(.isHeader)
        Text(words.reason(item.creation)).font(.subheadline).foregroundStyle(.secondary)
      }
      answers(words)
    }
    .accessibilityElement(children: .contain).accessibilityIdentifier("creation")
    .onChange(of: item.state) { _, now in
      switch now {
      case .saved: Haptics.shared.play(.confirm)
      case .failed: Haptics.shared.play(.reject)
      case .open, .saving, .filmed, .dismissed: break
      }
    }
  }

  @ViewBuilder private func answers(_ words: CreationWords) -> some View {
    switch item.state {
    case .open, .saving, .failed:
      if item.state == .failed { Notice(tr(S.creation_save_failed), .problem).accessibilityIdentifier("creation-failed") }
      FlowLayout(spacing: 10) {
        if let film = model.film(item.creation) {
          Button(tr(S.create_film)) { makeFilm(film) }.button(.main, small: true).accessibilityIdentifier("creation-film")
        } else {
          Button { Task { await model.save(item.id) } } label: {
            Text(tr(S.save)).opacity(item.state == .saving ? 0 : 1).overlay { if item.state == .saving { ProgressView() } }
          }
          .button(.main, small: true).accessibilityLabel(tr(S.save)).accessibilityIdentifier("creation-save")
        }
        Button(tr(S.creation_not_for_me)) { Task { await model.dismiss(item.id) } }.button(.secondary, small: true)
          .accessibilityIdentifier("creation-dismiss")
      }
      .disabled(item.state == .saving)
    case let .saved(photo, isStacked):
      Notice(tr(photo == nil ? S.creation_waiting : isStacked ? S.creation_saved_stacked : S.creation_saved), .note).font(.subheadline)
        .accessibilityIdentifier("creation-saved")
      if let photo {
        Button(tr(S.collage_view)) { model.ports.open(photo) }.button(.secondary, small: true).accessibilityIdentifier("creation-view")
      }
    case .filmed: Notice(tr(S.film_making), .note).font(.subheadline).accessibilityIdentifier("creation-filmed")
    case .dismissed:
      Text(tr(S.creation_not_for_me_question)).font(.subheadline)
      FlowLayout(spacing: 10) {
        Button(tr(S.creation_turn_rule_off)) {
          let name = item.creation.rule.map(words.name) ?? ""
          Task { model.ports.say(await model.turnOff(item.id) ? tr(S.creation_rule_off, ["name": .text(name)]) : tr(S.errors_something_went_wrong)) }
        }
        .button(.secondary, small: true).accessibilityIdentifier("creation-turn-off")
        Button(tr(S.creation_just_this)) { model.remove(item.id) }.button(.secondary, small: true).accessibilityIdentifier("creation-just-this")
      }
    }
  }
}

/// All of a creation: a collage that is cut off is no collage.
struct CreationArt: View {
  let image: DrawnCreation?, label: String
  @Environment(\.motionPolicy) private var motion

  var body: some View {
    RoundedRectangle(cornerRadius: Corner.large, style: .continuous).fill(.fill.tertiary)
      .overlay {
        if let image {
          frames(image)
            .shadow(color: .black.opacity(0.22), radius: 12, y: 5)
            .padding(16)
            .transition(.opacity)
        }
      }
      .aspectRatio(1, contentMode: .fit)
      .animation(MotionPolicy.system.fade(), value: image == nil)
      .accessibilityElement().accessibilityLabel(label).accessibilityAddTraits(.isImage)
  }

  /// A flipbook stands still for those who want less motion.
  @ViewBuilder private func frames(_ image: DrawnCreation) -> some View {
    if image.frames.count > 1, !motion.reduced {
      let order = Creation.Flipbook.order(image.frames.count), step = Double(Creation.Flipbook.delay) / 100
      TimelineView(.periodic(from: .distantPast, by: step)) { context in
        let at = Int((context.date.timeIntervalSinceReferenceDate / step).rounded(.down)) % order.count
        picture(image.frames[order[at]])
      }
    } else {
      picture(image.first)
    }
  }

  private func picture(_ frame: CGImage) -> some View { Image(decorative: frame, scale: 1).resizable().scaledToFit() }
}
#endif
