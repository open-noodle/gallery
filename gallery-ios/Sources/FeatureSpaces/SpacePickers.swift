#if canImport(UIKit)
import CoreAPI
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign
import UIMotion
import UITimeline

/// Photos of the timeline to put into a space. What is in it already carries a gray check; what cannot go is said, and what
/// was chosen stays chosen.
struct SpacePhotoPicker: View {
  private let spaces: SpacesFeature
  private let lock: () async -> Set<RowKey>
  private let chosen: ([AssetRef]) -> Void
  @State private var grid: TimelineModel
  @State private var reader: PickerReader
  @State private var problem: SpacePickProblem?
  @State private var isReading = false
  @Environment(\.dismiss) private var dismiss
  @Environment(\.layoutDirection) private var direction
  @Environment(\.strings) private var tr

  /// A space takes only the viewer's own photos; an album of it takes others' too, and says of each what it did.
  private let checksSpaceRules: Bool
  /// One photo of the space, to be its cover.
  private let isCover: Bool

  /// The space's own photos, one of which becomes its cover.
  init(_ spaces: SpacesFeature, coverOf space: RemoteId, chosen: @escaping (AssetRef) -> Void) {
    self.init(spaces, checksSpaceRules: false, scope: .space(space), isCover: true, locked: { [] }) { if let one = $0.first { chosen(one) } }
  }

  init(
    _ spaces: SpacesFeature, checksSpaceRules: Bool = true, scope: TimelineScope = .main(.both), isCover: Bool = false,
    locked: @escaping () async -> Set<RowKey>, chosen: @escaping ([AssetRef]) -> Void
  ) {
    self.checksSpaceRules = checksSpaceRules
    self.isCover = isCover
    self.spaces = spaces
    lock = locked
    self.chosen = chosen
    let words = DateText(locale: spaces.strings.locale.locale)
    let grid = TimelineModel(spaces.pictures.thumbs, details: spaces.pictures.tileDetails, strings: spaces.strings, words: words)
    grid.picking = true
    // By days, which can be taken as a whole.
    grid.headings = true
    grid.hasPeriods = false
    let settings = spaces.ports.settings.value
    grid.badgeRules = BadgeRules(notBackedUp: true, spaces: settings.spaceBadges)
    if let density = TimelineModel.openingDensity(kept: settings.density) { grid.restore(.init(place: nil, density: density, mode: .all)) }
    _grid = State(initialValue: grid)
    _reader = State(initialValue: PickerReader(TimelineReader(spaces.ports.timelines.open(scope))))
  }

  var body: some View {
    NavigationStack {
      GeometryReader { geo in
        ZStack(alignment: .top) {
          TimelineLayers(grid, head: geo.safeAreaInsets.top + 8, foot: geo.safeAreaInsets.bottom + Approved.Shell.foot, rtl: direction == .rightToLeft)
          if reader.isLoading { GridSkeleton(head: geo.safeAreaInsets.top + 8) }
          if let problem {
            Notice(problem.text(tr), .problem)
              .padding(12).background(.regularMaterial, in: .rect(cornerRadius: Corner.medium)).padding(.horizontal, 16).padding(.top, geo.safeAreaInsets.top + 8)
              .accessibilityIdentifier("pick-problem")
          }
        }
      }
      .navigationTitle(title)
      .inlineTitle()
      .toolbar {
        ToolbarItem(placement: .cancellationAction) {
          Button(tr(S.cancel), systemImage: "xmark", role: .cancel) { dismiss() }.keyboardShortcut(.cancelAction)
            .accessibilityIdentifier("cancel-picking")
        }
        ToolbarItem(placement: .confirmationAction) {
          // A cover is one photo.
          Button(tr(isCover ? S.set_cover_photo : S.add), role: .confirm, action: add)
            .disabled((isCover ? grid.selected != 1 : grid.selected == 0) || isReading)
            .accessibilityIdentifier(isCover ? "set-cover" : "add-photos")
        }
      }
    }
    .onAppear {
      reader.onIndex = { [grid] index, isOther in grid.update(index, fresh: isOther) }
      spaces.pictures.listen(grid) { [weak grid] in grid?.detailsChanged() }
    }
    .onChange(of: grid.selected) { problem = nil }
    .task {
      // A tap must not take in what is there already.
      grid.locked = await lock()
      await reader.run()
    }
  }

