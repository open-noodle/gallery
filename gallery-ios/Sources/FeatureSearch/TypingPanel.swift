#if canImport(UIKit)
import CoreModel
import GalleryImages
import GalleryStrings
import SwiftUI
import UIDesign
import UIMotion
import UITimeline

/// What the typing panel's rows ask of what holds them: the open search (6.7), or a list's search, whose "@" lists people the
/// same way (6.9).
@MainActor protocol TypingHost: AnyObject {
  @discardableResult func perform(_ effect: TypingEffect) -> Task<Void, Never>?
  /// Pictures of faces and of covers; without them a row draws a symbol or a colour.
  var faces: Faces? { get }
  var thumbs: Thumbs? { get }
  /// Photos are being put somewhere: the panel waits.
  var isActing: Bool { get }
  /// The photos selected, for a row's "+ N".
  var panelSelected: Int { get }
  func clearRecents()
}

extension SearchSessionModel: TypingHost {
  var isActing: Bool { typing.isActing }
  var panelSelected: Int { typingContext?.selected ?? 0 }
  func clearRecents() { typing.clearRecents() }
}

/// The typing panel (search spec 6.7): a glass surface above the field, with no dim behind it, drawing the sections the
/// registered sources give, in their order. It names no source: each section is drawn by its style, each row by its icon.
struct TypingPanel: View {
  let model: any TypingHost
  let sections: [TypingSection]
  /// The panel's room, between the count above and the field below.
  let room: CGFloat
  @State private var height: CGFloat = 0
  /// Of the section below the list.
  @State private var pinnedHeight: CGFloat = 0
  @Environment(\.strings) private var tr
  @Environment(\.motionPolicy) private var policy

  /// The row Return runs, which is always in view (6.7): "Photos that look like" comes last and was often below the panel's
  /// edge, out of sight of the hint that says Return runs it.
  private var returnRow: String? { sections.lazy.flatMap(\.items).first { $0.isReturn }.map { Self.rowId($0) } }

  static func rowId(_ item: TypingItem) -> String { "row:\(item.id)" }

  /// What decides where the return row stands: the list, and the panel's height.
  private struct Placing: Equatable {
    let sections: [TypingSection]
    let height: CGFloat
    let room: CGFloat
  }

  /// The last section, where it holds the row Return runs ("Photos that look like", always last): it stands below the list,
  /// in a fixed place, rather than under the panel's edge.
  private var pinned: TypingSection? {
    sections.last.flatMap { $0.style == .list && $0.items.contains(where: \.isReturn) && sections.count > 1 ? $0 : nil }
  }

  var body: some View {
    let pinned = pinned
    let listed = pinned == nil ? sections : Array(sections.dropLast())
    VStack(spacing: 0) {
      ScrollViewReader { proxy in
        ScrollView {
          VStack(alignment: .leading, spacing: 6) {
            ForEach(listed) { section($0) }
          }
          .padding(12)
          .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { height = $0 }
        }
        .onChange(of: Placing(sections: sections, height: height, room: room), initial: true) {
          // A row Return runs in the list (an exact name): the least scroll that shows all of it, none while it is in view.
          guard pinned == nil, let returnRow else { return }
          DispatchQueue.main.async { proxy.scrollTo(returnRow) }
        }
      }
      .scrollDismissesKeyboard(.never)
      .scrollBounceBehavior(.basedOnSize)
      .frame(height: min(max(height, 1), max(room - (pinned == nil ? 0 : pinnedHeight), 1)))
      if let pinned {
        VStack(alignment: .leading, spacing: 6) { section(pinned) }
          .padding([.horizontal, .bottom], 12)
          .padding(.top, 6)
          .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { pinnedHeight = $0 }
      }
    }
    .glassEffect(.regular, in: .rect(cornerRadius: Corner.large))
    .disabled(model.isActing)
    .animation(policy.fade(Motion.quick), value: sections.map(\.id))
    .accessibilityElement(children: .contain)
    .accessibilityIdentifier("search-typing")
  }

  @ViewBuilder private func section(_ section: TypingSection) -> some View {
    header(section)
    switch section.style {
    case .card: ForEach(section.items) { TopHitCard(model: model, item: $0) }
    case .list: group(section)
    case .form: ForEach(section.items) { NewAlbumCard(model: model, item: $0) }
    }
  }

