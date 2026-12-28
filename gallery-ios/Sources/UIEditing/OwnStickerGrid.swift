#if canImport(UIKit)
import CoreModel
import GalleryStrings
import PhotosUI
import SwiftUI
import UIDesign

/// The pictures someone uploaded to use as stickers, with a button for more.
struct OwnStickerGrid: View {
  let own: OwnStickers
  let cell: CGFloat
  /// Puts it on the photo.
  let choose: (String) -> Void
  @State private var picked: [PhotosPickerItem] = []
  @State private var isUploading = false
  @State private var isEditing = false
  @State private var problem: StringKey?
  @Environment(\.strings) private var tr

  var body: some View {
    VStack(alignment: .leading, spacing: 8) {
      HStack {
        Text(tr(S.editor_sticker_yours)).font(.headline).accessibilityAddTraits(.isHeader)
        Spacer()
        if !own.ids.isEmpty {
          Button(tr(isEditing ? S.done : S.edit)) { isEditing.toggle() }.accessibilityIdentifier("own-stickers-edit")
        }
      }
      .padding(.top, 12)
      LazyVGrid(columns: [GridItem(.adaptive(minimum: cell * 1.2), spacing: 8)], spacing: 8) {
        upload
        ForEach(Array(own.ids.enumerated()), id: \.element) { index, id in sticker(id, tr(S.editor_sticker_own_number, ["number": .number(index + 1)])) }
      }
      if let problem {
        Text(tr(problem)).font(.footnote).foregroundStyle(.red).accessibilityIdentifier("own-stickers-problem")
      } else if own.ids.isEmpty {
        Text(tr(S.editor_sticker_yours_hint)).font(.footnote).foregroundStyle(.secondary)
      }
    }
    .onChange(of: picked) { if !picked.isEmpty { Task { await add() } } }
  }

  private var upload: some View {
    PhotosPicker(selection: $picked, maxSelectionCount: 20, matching: .images) {
      Group {
        if isUploading { ProgressView() } else { Image(systemName: "plus").font(.title3) }
      }
      .frame(maxWidth: .infinity, minHeight: cell * 1.2)
      .background { RoundedRectangle(cornerRadius: 12).strokeBorder(Color.secondary, style: StrokeStyle(lineWidth: 1.5, dash: [5, 4])) }
      .contentShape(.rect)
    }
    .buttonStyle(.plain)
    .disabled(isUploading)
    .accessibilityLabel(tr(S.editor_sticker_upload))
    .accessibilityIdentifier("own-stickers-upload")
  }

  private func sticker(_ id: String, _ name: String) -> some View {
    Button {
      Task { if isEditing { await remove(id) } else { await put(id) } }
    } label: {
      Group {
        if let picture = own.small[id] { Image(decorative: picture, scale: 1).resizable().scaledToFit() } else { Color.clear }
      }
      .padding(4)
      .frame(maxWidth: .infinity).frame(height: cell * 1.2)
      .overlay(alignment: .topTrailing) {
        if isEditing { Image(systemName: "xmark.circle.fill").foregroundStyle(.white, .red).font(.title3) }
      }
      .contentShape(.rect)
    }
    .buttonStyle(PressStyle())
    .task { await own.loadSmall(id) }
    .accessibilityLabel(isEditing ? "\(tr(S.delete)): \(name)" : name)
    .accessibilityIdentifier("own-sticker-\(id)")
  }

  private func add() async {
    let files = picked
    (picked, problem, isUploading) = ([], nil, true)
    defer { isUploading = false }
    do {
      for file in files {
        guard let data = try await file.loadTransferable(type: Data.self) else { throw OwnStickers.NoPicture() }
        let id = try await own.upload(data)
        if files.count == 1 { choose(id) }
      }
    } catch {
      problem = S.editor_sticker_upload_failed
    }
  }

  private func put(_ id: String) async {
    problem = nil
    do {
      try await own.prepare(id)
      choose(id)
    } catch {
      problem = S.errors_something_went_wrong
    }
  }

  private func remove(_ id: String) async {
    problem = nil
    do {
      try await own.remove(id)
      if own.ids.isEmpty { isEditing = false }
    } catch {
      problem = S.errors_something_went_wrong
    }
  }
}
#endif
