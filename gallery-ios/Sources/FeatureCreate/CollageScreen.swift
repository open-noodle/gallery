#if canImport(UIKit)
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign
import UIEditing
import UIMotion

/// The collage maker: the page, the photos to choose from, and how it looks.
public struct CollageScreen: View {
  @State private var model: CollageModel?
  private let close: (() -> Void)?
  @Environment(\.strings) private var tr
  @Environment(\.horizontalSizeClass) private var width
  @Environment(\.verticalSizeClass) private var height
  @FocusState private var isNaming: Bool

  /// `close` where it is a sheet of its own.
  public init(_ ports: CreatePorts, _ start: CollageStart, close: (() -> Void)? = nil) {
    _model = State(initialValue: CollageModel(ports, start))
    self.close = close
  }

  init(_ model: CollageModel) {
    _model = State(initialValue: model)
    close = nil
  }

  public var body: some View {
    Group {
      if let model {
        // The page stays in view while its looks are changed.
        GeometryReader { room in
          if width == .regular || height == .compact {
            HStack(alignment: .top, spacing: 20) {
              VStack(spacing: 12) {
                page(model)
                if model.tab == .design { SelectedView(model: model) }
              }
              .padding(.leading, 18)
              controls(model) { if model.tab == .design { StripView(model: model) } }.frame(width: min(360, room.size.width * 0.45))
            }
            .padding(.top, 8)
          } else {
            VStack(spacing: 0) {
              page(model).frame(maxHeight: max(170, room.size.height * 0.46)).padding(.horizontal, 18).padding(.vertical, 8)
              controls(model) {
                if model.tab == .design {
                  SelectedView(model: model).padding(.horizontal, 18)
                  StripView(model: model)
                }
              }
            }
          }
        }
        .task(id: model.maker.chosen) { await model.load() }
        .onChange(of: model.saving) { _, now in
          switch now {
          case .done: Haptics.shared.play(.confirm)
          case .failed: Haptics.shared.play(.reject)
          case .none, .busy: break
          }
        }
      } else {
        EmptyMessage("rectangle.3.group", tr(S.collage_too_few), "")
      }
    }
    .navigationTitle(tr(S.create_collage)).inlineTitle()
    .toolbar {
      if let close { CancelButton(action: close) }
      if let model {
        ConfirmButton(tr(S.save), isBusy: model.saving == .busy) { Task { await model.save() } }
      }
    }
  }

  @ViewBuilder private func page(_ model: CollageModel) -> some View {
    VStack(spacing: 8) {
      SavedNotice(saving: model.saving)
      PageView(model: model, isNaming: $isNaming)
    }
  }

  private func controls(_ model: CollageModel, @ViewBuilder _ first: () -> some View) -> some View {
    VStack(spacing: 10) {
      Picker(tr(S.collage_tabs), selection: Binding { model.tab } set: { tab in
        isNaming = false
        model.open(tab)
      }) {
        ForEach(CollageModel.Tab.allCases, id: \.self) { Text(tr(name($0))).tag($0) }
      }
      .pickerStyle(.segmented)
      .padding(.horizontal, 18)
      .accessibilityIdentifier("collage-tabs")
      ScrollView {
        VStack(spacing: 22) {
          first()
          switch model.tab {
          case .design: CollageControls(model: model, isNaming: $isNaming)
          case .looks: LooksView(model: model).padding(.horizontal, 18)
          case .markup: MarkupControls(model.drawing).padding(.horizontal, 18)
          }
        }
        .padding(.top, 8).padding(.bottom, 24)
      }
      .scrollDismissesKeyboard(.interactively)
      // A finger that signs does not scroll.
      .scrollDisabled(model.tab == .markup && model.drawing.draft.isSigning)
    }
  }

  private func name(_ tab: CollageModel.Tab) -> StringKey {
    switch tab {
    case .design: S.collage_design
    case .looks: S.editor_looks
    case .markup: S.editor_markup
    }
  }
}

/// The looks of the photo editor, for all photos or for the selected one.
private struct LooksView: View {
  let model: CollageModel
  @State private var samples: [Look?: CGImage] = [:]
  @Environment(\.strings) private var tr

  /// Whose picture the looks are shown on.
  private struct Shown: Hashable {
    let selected: RemoteId?
    let chosen: [RemoteId]
    let loaded: Int
  }