  @ViewBuilder private func header(_ section: TypingSection) -> some View {
    if let title = section.title {
      HStack {
        if section.canClose {
          // A picker's way back to the list ("‹ Add 12 photos to", 6.7.1).
          Button {
            Haptics.shared.play(.tick)
            model.perform(.closePanel)
          } label: {
            Label(SearchWords.typing(title, tr), systemImage: "chevron.backward")
              .font(.subheadline.weight(.semibold)).foregroundStyle(.primary).frame(minHeight: 32).contentShape(.rect)
          }
          .buttonStyle(.plain)
          .accessibilityLabel(tr(S.back))
          .accessibilityValue(SearchWords.typing(title, tr))
          .accessibilityIdentifier("search-panel-back")
        } else {
          Text(SearchWords.typing(title, tr)).font(.footnote.weight(.semibold)).foregroundStyle(.secondary)
            .accessibilityAddTraits(.isHeader)
        }
        Spacer(minLength: 0)
        if section.canClose, model.isActing { ProgressView().controlSize(.small) }
        if section.canClear {
          Button(tr(S.clear)) { model.clearRecents() }
            .font(.footnote.weight(.semibold)).buttonStyle(.plain).foregroundStyle(.tint)
            .accessibilityIdentifier("search-recent-clear")
        }
      }
      .padding(.horizontal, 6).padding(.top, 6)
    }
  }

  private func group(_ section: TypingSection) -> some View {
    VStack(spacing: 0) {
      ForEach(Array(section.items.enumerated()), id: \.element.id) { at, item in
        TypingRow(model: model, item: item, last: at == section.items.count - 1).id(Self.rowId(item))
      }
    }
    .background(.background.secondary, in: .rect(cornerRadius: Corner.medium))
  }
}

/// One row: the Library's rows (icon, title, secondary count), or an album's or space's cover and name as `AlbumRow` draws
/// them. The row Return runs shows the return key.
struct TypingRow: View {
  let model: any TypingHost
  let item: TypingItem
  let last: Bool
  @Environment(\.strings) private var tr

  var body: some View {
    HStack(spacing: 8) {
      Button {
        if let effect = item.primary {
          Haptics.shared.play(.tick)
          model.perform(effect)
        }
      } label: {
        HStack(spacing: 14) {
          TypingIconView(model: model, icon: item.icon)
          VStack(alignment: .leading, spacing: 1) {
            Text(SearchWords.typing(item.title, tr)).font(.body).foregroundStyle(item.isDestructive ? AnyShapeStyle(.red) : AnyShapeStyle(.primary))
              .lineLimit(2)
            if let subtitle = item.subtitle {
              Text(SearchWords.typing(subtitle, tr)).font(.footnote).foregroundStyle(.secondary).lineLimit(1)
            }
          }
          Spacer(minLength: 8)
          if item.isChosen {
            Image(systemName: "checkmark").font(.footnote.weight(.semibold)).foregroundStyle(.tint).accessibilityHidden(true)
          }
          if let count = item.count {
            Text(SearchWords.number(count, tr)).font(.callout).foregroundStyle(.secondary).monospacedDigit()
          }
          if item.isReturn {
            Image(systemName: "return").font(.footnote.weight(.semibold)).foregroundStyle(.secondary)
              .flipsForRightToLeftLayoutDirection(true)
              .accessibilityHidden(true)
          }
        }
        .frame(minHeight: 50).contentShape(.rect)
      }
      .buttonStyle(.plain)
      .disabled(item.primary == nil)
      .opacity(item.isGreyed ? 0.4 : 1)
      .accessibilityElement(children: .combine)
      .accessibilityHint(item.isReturn ? tr(S.search_return_hint) : "")
      .accessibilityAddTraits(item.isChosen ? .isSelected : [])
      .accessibilityIdentifier("typing-\(item.id)")
      if let add = item.secondary.first, case let n = model.panelSelected, n > 0 {
        // "+ N": the selection straight into it (6.7).
        Button {
          Haptics.shared.play(.tick)
          model.perform(add)
        } label: {
          Text("+ \(SearchWords.number(n, tr))").font(.footnote.weight(.semibold)).monospacedDigit()
            .padding(.horizontal, 10).padding(.vertical, 5).frame(minHeight: 32)
            .background(.tint.opacity(0.15), in: .capsule).foregroundStyle(.tint).contentShape(.capsule)
        }
        .buttonStyle(.plain)
        .accessibilityLabel(tr(S.search_add_count, ["count": .number(n)]))
        .accessibilityIdentifier("typing-add-\(item.id)")
      }
    }
    .padding(.horizontal, 14).padding(.vertical, 6)
    .overlay(alignment: .bottom) { if !last { Divider().padding(.leading, 56) } }
  }
}

