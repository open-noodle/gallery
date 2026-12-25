#if canImport(UIKit)
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign
import UIMotion

/// The collage maker: the page, the photos to choose from, and how it looks.
public struct CollageScreen: View {
  @State private var model: CollageModel?
  private let close: (() -> Void)?
  @Environment(\.strings) private var tr
  @Environment(\.horizontalSizeClass) private var width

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
        ScrollView {
          if width == .regular {
            HStack(alignment: .top, spacing: 32) {
              VStack(spacing: 18) { page(model) }
              DesignView(model: model).frame(width: 320)
            }
            .padding(24)
          } else {
            VStack(spacing: 22) {
              page(model)
              DesignView(model: model)
            }
            .padding(.vertical, 12)
          }
        }
        .scrollDismissesKeyboard(.interactively)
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
    SavedNotice(saving: model.saving).padding(.horizontal, 18)
    PageView(model: model).padding(.horizontal, 18)
    SelectedView(model: model).padding(.horizontal, 18)
    StripView(model: model)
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

/// The page itself. A frame is tapped to select its photo, which is then dragged and pinched in it.
private struct PageView: View {
  let model: CollageModel
  @State private var dragged = CGSize.zero
  @State private var pinchedFrom: Double?
  @Environment(\.strings) private var tr

  var body: some View {
    let maker = model.maker, frames = maker.frames
    // Read here: what the canvas draws with is not watched.
    let pictures = maker.chosen.map { model.pictures[$0] }, views = maker.chosen.map(maker.view)
    GeometryReader { place in
      let scale = place.size.width / Collage.pageWidth
      ZStack(alignment: .topLeading) {
        Canvas { context, size in
          context.withCGContext { context in
            let drawing = CollageDrawing(maker.design, frames, width: size.width)
            drawing.begin(context, shadowDown: 1)
            for index in frames.indices { drawing.photo(context, at: index, pictures[index], views[index]) }
            drawing.end(context)
          }
        }
        .accessibilityHidden(true)
        ForEach(frames.indices, id: \.self) { index in
          spot(index, frames[index], scale, isSelected: maker.selected == index)
        }
      }
    }
    .aspectRatio(maker.design.ratio, contentMode: .fit)
    .clipShape(.rect(cornerRadius: 4))
    .shadow(color: .black.opacity(0.2), radius: 14, y: 5)
    .frame(maxHeight: 620)
  }

  private func spot(_ index: Int, _ frame: Collage.Frame, _ scale: Double, isSelected: Bool) -> some View {
    let box = frame.box, shape = frame.isRound ? AnyShape(.circle) : AnyShape(.rect(cornerRadius: 3))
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
      Text(tr(S.collage_hint)).font(.footnote).foregroundStyle(.secondary).multilineTextAlignment(.center).frame(minHeight: 44)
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
      StripPicture(image: model.small[photo.id], isChosen: isChosen).opacity(isOff && !isChosen ? 0.4 : 1)
    }
    .buttonStyle(PressStyle())
    .disabled(isOff)
    .task { await model.loadSmall(photo) }
    .accessibilityLabel(tr(S.collage_photo_number, ["number": .number(index + 1)]))
    .accessibilityAddTraits(isChosen ? .isSelected : [])
    .accessibilityIdentifier("collage-choice-\(index)")
  }
}

/// A photo in a strip, ticked when it is in what is made.
struct StripPicture: View {
  let image: CGImage?, isChosen: Bool

  var body: some View {
    Color(.secondarySystemFill)
      .overlay { if let image { Image(decorative: image, scale: 1).resizable().scaledToFill() } }
      .frame(width: 64, height: 64)
      .clipShape(.rect(cornerRadius: 10, style: .continuous))
      .overlay { if isChosen { RoundedRectangle(cornerRadius: 10, style: .continuous).strokeBorder(.tint, lineWidth: 3) } }
      .overlay(alignment: .topTrailing) {
        if isChosen {
          Image(systemName: "checkmark.circle.fill").symbolRenderingMode(.palette).foregroundStyle(.white, .tint).font(.body).padding(4)
        }
      }
  }
}

/// Layout, shape, background, spacing, corners and title.
private struct DesignView: View {
  let model: CollageModel
  @Environment(\.strings) private var tr

