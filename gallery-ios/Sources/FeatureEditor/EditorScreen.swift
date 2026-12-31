#if canImport(UIKit)
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign
import UIMotion

/// The editor, built from system parts: a bar with Cancel and Save, the photo, and the tools under it. The app shows it
/// full screen; it closes itself through `model.onClose`.
public struct EditorScreen: View {
  @State private var model: EditorModel
  @Environment(\.strings) private var tr
  /// The panel's height as it opens, and pulled up.
  @State private var panel: CGFloat = 272
  @State private var tall: CGFloat = 440
  @State private var isUp = false
  /// Its height under a finger.
  @State private var pulled: CGFloat?
  @State private var isAtTop = true
  @Environment(\.motionPolicy) private var policy
  @FocusState private var isTyping: Bool
  @Environment(\.verticalSizeClass) private var height

  public init(_ model: EditorModel) { _model = State(initialValue: model) }

  public var body: some View {
    NavigationStack {
      content
        .navigationTitle(tr(S.edit))
        .inlineTitle()
        .toolbar { bar }
        .toolbarBackground(.visible, for: .navigationBar)
    }
    // Photos are judged on black, as in Flutter's editor; a presented controller does not take the preference alone.
    .environment(\.colorScheme, .dark)
    .preferredColorScheme(.dark)
    .interactiveDismissDisabled(model.hasChanges || model.isSaving)
    .confirmationDialog(tr(S.editor_discard_edits_title), isPresented: $model.asksToDiscard, titleVisibility: .visible) {
      Button(tr(S.editor_discard_edits_confirm), role: .destructive) { model.discard() }
      Button(tr(S.cancel), role: .cancel) {}
    } message: {
      Text(tr(S.editor_discard_edits_prompt))
    }
    .task { if model.phase == .loading { await model.load() } }
  }

  @ToolbarContentBuilder private var bar: some ToolbarContent {
    if model.phase == .ready {
      ToolbarItem(placement: .principal) { StepButtons(model: model) }
    }
    ToolbarItem(placement: .cancellationAction) {
      Button(tr(S.cancel), systemImage: "xmark", role: .cancel) { model.close() }
        .disabled(model.isSaving)
        .keyboardShortcut(.cancelAction)
        .accessibilityIdentifier("editor-cancel")
    }
    if model.phase == .ready, !model.isSaving {
      ToolbarItem(placement: .topBarTrailing) {
        Menu(tr(S.more), systemImage: "ellipsis") {
          if model.offersCopy, !model.needsServer {
            Button(tr(S.editor_save_copy), systemImage: "plus.square.on.square") { Task { await model.saveCopy() } }
              .disabled(!model.canSaveCopy)
              .accessibilityIdentifier("editor-save-copy")
          }
          // Undo brings it all back.
          Button(
            tr(model.tool == .trim ? S.editor_trim_reset_to_full_duration : S.editor_reset_all_changes), systemImage: "arrow.counterclockwise",
            role: .destructive
          ) { model.reset() }
            .disabled(!model.canReset)
            .accessibilityIdentifier("editor-reset")
        }
        .accessibilityIdentifier("editor-more")
      }
    }
    ToolbarItem(placement: .confirmationAction) {
      if model.isSaving {
        ProgressView().accessibilityLabel(tr(S.editor_saving))
      } else if model.needsServer {
        // Nothing is queued: it says why it cannot save.
        Text(tr(S.offline)).foregroundStyle(.secondary).accessibilityIdentifier("editor-offline")
      } else {
        Button(tr(S.save), role: .confirm) { Task { await model.save() } }
          .disabled(!model.canSave)
          .keyboardShortcut(.defaultAction)
          .accessibilityIdentifier("editor-save")
      }
    }
  }

  @ViewBuilder private var content: some View {
    switch model.phase {
    case .loading:
      ProgressView().frame(maxWidth: .infinity, maxHeight: .infinity).background(Color.black)
    case .failed:
      ContentUnavailableView {
        Label(tr(S.errors_failed_to_load_asset), systemImage: "exclamationmark.triangle")
      } actions: {
        Button(tr(S.retry)) { Task { await model.load() } }.button(.secondary).accessibilityIdentifier("editor-retry")
      }
      .background(Color.black)
    case let .unsupported(why):
      ContentUnavailableView(tr(why), systemImage: "slider.horizontal.3").background(Color.black)
    case .ready:
      ready
    }
  }

  /// A phone on its side: the tools lie beside the photo, which would have no room above them.
  private var isLow: Bool { height == .compact }

  private var ready: some View {
    let takesItsOwn = model.tool == .trim || isTyping
    return (isLow ? AnyLayout(HStackLayout(spacing: 0)) : AnyLayout(VStackLayout(spacing: 0))) {
      Group {
        if model.tool == .trim { TrimPreview(model: model) } else { CropStage(model: model) }
      }
      .frame(maxWidth: .infinity, maxHeight: .infinity)
      .background(Color.black)
      .disabled(model.isSaving)
      tools
        .frame(width: isLow ? 360 : nil, height: isLow || takesItsOwn ? nil : pulled ?? (isUp ? tall : panel))
        .fixedSize(horizontal: false, vertical: !isLow && takesItsOwn)
        .frame(maxHeight: isLow ? .infinity : nil, alignment: .top)
        .background(.bar)
    }
    // One height for every tool, so that the photo stays where it is; what does not fit scrolls.
    .onGeometryChange(for: [CGFloat].self) { [isLow] in
      let height = $0.size.height, around = $0.safeAreaInsets.top + $0.safeAreaInsets.bottom
      if isLow { return [height, height] }
      let low = min(max(height * 0.38, 200), 272)
      // As high as the details of a photo in the viewer.
      return [low, max((height + around) * Approved.Viewer.panel - $0.safeAreaInsets.bottom, low)]
    } action: { if !isTyping { (panel, tall) = ($0[0], $0[1]) } }
  }