/// The top hit (6.7): an album's or space's cover, name, kind and count, with Search in it, and Add N with photos selected.
/// On the page it names it says you are searching here.
struct TopHitCard: View {
  let model: any TypingHost
  let item: TypingItem
  @Environment(\.strings) private var tr

  var body: some View {
    VStack(alignment: .leading, spacing: 12) {
      HStack(spacing: 14) {
        TypingIconView(model: model, icon: item.icon, side: 56)
        VStack(alignment: .leading, spacing: 2) {
          Text(SearchWords.typing(item.title, tr)).font(.headline).lineLimit(2)
          if let subtitle = item.subtitle {
            Text(SearchWords.typing(subtitle, tr)).font(.footnote).foregroundStyle(.secondary)
          }
        }
        Spacer(minLength: 0)
      }
      .accessibilityElement(children: .combine)
      if item.isHere {
        Text(tr(S.search_searching_here)).font(.subheadline).foregroundStyle(.secondary)
          .accessibilityIdentifier("search-top-hit-here")
      } else {
        HStack(spacing: 10) {
          Button {
            if let effect = item.primary { model.perform(effect) }
          } label: {
            Label(tr(S.search_in_it), systemImage: "magnifyingglass").frame(maxWidth: .infinity)
          }
          .button(.main, small: true)
          .disabled(item.primary == nil)
          .accessibilityIdentifier("search-top-hit")
          if let add = item.secondary.first, case let n = model.panelSelected, n > 0 {
            // "Add N": the selection straight into it.
            Button {
              Haptics.shared.play(.tick)
              model.perform(add)
            } label: {
              Label(tr(S.search_add_count, ["count": .number(n)]), systemImage: "plus")
            }
            .button(.secondary, small: true)
            .accessibilityIdentifier("search-top-hit-add")
          }
        }
      }
    }
    .padding(14)
    .background(.background.secondary, in: .rect(cornerRadius: Corner.large))
    .accessibilityElement(children: .contain)
    .accessibilityIdentifier("typing-\(item.id)")
  }
}

/// The new album (6.7.1): the typed text as its name, "with N photos", and Create, as `NewAlbumSheet` asks for it.
struct NewAlbumCard: View {
  let model: any TypingHost
  let item: TypingItem
  @Environment(\.strings) private var tr

  var body: some View {
    VStack(spacing: 6) {
      Text(SearchWords.typing(item.title, tr)).font(.title3.weight(.semibold)).lineLimit(2)
        .foregroundStyle(item.primary == nil ? AnyShapeStyle(.secondary) : AnyShapeStyle(.primary))
        .multilineTextAlignment(.center)
        .accessibilityIdentifier("search-new-album-name")
      if let subtitle = item.subtitle {
        Text(SearchWords.typing(subtitle, tr)).font(.footnote).foregroundStyle(.secondary)
      }
      Button {
        if let effect = item.primary {
          Haptics.shared.play(.tick)
          model.perform(effect)
        }
      } label: {
        HStack {
          if model.isActing { ProgressView().controlSize(.small) }
          Text(tr(S.create))
        }
        .frame(maxWidth: .infinity)
      }
      .button(.main)
      .disabled(item.primary == nil || model.isActing)
      .padding(.top, 6)
      .accessibilityIdentifier("search-create-album")
    }
    .frame(maxWidth: .infinity)
    .padding(14)
    .background(.background.secondary, in: .rect(cornerRadius: Corner.large))
    .accessibilityElement(children: .contain)
  }
}

/// A row's picture: a tinted symbol, a face, or a cover.
struct TypingIconView: View {
  let model: any TypingHost
  let icon: TypingIcon
  var side: CGFloat = 28

