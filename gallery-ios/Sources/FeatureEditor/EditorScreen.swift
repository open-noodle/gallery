#if canImport(UIKit)
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign
import UIEditing
import UIMotion

/// The editor, built from system parts: a bar with Cancel and Save, the photo, and the tools under it. The app shows it
/// full screen; it closes itself through `model.onClose`.
public struct EditorScreen: View {
  @State private var model: EditorModel
  @Environment(\.strings) private var tr
  @State private var panel: CGFloat = 300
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
    if model.offersCopy, !model.isSaving, !model.needsServer {
      ToolbarItem(placement: .topBarTrailing) {
        Menu(tr(S.editor_save_more), systemImage: "ellipsis") {
          Button(tr(S.editor_save_copy), systemImage: "plus.square.on.square") { Task { await model.saveCopy() } }
            .disabled(!model.canSaveCopy)
            .accessibilityIdentifier("editor-save-copy")
        }
        .accessibilityIdentifier("editor-save-more")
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

  private var ready: some View {
    VStack(spacing: 0) {
      Group {
        if model.tool == .trim { TrimPreview(model: model) } else { CropStage(model: model) }
      }
      .frame(maxWidth: .infinity, maxHeight: .infinity)
      .background(Color.black)
      .disabled(model.isSaving)
      // It stays in sight while the sliders under it scroll; a phone on its side has no room for that.
      if showsTones, height != .compact {
        ToneChart(model: model).padding(.horizontal, 20).padding(.top, 12).frame(maxWidth: 640).frame(maxWidth: .infinity)
          .disabled(model.isSaving)
          .background(.bar)
      }
      ScrollView {
        VStack(spacing: 16) {
          if showsTones, height == .compact { ToneChart(model: model) }
          if model.hasUnknownEdits { Notice(tr(S.editor_unknown_edits), .note) }
          if !model.notes.isEmpty {
            Notice(model.notes.map { tr($0) }.joined(separator: " "), .note).accessibilityIdentifier("editor-device-note")
          }
          if imageTools.count > 1 {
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
          switch model.tool {
          case .looks: LooksControls(model: model)
          case .transform: CropControls(model: model)
          case .adjust: AdjustControls(model: model)
          case .portrait: PortraitControls(model: model)
          case .lenses: LensControls(model: model)
          case .markup: MarkupControls(model.drawing, hasSteps: false).disabled(model.tools[.markup] != .available)
          case .trim: TrimControls(model: model)
          }
          HStack {
            Spacer()
            Button(model.tool == .trim ? tr(S.editor_trim_reset_to_full_duration) : tr(S.editor_reset_all_changes)) {
              model.reset()
            }
            .button(.secondary)
            .disabled(!model.canReset || model.isSaving)
            .accessibilityIdentifier("editor-reset")
          }
        }
        .padding(.horizontal, 20)
        .padding(.vertical, 16)
        .frame(maxWidth: 640)
        .frame(maxWidth: .infinity)
        .disabled(model.isSaving)
      }
      .scrollBounceBehavior(.basedOnSize)
      // A finger that signs does not scroll.
      .scrollDisabled(model.tool == .markup && model.markup.isSigning)
      .frame(maxHeight: panel)
      .fixedSize(horizontal: false, vertical: true)
      .background(.bar)
    }
    // Half of the screen at most: the crop tools fit without scrolling on a phone, and a phone on its side keeps its photo.
    .onGeometryChange(for: CGFloat.self) { min(max($0.size.height / 2, 200), 400) } action: { panel = $0 }
  }

  private var showsTones: Bool { model.showsTones && model.tool == .adjust }

  private var imageTools: [EditorTool] {
    let all: [EditorTool] = model.support.looks ? [.looks, .adjust, .portrait, .lenses, .markup, .transform] : [.transform, .adjust, .markup]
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
    case .lenses: S.editor_lenses
    case .markup: S.editor_markup
    case .trim: S.edit
    }
  }
}
#endif