  var body: some View {
    let design = model.maker.design
    VStack(alignment: .leading, spacing: 22) {
      section(S.collage_layout) {
        ForEach(Array(Collage.Layout.allCases.enumerated()), id: \.element) { index, layout in
          chip(isOn: design.layout == layout, tr(S.collage_layout_number, ["number": .number(index + 1)]), "collage-layout-\(layout.rawValue)") {
            model.change { $0.setLayout(layout) }
          } label: {
            LayoutPicture(layout: layout, count: model.maker.chosen.count, page: design.page)
          }
        }
      }
      section(S.collage_shape) {
        ForEach(Collage.shapes, id: \.label) { shape in
          chip(isOn: design.ratio == shape.ratio, shape.label, "collage-shape-\(shape.label)") {
            model.change { $0.design.ratio = shape.ratio }
          } label: {
            VStack(spacing: 5) {
              RoundedRectangle(cornerRadius: 3).stroke(lineWidth: 2).aspectRatio(shape.ratio, contentMode: .fit).frame(width: 26, height: 26)
              Text(shape.label).font(.caption2.monospacedDigit())
            }
          }
        }
      }
      section(S.collage_background) {
        ForEach(Array(Collage.backgrounds.enumerated()), id: \.element) { index, background in
          Button { model.change { $0.design.background = background } } label: {
            Circle().fill(Color(cgColor: CollageDrawing.color(background)))
              .overlay { Circle().strokeBorder(.separator) }
              .frame(width: 34, height: 34)
              .padding(5)
              .overlay { if design.background == background { Circle().strokeBorder(.tint, lineWidth: 3) } }
          }
          .buttonStyle(PressStyle())
          .accessibilityLabel(tr(S.collage_background_number, ["number": .number(index + 1)]))
          .accessibilityAddTraits(design.background == background ? .isSelected : [])
          .accessibilityIdentifier("collage-background-\(index)")
        }
      }
      slider(S.collage_spacing, 40, design.gap) { gap in model.change { $0.design.gap = gap } }
      slider(S.collage_corners, 80, design.corners) { corners in model.change { $0.design.corners = corners } }
      VStack(alignment: .leading, spacing: 8) {
        Text(tr(S.collage_title)).font(.headline).accessibilityHidden(true)
        TextField(tr(S.collage_title), text: Binding { design.title } set: { title in model.change { $0.design.title = String(title.prefix(80)) } })
          .submitLabel(.done)
          .padding(.horizontal, 14).padding(.vertical, 12)
          .background(.fill.tertiary, in: .rect(cornerRadius: 14))
          .accessibilityIdentifier("collage-title")
      }
      .padding(.horizontal, 18)
    }
  }

  private func section(_ title: StringKey, @ViewBuilder _ content: () -> some View) -> some View {
    VStack(alignment: .leading, spacing: 8) {
      Text(tr(title)).font(.headline).padding(.horizontal, 18).accessibilityAddTraits(.isHeader)
      ScrollView(.horizontal, showsIndicators: false) { HStack(spacing: 10) { content() }.padding(.horizontal, 18) }
    }
  }

  private func chip(
    isOn: Bool, _ label: String, _ id: String, action: @escaping () -> Void, @ViewBuilder label picture: () -> some View
  ) -> some View {
    Button {
      Haptics.shared.play(.tick)
      action()
    } label: {
      picture()
        .foregroundStyle(.primary)
        .frame(width: 62, height: 62)
        .background(.fill.tertiary, in: .rect(cornerRadius: 12))
        .overlay { if isOn { RoundedRectangle(cornerRadius: 12).strokeBorder(.tint, lineWidth: 3) } }
    }
    .buttonStyle(PressStyle())
    .accessibilityElement(children: .ignore)
    .accessibilityLabel(label)
    .accessibilityAddTraits(isOn ? [.isButton, .isSelected] : .isButton)
    .accessibilityIdentifier(id)
  }

  private func slider(_ title: StringKey, _ end: Double, _ value: Double, _ set: @escaping (Double) -> Void) -> some View {
    VStack(alignment: .leading, spacing: 4) {
      Text(tr(title)).font(.headline).accessibilityHidden(true)
      Slider(value: Binding { value } set: { set($0) }, in: 0...end) { Text(tr(title)) }
    }
    .padding(.horizontal, 18)
  }
}

private struct LayoutPicture: View {
  let layout: Collage.Layout, count: Int, page: Collage.Page

  var body: some View {
    var wide = page
    wide.gap = 30
    let frames = Collage.frames(layout, count: count, page: wide)
    return Canvas { context, size in
      let scale = size.width / Collage.pageWidth
      for frame in frames {
        var turned = context
        turned.translateBy(x: (frame.box.x + frame.box.width / 2) * scale, y: (frame.box.y + frame.box.height / 2) * scale)
        turned.rotate(by: .degrees(frame.turn))
        let box = CGRect(
          x: -frame.box.width * scale / 2, y: -frame.box.height * scale / 2, width: frame.box.width * scale, height: frame.box.height * scale)
        turned.fill(frame.isRound ? Path(ellipseIn: box) : Path(roundedRect: box, cornerRadius: 1.5), with: .foreground)
      }
    }
    .aspectRatio(page.ratio, contentMode: .fit)
    .frame(maxWidth: 46, maxHeight: 46)
    .opacity(0.7)
  }
}
#endif