  var body: some View {
    let maker = model.maker, look = maker.look
    VStack(alignment: .leading, spacing: 14) {
      HStack {
        Text(maker.selected.map { tr(S.collage_look_one, ["number": .number($0 + 1)]) } ?? tr(S.collage_look_all))
          .font(.footnote).foregroundStyle(.secondary)
        Spacer(minLength: 12)
        if maker.selected != nil {
          Button(tr(S.all_photos)) { model.change { $0.deselect() } }.button(.secondary, small: true).accessibilityIdentifier("collage-look-all")
        }
      }
      .frame(minHeight: 44)
      LookPicker(pictures: samples, look: look.look, isOriginal: look.look == nil, strength: look.strength) { look, strength in
        model.change { $0.setLook(CollageMaker.LookChoice(look, strength: strength)) }
      }
    }
    .task(id: Shown(selected: maker.selected.map { maker.chosen[$0] }, chosen: maker.chosen, loaded: model.pictures.count)) {
      samples = await model.lookPictures()
    }
  }
}

private struct SavedNotice: View {
  let saving: CollageModel.Saving
  @Environment(\.strings) private var tr

  var body: some View {
    switch saving {
    case .none, .busy: EmptyView()
    case .failed: Notice(tr(S.collage_save_failed), .problem).accessibilityIdentifier("collage-failed")
    case let .done(outcome): Notice(tr(outcome == .uploaded ? S.collage_saved : S.collage_waiting), .note).accessibilityIdentifier("collage-saved")
    }
  }
}

/// The page itself. A frame is tapped to select its photo, which is then dragged and pinched in it. While none is, the lines between
/// the photos of a grid can be pulled. The title goes where it is dragged.
private struct PageView: View {
  let model: CollageModel
  let isNaming: FocusState<Bool>.Binding
  @State private var dragged = CGSize.zero
  /// Where the title or a line was when a finger took it.
  @State private var titleFrom: Collage.Point?
  @State private var lineFrom: Double?
  @State private var pinchedFrom: Double?
  @State private var looked = LookedPhotos()
  @Environment(\.strings) private var tr
  @Environment(\.displayScale) private var pixels

  var body: some View {
    let maker = model.maker, frames = maker.frames
    // Read here: what the canvas draws with is not watched.
    let pictures = maker.chosen.map { model.pictures[$0] }, views = maker.chosen.map(maker.view)
    GeometryReader { place in
      let scale = place.size.width / Collage.pageWidth, shown = CollageDrawing(maker.design, frames, width: place.size.width)
      let parts = frames.indices.map { looked.part(shown, maker, at: $0, pictures[$0], pixels: pixels) }
      ZStack(alignment: .topLeading) {
        Canvas { context, size in
          context.withCGContext { context in
            let drawing = CollageDrawing(maker.design, frames, width: size.width)
            drawing.begin(context, shadowDown: 1)
            for index in frames.indices {
              drawing.photo(context, at: index, parts[index] ?? pictures[index], views[index], isPart: parts[index] != nil)
            }
            drawing.end(context, shadowDown: 1)
          }
        }
        .accessibilityHidden(true)
        ForEach(frames.indices, id: \.self) { index in
          spot(index, frames[index], scale, isSelected: maker.selected == index)
        }
        .disabled(model.tab == .markup)
        .accessibilityHidden(model.tab == .markup)
        if maker.selected == nil, model.tab == .design {
          let lines = maker.lines
          ForEach(lines.indices, id: \.self) { handle($0, lines[$0], scale, isCrossed: lines[$0].isCrossed(by: lines)) }
        }
        if model.tab == .design, let title = CollageDrawing.Title(maker.design) { titleSpot(title.box, scale, maker.design.page) }
        let canvas = CollageModel.canvas(place.size.width, place.size.height)
        MarkupLayers(marks: model.drawing.draft.marks, canvas: canvas)
        if model.tab == .markup { MarkupPad(model.drawing, canvas) }
      }
    }
    // A collage is a picture: it does not turn around with the language.
    .environment(\.layoutDirection, .leftToRight)
    .aspectRatio(maker.design.ratio, contentMode: .fit)
    .clipShape(.rect(cornerRadius: 4))
    .shadow(color: .black.opacity(0.2), radius: 14, y: 5)
    .frame(maxHeight: 620)
  }

