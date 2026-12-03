#if canImport(UIKit)
import CoreAPI
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign
import UIKit

/// One part of the details, for the viewer's list. The app registers each as a section of the viewer (its ids and orders are
/// the viewer's: date 0, place 100, description 200, camera 300, file 400).
public struct DetailsPart {
  public let id: String
  public let order: Int
  public let view: @MainActor (ViewerRow, PhotoDetails?) -> AnyView
}

/// A button the viewer puts beside what it shows, such as the date (23.1).
public struct DetailsOffer {
  public let isEnabled: Bool
  /// Why it is not, aloud and beside it.
  public let note: String?
  public let perform: @MainActor () -> Void
}

extension PhotoEdits {
  /// Description replaces the viewer's own, which cannot be edited.
  public func parts() -> [DetailsPart] {
    [
      DetailsPart(id: "description", order: 200) { row, facts in AnyView(DescriptionPart(edits: self, row: row, facts: facts)) },
      DetailsPart(id: "rating", order: 250) { row, facts in AnyView(RatingPart(edits: self, row: row, facts: facts)) },
      DetailsPart(id: "tags", order: 260) { row, _ in AnyView(TagsPart(edits: self, row: row)) },
      DetailsPart(id: "text", order: 270) { row, _ in AnyView(TextPart(edits: self, row: row)) },
      DetailsPart(id: "albums", order: 450) { row, _ in AnyView(AlbumsPart(edits: self, row: row)) },
    ]
  }

  /// The pencil beside the date, for the photo's owner.
  public func dateOffer(_ row: ViewerRow, _ facts: PhotoDetails?) -> DetailsOffer? {
    let access = access(.dateTime, row)
    guard access.isOffered else { return nil }
    return DetailsOffer(isEnabled: access == .allowed, note: access == .allowed ? nil : strings(S.offline)) { [weak self] in
      guard let self else { return }
      let start = takenAtToEdit(takenAt: facts?.takenAt, zone: facts?.timeZone, createdAt: row.createdAt, here: services.here())
      present(DateSheet(edits: self, rows: [row], start: start))
    }
  }

  /// The location picker is slice 24's; until it is registered there is nothing to offer.
  public func locationOffer(_ row: ViewerRow) -> DetailsOffer? {
    let access = access(.location, row)
    guard access.isOffered, let edit = hooks.editLocation else { return nil }
    return DetailsOffer(isEnabled: access == .allowed, note: access == .allowed ? nil : strings(S.offline)) { edit([row]) }
  }

  // MARK: from a selection or the viewer's menu (23.2, 23.5)

  /// The date of a selection; Flutter opens on now when there are several.
  public func editDate(_ rows: [ViewerRow], done: @escaping @MainActor () -> Void) {
    let mine = rows.filter { access(.dateTime, $0) != .hidden }
    guard !mine.isEmpty else { return }
    let one = mine.count == 1 ? mine[0] : nil
    let now = Int64(Date().timeIntervalSince1970 * 1000)
    let start = takenAtToEdit(takenAt: nil, zone: nil, createdAt: one?.createdAt ?? now, here: services.here())
    present(DateSheet(edits: self, rows: mine, start: start, done: done))
  }

  public func addTags(_ rows: [ViewerRow], done: @escaping @MainActor () -> Void) {
    guard rows.contains(where: { access(.addTag, $0) != .hidden }) else { return }
    present(TagPicker(edits: self, rows: rows, done: done))
  }

  public func troubleshoot(_ row: ViewerRow) {
    guard let source = services.troubleshoot else { return }
    present(TroubleshootPage(source: source, ref: row.ref) { [weak self] in self?.dismiss() })
  }

  func present(_ view: some View) {
    hooks.present?(AnyView(view.environment(\.strings, strings)))
  }

  func dismiss() { hooks.dismiss?() }
}

// MARK: description

struct DescriptionPart: View {
  let edits: PhotoEdits
  let row: ViewerRow
  let facts: PhotoDetails?
  @State private var text = ""
  @FocusState private var focused: Bool
  @Environment(\.strings) private var strings

  var body: some View {
    let access = edits.access(.description, row), said = edits.description(row, facts)
    if access.isOffered || !said.isEmpty {
      Section {
        if access.isOffered {
          TextField(strings(S.exif_bottom_sheet_description), text: $text, axis: .vertical)
            .focused($focused).disabled(access != .allowed || edits.isBusy(.description(row.ref.remote ?? RemoteId(high: 0, low: 0))))
            .submitLabel(.done)
            .onSubmit { focused = false }
            .onChange(of: focused) { _, on in if !on { save(said) } }
            .accessibilityLabel(strings(S.description))
            .accessibilityValue(access == .allowed ? "" : strings(S.offline))
          if access != .allowed { Text(strings(S.offline)).font(.footnote).foregroundStyle(.secondary) }
        } else {
          Text(said).textSelection(.enabled)
        }
      }
      .onAppear { text = said }
      .onChange(of: said) { _, now in if !focused { text = now } }
    }
  }