  private var title: String {
    if isCover { return tr(S.spaces_set_cover) }
    return grid.selected > 0 ? tr(S.selected_count, ["count": .number(grid.selected)]) : tr(S.select_photos)
  }

  private func add() {
    let rows = grid.view?.chosen ?? []
    isReading = true
    Task {
      let index = reader.index
      let ordered = rows.compactMap { key in index.find(key).map { (key, $0) } }.sorted { $0.1 < $1.1 }.map(\.0).filter { !grid.locked.contains($0) }
      let photos = (try? await spaces.ports.spaces.refs(ordered)) ?? []
      let problem = checksSpaceRules ? await pickProblem(photos, spaces.ports) : nil
      isReading = false
      if let problem {
        Haptics.shared.play(.reject)
        self.problem = problem
        return
      }
      chosen(photos)
      dismiss()
    }
  }
}

@MainActor @Observable
private final class PickerReader {
  @ObservationIgnored let reader: TimelineReader
  @ObservationIgnored var onIndex: (TimelineIndex, Bool) -> Void = { _, _ in }
  private(set) var isLoading = true

  init(_ reader: TimelineReader) { self.reader = reader }

  var index: TimelineIndex { reader.index }

  func run() async {
    await reader.run { isOther in
      onIndex(reader.index, isOther)
      isLoading = reader.state == .loading
    }
  }
}

/// The spaces of the add-to picker, above its albums. The picker's own search narrows them.
struct SpaceTargetsSection: View {
  let spaces: SpacesFeature
  let done: (String) -> Void
  private let query: String
  @State private var model: SpaceTargetsModel
  @State private var failure: String?
  @Environment(\.strings) private var tr

  init(spaces: SpacesFeature, photos: [AssetRef], except: RemoteId?, query: String, done: @escaping (String) -> Void) {
    self.spaces = spaces
    self.done = done
    self.query = query
    _model = State(initialValue: SpaceTargetsModel(photos, except: except, spaces.ports))
  }

  /// Spaces read, none to show and nothing to say: a heading alone over nothing is left out.
  private var isBlank: Bool {
    model.problem == nil && failure == nil && model.spaces != nil && model.shown.isEmpty && query.isEmpty
  }

  var body: some View {
    Group {
      if isBlank { EmptyView() } else { section }
    }
    .onChange(of: query, initial: true) { model.query = query }
    .task { await model.run() }
  }

  private var section: some View {
    Section {
      if let problem = model.problem {
        Notice(problem.text(tr), .warning).accessibilityIdentifier("spaces-blocked")
      } else {
        if let failure { Notice(failure, .problem) }
        if model.spaces == nil { ProgressView().frame(maxWidth: .infinity) }
        if model.spaces != nil, model.shown.isEmpty, !query.isEmpty { Text(tr(S.spaces_no_writable_spaces)).foregroundStyle(.secondary) }
        ForEach(model.shown) { space in row(space) }
      }
    } header: {
      Text(tr(S.spaces)).textCase(nil)
    }
  }

  private func row(_ space: Space) -> some View {
    Button {
      add(space)
    } label: {
      HStack(spacing: 14) {
        SpaceBackdrop(thumbs: spaces.pictures.thumbs, space: space)
          .frame(width: 48, height: 48)
          .clipShape(.rect(cornerRadius: Corner.medium, style: .continuous))
        VStack(alignment: .leading, spacing: 2) {
          Text(space.name).font(.body.weight(.medium)).lineLimit(2)
          Text(tr(S.spaces_member_count, ["count": .number(space.members.count)])).font(.footnote).foregroundStyle(.secondary)
        }
        Spacer(minLength: 0)
        if model.adding == space.id { ProgressView() }
      }
      .contentShape(.rect)
    }
    .buttonStyle(.plain)
    .disabled(!model.canAdd)
    .accessibilityElement(children: .combine)
    .accessibilityAddTraits(.isButton)
    .accessibilityIdentifier("target-space")
  }

  private func add(_ space: Space) {
    failure = nil
    Task {
      guard let message = await model.add(to: space) else { return }
      if message.isDone {
        Haptics.shared.play(.confirm)
        done(message.text(tr))
      } else {
        // Partial success keeps the rest selected: the picker stays, with why.
        Haptics.shared.play(.reject)
        failure = message.text(tr)
      }
    }
  }
}
#endif