  private func spot(_ index: Int, _ frame: Collage.Frame, _ scale: Double, isSelected: Bool) -> some View {
    let box = frame.box
    let shape = frame.outline.map { AnyShape(Corners($0, of: box)) } ?? (frame.isRound ? AnyShape(.circle) : AnyShape(.rect(cornerRadius: 3)))
    return Button {
      Haptics.shared.play(.tick)
      model.change { $0.select(index) }
    } label: {
      shape.fill(.clear).overlay { if isSelected { shape.stroke(.tint, lineWidth: 3) } }.contentShape(shape)
    }
    .buttonStyle(.plain)
    .frame(width: box.width * scale, height: box.height * scale)
    // Only a selected photo takes the finger: the page scrolls under any other.
    .highPriorityGesture(isSelected ? move(index, scale) : nil)
    .simultaneousGesture(isSelected ? pinch(index) : nil)
    .rotationEffect(.degrees(frame.turn))
    .offset(x: box.x * scale, y: box.y * scale)
    .accessibilityLabel(tr(S.collage_photo_number, ["number": .number(index + 1)]))
    .accessibilityAddTraits(isSelected ? .isSelected : [])
    .accessibilityScrollAction { edge in
      let step = 40.0
      model.change {
        switch edge {
        case .top: $0.drag(at: index, by: 0, step)
        case .bottom: $0.drag(at: index, by: 0, -step)
        case .leading: $0.drag(at: index, by: step, 0)
        case .trailing: $0.drag(at: index, by: -step, 0)
        }
      }
    }
    .accessibilityIdentifier("collage-frame-\(index)")
  }

  private func handle(_ index: Int, _ line: Collage.Line, _ scale: Double, isCrossed: Bool) -> some View {
    let isUpright = line.axis == .x, part = isCrossed ? 0.25 : 0.5, long = isUpright ? line.box.height : line.box.width
    let grip = min(34, long * scale * 0.5)
    return Capsule().fill(.tint).overlay { Capsule().strokeBorder(.white, lineWidth: 1) }.shadow(radius: 1)
      .frame(width: isUpright ? 8 : grip, height: isUpright ? grip : 8)
      .frame(width: isUpright ? 36 : max(44, grip), height: isUpright ? max(44, grip) : 36)
      .contentShape(.rect)
      .highPriorityGesture(
        DragGesture(minimumDistance: 2, coordinateSpace: .global)
          .onChanged { now in
            let from = lineFrom ?? line.at
            lineFrom = from
            let by = isUpright ? now.translation.width : now.translation.height
            model.change { $0.move(line, to: from + by / scale / line.length) }
          }
          .onEnded { _ in lineFrom = nil }
      )
      .accessibilityElement()
      .accessibilityLabel(tr(S.collage_move_line))
      .accessibilityValue(line.at.formatted(.percent.precision(.fractionLength(0))))
      .accessibilityAdjustableAction { direction in
        model.change { $0.move(line, to: line.at + (direction == .increment ? 0.03 : -0.03)) }
      }
      .accessibilityIdentifier("collage-line-\(index)")
      .position(
        x: (line.box.x + line.box.width * (isUpright ? 0 : part)) * scale, y: (line.box.y + line.box.height * (isUpright ? part : 0)) * scale)
  }

  private func titleSpot(_ box: Collage.Box, _ scale: Double, _ page: Collage.Page) -> some View {
    let at = Collage.Point(x: (box.x + box.width / 2) / Collage.pageWidth, y: (box.y + box.height / 2) / page.height)
    return Color.clear
      .frame(width: max(44, box.width * scale), height: max(44, box.height * scale))
      .contentShape(.rect)
      .onTapGesture { isNaming.wrappedValue = true }
      .highPriorityGesture(
        DragGesture(minimumDistance: 4, coordinateSpace: .global)
          .onChanged { now in
            let from = titleFrom ?? at
            titleFrom = from
            let x = now.translation.width / scale / Collage.pageWidth, y = now.translation.height / scale / page.height
            model.change { $0.moveTitle(to: Collage.Point(x: from.x + x, y: from.y + y)) }
          }
          .onEnded { _ in titleFrom = nil }
      )
      .accessibilityElement()
      .accessibilityAddTraits(.isButton)
      .accessibilityLabel(tr(S.collage_move_title))
      .accessibilityAction { isNaming.wrappedValue = true }
      .accessibilityScrollAction { edge in
        let step = 0.04, by = switch edge {
        case .top: (0.0, step)
        case .bottom: (0.0, -step)
        case .leading: (step, 0.0)
        case .trailing: (-step, 0.0)
        }
        model.change { $0.moveTitle(to: Collage.Point(x: at.x + by.0, y: at.y + by.1)) }
      }
      .accessibilityIdentifier("collage-move-title")
      .position(x: (box.x + box.width / 2) * scale, y: (box.y + box.height / 2) * scale)
  }