  /// A refusal puts the text back.
  private func save(_ was: String) {
    let wanted = text
    Task {
      if !(await edits.setDescription(row, wanted, was: was)) { text = was }
    }
  }
}

// MARK: rating

struct RatingPart: View {
  let edits: PhotoEdits
  let row: ViewerRow
  let facts: PhotoDetails?
  /// As asked, until the server answers; then what it took.
  @State private var asked: Int??
  @Environment(\.strings) private var strings

  var body: some View {
    let access = edits.access(.rating, row), said = edits.rating(row, facts)
    if edits.services.preferences().ratings && row.ref.remote != nil && (access.isOffered || said != nil) {
      let shown = asked ?? said
      Section(strings(S.rating)) {
        HStack(spacing: 6) {
          ForEach(1...5, id: \.self) { n in
            Button { set(n == shown ? nil : n) } label: {
              Image(systemName: n <= (shown ?? 0) ? "star.fill" : "star").font(.title2)
                .foregroundStyle(n <= (shown ?? 0) ? AnyShapeStyle(.tint) : AnyShapeStyle(.tertiary))
            }
            .buttonStyle(.plain)
            .disabled(access != .allowed)
            .accessibilityHidden(true)
          }
          Spacer()
          if access == .allowed && shown != nil {
            Button(strings(S.rating_clear)) { set(nil) }.font(.subheadline)
          }
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(strings(S.rating))
        .accessibilityValue(
          strings(S.rating_count, ["count": .number(shown ?? 0)]) + (access == .disabled(.offline) ? ", " + strings(S.offline) : ""))
        .accessibilityAdjustableAction { direction in
          guard access == .allowed else { return }
          let now = shown ?? 0
          switch direction {
          case .increment: if now < 5 { set(now + 1) }
          case .decrement: set(now <= 1 ? nil : now - 1)
          @unknown default: break
          }
        }
        if access != .allowed && access.isOffered { Text(strings(S.offline)).font(.footnote).foregroundStyle(.secondary) }
      }
    }
  }

  private func set(_ stars: Int?) {
    asked = .some(stars)
    Task {
      await edits.setRating(row, stars)
      // Taken or put back: what the edits say now.
      asked = nil
    }
  }
}

// MARK: tags

struct TagsPart: View {
  let edits: PhotoEdits
  let row: ViewerRow
  @State private var expanded = false
  @Environment(\.strings) private var strings
  /// Collapsed, this many show; the rest behind "View more" (`tag_details.widget.dart`).
  static let collapsed = 8

  var body: some View {
    let add = edits.access(.addTag, row), remove = edits.access(.removeTag, row), tags = edits.tags(row) ?? []
    // Readers see them read-only; only who may add keeps an empty section.
    if edits.services.preferences().tags && row.ref.remote != nil && (add.isOffered || !tags.isEmpty) {
      Section(strings(S.tags)) {
        let shown = expanded ? tags : Array(tags.prefix(Self.collapsed))
        FlowLayout(spacing: 8) {
          ForEach(shown) { tag in chip(tag, remove: remove) }
        }
        if tags.count > Self.collapsed {
          Button(strings(expanded ? S.show_less : S.view_more)) { expanded.toggle() }
        }
        if add.isOffered {
          Button {
            edits.addTags([row]) {}
          } label: {
            Label(strings(S.add_tag), systemImage: "tag")
            if add != .allowed { Text(strings(S.offline)) }
          }
          .disabled(add != .allowed)
        }
      }
    }
  }

  private func chip(_ tag: PhotoTag, remove: EditAccess) -> some View {
    HStack(spacing: 4) {
      Button(tag.value) { edits.hooks.openTag?(tag) }
        .buttonStyle(.plain).lineLimit(1)
        .disabled(edits.hooks.openTag == nil)
        .accessibilityHint(edits.hooks.openTag == nil ? "" : strings(S.view_all))
      if remove == .allowed {
        Button {
          Task { await edits.removeTag(row, tag) }
        } label: {
          Image(systemName: "xmark").font(.caption2.weight(.bold))
        }
        .buttonStyle(.plain)
        .accessibilityLabel(strings(S.remove_tag))
      }
    }
    .font(.subheadline)
    .padding(.horizontal, 10)
    .padding(.vertical, 6)
    .background(Capsule().fill(.tint.opacity(0.12)))
    .overlay(Capsule().strokeBorder(.separator))
    .contextMenu { Button(strings(S.copy_to_clipboard), systemImage: "doc.on.doc") { UIPasteboard.general.string = tag.value } }
  }
}

/// Lines of chips that wrap, mirrored for right to left by SwiftUI.
struct FlowLayout: Layout {
  let spacing: CGFloat