  /// The panel can be pulled up, as the details of a photo can: the photo gets smaller above it and stays whole.
  private var canPull: Bool { !isLow && !isTyping && !model.isSaving && model.tool != .trim && !(model.tool == .markup && model.markup.isSigning) }

  private func pull(_ on: Bool) {
    withAnimation(policy.move(Motion.photo)) { (isUp, pulled) = (on, nil) }
  }

  private func pulled(_ state: UIGestureRecognizer.State, _ way: CGFloat, _ speed: CGFloat) {
    let start = isUp ? tall : panel, over = max(tall - panel, 1)
    let share = (start - way - panel) / over, was = ((pulled ?? start) - panel) / over, at = Approved.Viewer.detailsAt
    switch state {
    case .began, .changed:
      pulled = panel + min(max(share, 0), 1) * over
      if (was < at) != (share < at) { model.services.feel(.threshold) }
    case .ended: pull(speed < -Approved.Viewer.detailsSpeed || (share > at && speed < Approved.Viewer.detailsSpeed))
    default: pull(isUp)
    }
  }

  private var handle: some View {
    Button { pull(!isUp) } label: {
      Capsule().fill(.tertiary).frame(width: 36, height: 5).frame(maxWidth: .infinity).frame(height: 18).contentShape(Rectangle())
    }
    .buttonStyle(.plain)
    .accessibilityLabel(tr(isUp ? S.collapse : S.expand))
    .accessibilityIdentifier("editor-handle")
  }

  /// The tabs stay in sight above what scrolls. The keyboard, and a finger that signs, leave no room for them.
  private var tools: some View {
    VStack(spacing: 0) {
      if canPull { handle }
      if imageTools.count > 1, !isTyping, !(model.tool == .markup && model.markup.isSigning) {
        Group {
          if imageTools.count > 4 {
            tabs
          } else {
            Picker(tr(S.editor), selection: $model.tool) {
              ForEach(imageTools, id: \.self) { tool in Text(tr(title(tool))).tag(tool) }
            }
            .pickerStyle(.segmented)
            .accessibilityIdentifier("editor-tools")
          }
        }
        .padding(.horizontal, 20)
        .padding(.top, canPull ? 0 : 12)
        .frame(maxWidth: 640)
        .frame(maxWidth: .infinity)
      }
      ScrollView {
        VStack(spacing: 16) {
          if !isTyping {
            if model.hasUnknownEdits { Notice(tr(S.editor_unknown_edits), .note) }
            if !model.notes.isEmpty, !model.hidesNotes {
              ShortNote(short: tr(S.editor_device_short_note), whole: model.notes.map { tr($0) }.joined(separator: " ")) { model.hidesNotes = true }
            }
          }
          switch model.tool {
          case .looks: LooksControls(model: model)
          case .transform: CropControls(model: model)
          case .adjust: AdjustControls(model: model)
          case .portrait: PortraitControls(model: model)
          case .markup: MarkupControls(model: model, isTyping: $isTyping, room: panel)
          case .trim: TrimControls(model: model)
          }
        }
        .padding(.horizontal, 20)
        .padding(.vertical, 12)
        .frame(maxWidth: 640)
        .frame(maxWidth: .infinity)
      }
      .scrollBounceBehavior(.basedOnSize)
      .onScrollGeometryChange(for: Bool.self) { $0.contentOffset.y + $0.contentInsets.top <= 1 } action: { isAtTop = $1 }
      // A finger that signs does not scroll.
      .scrollDisabled(model.tool == .markup && model.markup.isSigning)
    }
    .contentShape(Rectangle())
    .gesture(PanelPull(isOn: canPull, isUp: isUp, isAtTop: isAtTop, moved: pulled))
    .disabled(model.isSaving)
  }

  private var imageTools: [EditorTool] {
    let all: [EditorTool] = model.support.looks ? [.looks, .adjust, .portrait, .markup, .transform] : [.transform, .adjust, .markup]
    return all.filter { model.tools[$0, default: .hidden] != .hidden }
  }

  /// Five names do not fit beside each other on a phone, least of all in German, so they scroll.
  private var tabs: some View {
    ScrollViewReader { row in
      ScrollView(.horizontal, showsIndicators: false) {
        HStack(spacing: 8) {
          ForEach(imageTools, id: \.self) { tool in
            let isOn = model.tool == tool
            Button { model.tool = tool } label: {
              Text(tr(title(tool))).font(.subheadline.weight(isOn ? .semibold : .medium)).padding(.horizontal, 14).frame(minHeight: 36)
                .background(Color.white.opacity(isOn ? 0.28 : 0.08), in: .capsule)
            }
            .buttonStyle(.plain)
            .accessibilityAddTraits(isOn ? .isSelected : [])
            .accessibilityIdentifier("editor-tab-\(tool.rawValue)")
          }
        }
      }
      .onChange(of: model.tool, initial: true) { row.scrollTo(model.tool, anchor: .center) }
    }
    .accessibilityElement(children: .contain)
    .accessibilityLabel(tr(S.editor))
    .accessibilityIdentifier("editor-tools")
  }

  private func title(_ tool: EditorTool) -> StringKey {
    switch tool {
    case .looks: S.editor_looks
    case .transform: S.crop
    case .adjust: S.editor_adjust
    case .portrait: S.editor_portrait
    case .markup: S.editor_markup
    case .trim: S.edit
    }
  }
}
#endif