  private func move(_ index: Int, _ scale: Double) -> some Gesture {
    // Measured on the page: the frame's own directions turn with it.
    DragGesture(minimumDistance: 4, coordinateSpace: .global)
      .onChanged { now in
        let x = now.translation.width - dragged.width, y = now.translation.height - dragged.height
        dragged = now.translation
        model.change { $0.drag(at: index, by: x / scale, y / scale) }
      }
      .onEnded { _ in dragged = .zero }
  }

  private func pinch(_ index: Int) -> some Gesture {
    MagnifyGesture()
      .onChanged { now in
        let from = pinchedFrom ?? model.maker.view(of: model.maker.chosen[index]).zoom
        pinchedFrom = from
        model.change { $0.zoom(at: index, to: from * now.magnification) }
      }
      .onEnded { _ in pinchedFrom = nil }
  }
}

/// What can be done with the photo in the selected frame, or what to do first.
private struct SelectedView: View {
  let model: CollageModel
  @Environment(\.strings) private var tr

  var body: some View {
    let maker = model.maker
    if let index = maker.selected {
      HStack(spacing: 14) {
        Slider(
          value: Binding { maker.view(of: maker.chosen[index]).zoom } set: { zoom in model.change { $0.zoom(at: index, to: zoom) } },
          in: 1...Collage.maxZoom
        ) { Text(tr(S.collage_zoom)) } minimumValueLabel: { Image(systemName: "minus.magnifyingglass") } maximumValueLabel: {
          Image(systemName: "plus.magnifyingglass")
        }
        .accessibilityIdentifier("collage-zoom")
        Button(tr(S.remove), systemImage: "trash") { model.change { $0.remove(at: index) } }
          .labelStyle(.iconOnly).button(.secondary, small: true).disabled(!maker.canRemove).accessibilityIdentifier("collage-remove")
      }
      .frame(minHeight: 44)
    } else {
      Text(maker.lines.isEmpty ? tr(S.collage_hint) : tr(S.collage_hint) + " " + tr(S.collage_line_hint)).font(.footnote).foregroundStyle(.secondary).multilineTextAlignment(.center).frame(minHeight: 44)
    }
  }
}

/// All the photos there are to choose from.
private struct StripView: View {
  let model: CollageModel
  @Environment(\.strings) private var tr

  var body: some View {
    let maker = model.maker
    VStack(alignment: .leading, spacing: 8) {
      Text(
        maker.selected == nil
          ? tr(S.collage_count, ["count": .number(maker.chosen.count), "total": .number(Collage.maxPhotos)]) : tr(S.collage_replace_hint)
      )
      .font(.footnote).foregroundStyle(.secondary).padding(.horizontal, 18)
      ScrollView(.horizontal, showsIndicators: false) {
        LazyHStack(spacing: 8) {
          ForEach(Array(maker.photos.enumerated()), id: \.element.id) { index, photo in cell(index, photo, maker) }
        }
        .padding(.horizontal, 18)
      }
      .frame(height: 68)
    }
  }

  private func cell(_ index: Int, _ photo: CreatePhoto, _ maker: CollageMaker) -> some View {
    let isChosen = maker.chosen.contains(photo.id)
    let isOff = maker.selected == nil && (isChosen ? !maker.canRemove : !maker.canAdd)
    return Button {
      Haptics.shared.play(.tick)
      model.change { $0.choose(photo.id) }
    } label: {
      Color(.secondarySystemFill)
        .overlay { if let image = model.small[photo.id] { Image(decorative: image, scale: 1).resizable().scaledToFill() } }
        .frame(width: 64, height: 64)
        .clipShape(.rect(cornerRadius: 10, style: .continuous))
        .overlay { if isChosen { RoundedRectangle(cornerRadius: 10, style: .continuous).strokeBorder(.tint, lineWidth: 3) } }
        .overlay(alignment: .topTrailing) {
          if isChosen {
            Image(systemName: "checkmark.circle.fill").symbolRenderingMode(.palette).foregroundStyle(.white, .tint).font(.body).padding(4)
          }
        }
        .opacity(isOff && !isChosen ? 0.4 : 1)
    }
    .buttonStyle(PressStyle())
    .disabled(isOff)
    .task { await model.loadSmall(photo) }
    .accessibilityLabel(tr(S.collage_photo_number, ["number": .number(index + 1)]))
    .accessibilityAddTraits(isChosen ? .isSelected : [])
    .accessibilityIdentifier("collage-choice-\(index)")
  }
}
#endif
