import GalleryStrings
import SwiftUI
import UIKit

/// The upload page of what was shared (31.1) or opened in the app (31.2), as Flutter's `ShareIntentPage`: the files with their
/// size, removable until they go, then each one's progress. The share extension and the app both show it, so it uses neither
/// the app's design module nor anything else an extension may not have.
@MainActor @Observable
final class SharePageModel {
  enum RowState: Equatable {
    case preparing(Double?)
    case ready
    case waiting
    /// The system's background session sends it.
    case withTheSystem(Double?)
    case uploaded
    case failed(String?)
  }

  struct Row: Identifiable, Equatable {
    let id: String
    var name: String
    var size: Int64?
    var isVideo: Bool
    var picture: UIImage?
    var state: RowState
  }

  enum Phase { case choosing, sending, over }
  enum Notice: Equatable { case signIn, noSpace, tooMany(Int), inBackground, whenOpened }

  var rows: [Row] = []
  var phase = Phase.choosing
  var notice: Notice?
  var server = ""
  var user = ""
  @ObservationIgnored var onUpload: () -> Void = {}
  @ObservationIgnored var onRemove: (String) -> Void = { _ in }
  @ObservationIgnored var onClose: () -> Void = {}

  var canUpload: Bool { phase == .choosing && notice != .signIn && !rows.isEmpty && rows.allSatisfy { $0.state == .ready } }
  var uploaded: Int { rows.count { $0.state == .uploaded } }

  func set(_ id: String, _ state: RowState) {
    if let at = rows.firstIndex(where: { $0.id == id }) { rows[at].state = state }
  }

  func remove(_ id: String) {
    guard phase == .choosing else { return }
    rows.removeAll { $0.id == id }
    onRemove(id)
  }
}

struct SharePage: View {
  let model: SharePageModel
  let strings: Strings

  var body: some View {
    NavigationStack {
      List {
        if let notice = model.notice {
          Section { Text(text(notice)).font(.callout).foregroundStyle(notice == .inBackground || notice == .whenOpened ? .secondary : .primary) }
        }
        Section {
          ForEach(model.rows) { row in
            ShareRow(row: row, strings: strings)
              .swipeActions {
                if model.phase == .choosing {
                  Button(strings(S.remove), role: .destructive) { model.remove(row.id) }
                }
              }
              .accessibilityActions {
                if model.phase == .choosing { Button(strings(S.remove)) { model.remove(row.id) } }
              }
          }
        } header: {
          if !model.server.isEmpty {
            VStack(alignment: .leading, spacing: 2) {
              Text(model.server)
              if !model.user.isEmpty { Text(model.user) }
            }
            .textCase(nil)
          }
        }
      }
      .navigationTitle(strings(S.upload_to_immich, ["count": .number(model.rows.count)]))
      .navigationBarTitleDisplayMode(.inline)
      .toolbar {
        ToolbarItem(placement: .cancellationAction) {
          Button(model.phase == .choosing ? strings(S.cancel) : strings(S.done)) { model.onClose() }
        }
        if model.phase == .choosing, model.notice != .signIn {
          ToolbarItem(placement: .confirmationAction) {
            Button(strings(S.upload)) { model.onUpload() }.disabled(!model.canUpload)
          }
        }
      }
      .safeAreaInset(edge: .bottom) {
        if model.phase != .choosing, !model.rows.isEmpty {
          Text(strings(S.shared_intent_upload_button_progress_text, ["current": .number(model.uploaded), "total": .number(model.rows.count)]))
            .font(.footnote).foregroundStyle(.secondary).padding(8).frame(maxWidth: .infinity).background(.bar)
        }
      }
    }
  }

  private func text(_ notice: SharePageModel.Notice) -> String {
    switch notice {
    case .signIn: strings(S.share_sign_in_first)
    case .noSpace: strings(S.share_no_space)
    case let .tooMany(count): strings(S.share_too_many, ["count": .number(count)])
    case .inBackground: strings(S.share_continues_in_background)
    case .whenOpened: strings(S.share_uploads_when_opened)
    }
  }
}

private struct ShareRow: View {
  let row: SharePageModel.Row
  let strings: Strings
  @ScaledMetric(relativeTo: .body) private var side = 56.0
  @Environment(\.dynamicTypeSize) private var type

  var body: some View {
    let layout = type.isAccessibilitySize ? AnyLayout(VStackLayout(alignment: .leading, spacing: 8)) : AnyLayout(HStackLayout(spacing: 12))
    layout {
      picture
      VStack(alignment: .leading, spacing: 2) {
        Text(row.name).font(.body).lineLimit(3)
        if let size = row.size { Text(size.formatted(.byteCount(style: .file))).font(.footnote).foregroundStyle(.secondary) }
        if case let .failed(message?) = row.state { Text(message).font(.footnote).foregroundStyle(.red) }
      }
      Spacer(minLength: 0)
      state
    }
    .accessibilityElement(children: .ignore)
    .accessibilityLabel([row.name, row.size.map { $0.formatted(.byteCount(style: .file)) }, said].compactMap(\.self).joined(separator: ", "))
  }

  private var picture: some View {
    Group {
      if let picture = row.picture {
        Image(uiImage: picture).resizable().scaledToFill()
      } else {
        Image(systemName: row.isVideo ? "video" : "photo").foregroundStyle(.secondary).frame(maxWidth: .infinity, maxHeight: .infinity)
          .background(Color(.secondarySystemFill))
      }
    }
    .frame(width: side, height: side)
    .clipShape(RoundedRectangle(cornerRadius: 10))
    .overlay(alignment: .bottomLeading) {
      if row.isVideo, row.picture != nil { Image(systemName: "video.fill").font(.caption2).foregroundStyle(.white).padding(4).shadow(radius: 2) }
    }
  }

  @ViewBuilder private var state: some View {
    switch row.state {
    case let .preparing(fraction), let .withTheSystem(fraction):
      if let fraction { ProgressView(value: fraction).progressViewStyle(.circular) } else { ProgressView() }
    case .ready: EmptyView()
    case .waiting: Image(systemName: "clock").foregroundStyle(.secondary)
    case .uploaded: Image(systemName: "checkmark.circle.fill").foregroundStyle(.green)
    case .failed: Image(systemName: "exclamationmark.circle.fill").foregroundStyle(.red)
    }
  }

  private var said: String? {
    switch row.state {
    case .preparing: strings(S.preparing)
    case .ready: nil
    case .waiting: strings(S.waiting)
    case let .withTheSystem(fraction): fraction.map { "\(strings(S.uploading)) \($0.formatted(.percent.precision(.fractionLength(0))))" } ?? strings(S.uploading)
    case .uploaded: strings(S.completed)
    case let .failed(message): [strings(S.failed), message].compactMap(\.self).joined(separator: ", ")
    }
  }
}