  var body: some View {
    switch icon {
    case let .symbol(name):
      Image(systemName: name).font(.body.weight(.medium)).foregroundStyle(.tint).frame(width: side, height: side)
        .accessibilityHidden(true)
    case let .face(profile, isPet):
      FaceCircle(model: model, profile: profile, isPet: isPet, side: side)
    case let .cover(key, color, isSpace):
      Group {
        if let thumbs = model.thumbs {
          PhotoCover(thumbs, key, color: color)
        } else {
          ZStack {
            Color(rgb: color == 0 ? 0x777777 : color).opacity(0.25)
            Image(systemName: isSpace ? "person.2" : "rectangle.stack").foregroundStyle(.tint)
          }
        }
      }
      .frame(width: side, height: side)
      .clipShape(.rect(cornerRadius: side > 40 ? Corner.medium : Corner.small, style: .continuous))
      .accessibilityHidden(true)
    }
  }
}

/// The row above the keyboard (6.7): each registered prefix, "@ People · # Tags · / Albums · > Actions"; a tap puts it in front
/// of what is typed, since the keyboard keeps these symbols behind "123".
final class PrefixRow: UIInputView {
  private let stack = UIStackView()
  var tapped: (Character) -> Void = { _ in }

  init(_ prefixes: [(Character, String)], accent: UIColor) {
    super.init(frame: CGRect(x: 0, y: 0, width: 320, height: 46), inputViewStyle: .keyboard)
    allowsSelfSizing = true
    // The keyboard floats on glass: the row is a glass capsule of its own above it, never letters over the photos.
    let glass = UIVisualEffectView(effect: UIAccessibility.isReduceTransparencyEnabled ? nil : UIGlassEffect())
    if UIAccessibility.isReduceTransparencyEnabled { glass.backgroundColor = .secondarySystemBackground }
    glass.cornerConfiguration = .capsule()
    glass.clipsToBounds = true
    glass.translatesAutoresizingMaskIntoConstraints = false
    addSubview(glass)
    NSLayoutConstraint.activate([
      glass.leadingAnchor.constraint(equalTo: leadingAnchor, constant: 8),
      glass.trailingAnchor.constraint(equalTo: trailingAnchor, constant: -8),
      glass.topAnchor.constraint(equalTo: topAnchor, constant: 2),
      glass.bottomAnchor.constraint(equalTo: bottomAnchor, constant: -4),
    ])
    backgroundColor = .clear
    stack.axis = .horizontal
    stack.distribution = .fillEqually
    stack.translatesAutoresizingMaskIntoConstraints = false
    addSubview(stack)
    NSLayoutConstraint.activate([
      stack.leadingAnchor.constraint(equalTo: layoutMarginsGuide.leadingAnchor),
      stack.trailingAnchor.constraint(equalTo: layoutMarginsGuide.trailingAnchor),
      stack.topAnchor.constraint(equalTo: topAnchor, constant: 2),
      stack.bottomAnchor.constraint(equalTo: bottomAnchor, constant: -2),
      stack.heightAnchor.constraint(greaterThanOrEqualToConstant: 42),
    ])
    // The row is as tall as the keyboard's own bar: at accessibility text sizes the names would not fit four across, so the
    // prefixes stand alone, larger, and VoiceOver still reads their names.
    let large = UITraitCollection.current.preferredContentSizeCategory.isAccessibilityCategory
    let font = UIFontMetrics(forTextStyle: .subheadline).scaledFont(
      for: UIFont.systemFont(ofSize: UIFont.preferredFont(forTextStyle: .subheadline, compatibleWith: .init(preferredContentSizeCategory: .large)).pointSize, weight: .medium),
      maximumPointSize: 20)
    for (char, label) in prefixes {
      var config = UIButton.Configuration.plain()
      var title = AttributedString(large ? "\(char)" : "\(char) ")
      title.font = UIFont.systemFont(ofSize: font.pointSize + (large ? 6 : 2), weight: .bold)
      title.foregroundColor = accent
      var name = AttributedString(large ? "" : label)
      name.font = font
      name.foregroundColor = UIColor.label
      config.attributedTitle = title + name
      config.titleLineBreakMode = .byTruncatingTail
      let button = UIButton(configuration: config, primaryAction: UIAction { [weak self] _ in self?.tapped(char) })
      button.accessibilityLabel = "\(char) \(label)"
      button.accessibilityIdentifier = "search-prefix-\(char)"
      stack.addArrangedSubview(button)
    }
  }

  required init?(coder: NSCoder) { nil }
}
#endif