  func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
    let width = proposal.width ?? .infinity
    var x: CGFloat = 0, y: CGFloat = 0, line: CGFloat = 0, widest: CGFloat = 0
    for s in subviews {
      let size = s.sizeThatFits(ProposedViewSize(width: width, height: nil))
      if x > 0 && x + size.width > width {
        y += line + spacing
        x = 0
        line = 0
      }
      x += size.width + spacing
      widest = max(widest, x - spacing)
      line = max(line, size.height)
    }
    return CGSize(width: width.isFinite ? width : widest, height: y + line)
  }

  func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
    var x = bounds.minX, y = bounds.minY, line: CGFloat = 0
    for s in subviews {
      let size = s.sizeThatFits(ProposedViewSize(width: bounds.width, height: nil))
      if x > bounds.minX && x + size.width > bounds.maxX {
        y += line + spacing
        x = bounds.minX
        line = 0
      }
      s.place(at: CGPoint(x: x, y: y), proposal: ProposedViewSize(size))
      x += size.width + spacing
      line = max(line, size.height)
    }
  }
}

// MARK: text in the photo (23.4)

struct TextPart: View {
  let edits: PhotoEdits
  let row: ViewerRow
  @State private var lines: [RecognizedText] = []
  @Environment(\.strings) private var strings

  var body: some View {
    Group {
      if !lines.isEmpty {
        Section(strings(S.text_recognition)) {
          Toggle(strings(S.show_text_recognition), isOn: Binding(get: { edits.showsText }, set: { edits.showsText = $0 }))
          // Selectable as one text, in reading order.
          Text(RecognizedText.readingOrder(lines).map(\.text).joined(separator: "\n")).textSelection(.enabled).font(.callout)
        }
      }
    }
    .task(id: row.ref.remote) {
      guard let id = row.ref.remote, let texts = edits.services.texts else { return lines = [] }
      lines = (try? await texts.text(in: id)) ?? []
    }
  }
}

/// The boxes of the text over the photo, in its own coordinates; the viewer zooms it with the photo.
public final class TextLayer: UIView {
  private let edits: PhotoEdits
  private let asset: RemoteId
  private var lines: [RecognizedText] = []
  private let shapes = CAShapeLayer()

  public init(_ edits: PhotoEdits, asset: RemoteId) {
    self.edits = edits
    self.asset = asset
    super.init(frame: .zero)
    isUserInteractionEnabled = false
    shapes.fillColor = UIColor.systemYellow.withAlphaComponent(0.18).cgColor
    shapes.strokeColor = UIColor.systemYellow.cgColor
    shapes.lineWidth = 1.5
    layer.addSublayer(shapes)
    follow()
    Task { [weak self] in
      guard let self, let texts = edits.services.texts else { return }
      lines = (try? await texts.text(in: asset)) ?? []
      setNeedsLayout()
      describe()
    }
  }

  required init?(coder: NSCoder) { nil }

  private func follow() {
    withObservationTracking { isHidden = !edits.showsText } onChange: { [weak self] in
      Task { @MainActor in self?.follow() }
    }
  }

  /// Each line is an element VoiceOver can read, where it is.
  private func describe() {
    accessibilityElements = RecognizedText.readingOrder(lines).map { line in
      let e = UIAccessibilityElement(accessibilityContainer: self)
      e.accessibilityLabel = line.text
      e.accessibilityTraits = .staticText
      return e
    }
    setNeedsLayout()
  }

  public override func layoutSubviews() {
    super.layoutSubviews()
    shapes.frame = bounds
    let path = UIBezierPath(), w = Double(bounds.width), h = Double(bounds.height)
    let ordered = RecognizedText.readingOrder(lines)
    for (n, line) in ordered.enumerated() {
      let corners = line.corners(inWidth: w, height: h)
      guard let first = corners.first else { continue }
      let box = UIBezierPath()
      box.move(to: CGPoint(x: first.x, y: first.y))
      for c in corners.dropFirst() { box.addLine(to: CGPoint(x: c.x, y: c.y)) }
      box.close()
      path.append(box)
      if let e = accessibilityElements?[n] as? UIAccessibilityElement {
        e.accessibilityFrameInContainerSpace = box.bounds
      }
    }
    shapes.path = path.cgPath
  }
}

// MARK: appears in

struct AlbumsPart: View {
  let edits: PhotoEdits
  let row: ViewerRow
  @State private var albums: [AlbumMention] = []
  @Environment(\.strings) private var strings

  var body: some View {
    Group {
      if !albums.isEmpty {
        Section(strings(S.appears_in)) {
          ForEach(albums) { album in
            Button { edits.hooks.openAlbum?(album) } label: {
              Label(album.name, systemImage: "rectangle.stack")
            }
            .disabled(edits.hooks.openAlbum == nil)
          }
        }
      }
    }
    .task(id: row.ref.remote) {
      guard let id = row.ref.remote, !edits.services.isOffline() else { return albums = [] }
      let read = (try? await edits.services.server.albums(with: id)) ?? []
      albums = read.sorted { $0.name.localizedStandardCompare($1.name) == .orderedAscending }
    }
  }
}
#endif
