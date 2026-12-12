#if canImport(UIKit)
import CoreModel
import GalleryImages
import GalleryStrings
import SwiftUI
import UIDesign
import UIMotion
import UITimeline

extension ListSearchModel: TypingHost {
  var faces: Faces? { nil }
  var thumbs: Thumbs? { nil }
  var isActing: Bool { false }
  var panelSelected: Int { 0 }
  func clearRecents() {}
}

/// A list's search at the bottom, where the tab bar was (search spec 6.9): the same field as a search's and ✕ beside it, and,
/// after "@", the people to pick in typing's panel above it. No quick filter bar: a list is not a session.
public struct ListSearchLayer: View {
  private let model: ListSearchModel
  @Environment(\.strings) private var tr
  @Environment(\.motionPolicy) private var policy
  @Environment(\.accent) private var accent
  @Environment(ShellContext.self) private var shell

  public init(_ model: ListSearchModel) { self.model = model }

  public var body: some View {
    ZStack {
      if model.isShown, let placeholder = model.placeholder {
        VStack(spacing: 10) {
          Spacer(minLength: 0)
          if model.isTyping { panel }
          HStack(spacing: 10) {
            field(placeholder)
            SearchRoundButton(symbol: "xmark", label: tr(S.close), identifier: "search-close") { model.closeSearch() }
              .keyboardShortcut(.cancelAction)
          }
        }
        .frame(maxWidth: Approved.Selection.barWidth)
        .padding(.horizontal, 20)
        .padding(.bottom, Approved.Search.bottom)
        .transition(policy.reduced ? .opacity : .move(edge: .bottom).combined(with: .opacity))
        // Toasts stand above the field (6.7.1).
        .onAppear { shell.isSearching = true }
        .onDisappear { shell.isSearching = false }
      }
    }
    .animation(policy.move(Motion.snappy), value: model.isShown)
  }

  private func field(_ placeholder: StringKey) -> some View {
    SystemSearchField(
      text: Binding(get: { model.text }, set: { model.text = $0 }),
      isEditing: Binding(get: { model.isTyping }, set: { model.isTyping = $0 }),
      placeholder: tr(placeholder),
      tokens: model.tokens.map { token in
        FieldTokenShown(key: token.id, text: model.words(token, tr), symbol: "person.crop.circle", token: nil)
      },
      prefixes: model.hasPeople ? [(Character("@"), tr(S.people))] : [],
      accent: UIColor(accent.color),
      removeLabel: { tr(S.filter_remove_chip, ["label": .text($0)]) },
      submit: { model.submit() },
      removed: { shown in model.remove(shown.key) }
    )
    .frame(height: Approved.Search.field)
    .padding(.horizontal, 10)
    .glassEffect(.regular.tint(SearchFieldBox.glassTint).interactive(), in: .capsule)
  }

  /// "@": the people to pick, in typing's panel, between the top of the screen and the field.
  private var panel: some View {
    GeometryReader { room in
      let sections = model.sections
      VStack {
        Spacer(minLength: 0)
        if !sections.isEmpty { TypingPanel(model: model, sections: sections, room: room.size.height) }
      }
    }
    .padding(.top, Approved.Search.panelTop)
    .transition(policy.reduced ? .opacity : .move(edge: .bottom).combined(with: .opacity))
  }
}

/// Over the shell, always: a list's search, and the model told which list the shell searches and whether its page is on top.
public struct ListSearchOverlay: View {
  private let model: ListSearchModel
  private let route: Route?
  private let shown: Bool

  public init(_ model: ListSearchModel, route: Route?, shown: Bool) {
    self.model = model
    self.route = route
    self.shown = shown
  }

  private struct Followed: Equatable {
    let route: Route?
    let shown: Bool
  }

  public var body: some View {
    ListSearchLayer(model)
      .onChange(of: Followed(route: route, shown: shown), initial: true) { model.change(to: route, shown: shown) }
  }
}

/// The round glass button beside the field: ✕, or the way to hide the keyboard (search spec 6.1, 6.7).
struct SearchRoundButton: View {
  let symbol: String
  let label: String
  let identifier: String
  let action: () -> Void

  var body: some View {
    Button {
      Haptics.shared.play(.tick)
      action()
    } label: {
      Image(systemName: symbol).font(.body.weight(.semibold)).frame(width: Approved.Search.field, height: Approved.Search.field)
        .contentShape(.circle)
    }
    .buttonStyle(.plain)
    .glassEffect(.regular.interactive(), in: .circle)
    .accessibilityLabel(label)
    .accessibilityIdentifier(identifier)
  }
}
#endif
