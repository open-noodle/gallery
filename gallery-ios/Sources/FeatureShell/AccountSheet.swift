#if canImport(UIKit)
import CoreAPI
import CoreModel
import CoreREST
import GalleryStrings
import PhotosUI
import SwiftUI
import UIDesign
import UIMotion

/// A row another feature adds: backup, free up space.
@MainActor
public struct AccountRow: Identifiable {
  public let id: String
  public let symbol: String
  public let title: StringKey
  public let text: () -> String?
  public let open: () -> Void

  public init(
    _ id: String, _ symbol: String, _ title: StringKey, text: @escaping () -> String? = { nil }, open: @escaping () -> Void
  ) {
    self.id = id
    self.symbol = symbol
    self.title = title
    self.text = text
    self.open = open
  }
}

public struct AccountLinks: Sendable {
  public let documentation: URL?
  public let source: URL?
  public let releases: URL?

  public init(documentation: String, source: String, releases: String) {
    self.documentation = URL(string: documentation)
    self.source = URL(string: source)
    self.releases = URL(string: releases)
  }
}

/// Who is signed in and where, and what belongs to neither a photo nor a place.
public struct AccountSheet: View {
  private let model: AccountModel
  private let rows: [AccountRow]
  private let links: AccountLinks
  private let openSettings: ([Route]) -> Void
  @Environment(ShellContext.self) private var shell
  @Environment(\.strings) private var tr
  @Environment(\.dismiss) private var dismiss
  @Environment(\.openURL) private var openURL
  @Environment(\.dynamicTypeSize) private var type
  @Environment(\.accent) private var accent
  @State private var isPicking = false
  @State private var picked: PhotosPickerItem?
  @State private var isAsking = false

  public init(_ model: AccountModel, rows: [AccountRow], links: AccountLinks, openSettings: @escaping ([Route]) -> Void) {
    self.model = model
    self.rows = rows
    self.links = links
    self.openSettings = openSettings
  }

  public var body: some View {
    NavigationStack {
      List {
        // First, while the picture has its "!": what is wrong and the way out, not a page of information to search.
        if let trouble = shell.backupTrouble {
          Section {
            Notice(trouble.text, .problem)
            MainButton(trouble.action) { leave(shell.openBackup) }.accessibilityIdentifier("backup-trouble")
          }
        }
        person
        if shell.readOnly { Section { Notice(tr(S.profile_drawer_readonly_mode), .note) } }
        trouble
        if let notice = model.notice { version(notice) }
        if let usage = model.account.usage { storage(usage) }
        if !rows.isEmpty {
          Section {
            ForEach(rows) { row in
              Button { leave(row.open) } label: {
                Label {
                  VStack(alignment: .leading) {
                    Text(tr(row.title))
                    if let text = row.text() { Text(text).font(.footnote).foregroundStyle(.secondary) }
                  }
                } icon: {
                  Image(systemName: row.symbol)
                }
              }
              .accessibilityIdentifier(row.id)
            }
          }
        }
        Section {
          row("gearshape", S.settings, "settings") { leave { openSettings([]) } }
          row("doc.text", S.profile_drawer_app_logs, "logs") { leave { openSettings([.logs]) } }
        }
        server
        Section {
          row("book", S.documentation, "documentation") { open(links.documentation) }
          row("chevron.left.forwardslash.chevron.right", S.profile_drawer_github, "github") { open(links.source) }
          NavigationLink { LicensesScreen() } label: { Label(tr(S.licenses), systemImage: "checkmark.seal") }
            .accessibilityIdentifier("licenses")
        }
        Section {
          if model.signOutFailed { Notice(tr(S.connect_sign_out_failed), .problem) }
          Button(role: .destructive) { isAsking = true } label: {
            HStack {
              Label(tr(S.sign_out), systemImage: "rectangle.portrait.and.arrow.forward").foregroundStyle(.red)
              if model.isSigningOut { Spacer(); ProgressView() }
            }
          }
          .disabled(model.isSigningOut)
          .accessibilityIdentifier("sign-out")
        }
      }
      .tint(.primary)
      .pageColor()
      .navigationTitle(tr(S.account))
      .inlineTitle()
      .toolbar { ConfirmButton { dismiss() } }
      .alert(tr(S.app_bar_signout_dialog_title), isPresented: $isAsking) {
        Button(tr(S.sign_out), role: .destructive) { Task { await model.signOut() } }
        Button(tr(S.cancel), role: .cancel) {}
      } message: {
        Text(tr(S.app_bar_signout_dialog_content))
      }
    }
    .accessibilityIdentifier("account-sheet")
    .photosPicker(isPresented: $isPicking, selection: $picked, matching: .images)
    .onChange(of: picked) { _, item in
      guard let item else { return }
      picked = nil
      Task { await model.setPicture((try? await item.loadTransferable(type: Data.self)) ?? nil) }
    }
    .task { await model.refresh() }
  }

  private func leave(_ then: @escaping () -> Void) {
    dismiss()
    then()
  }

  private func open(_ url: URL?) { if let url { openURL(url) } }

  private func row(_ symbol: String, _ title: StringKey, _ id: String, _ open: @escaping () -> Void) -> some View {
    Button(action: open) { Label(tr(title), systemImage: symbol) }.accessibilityIdentifier(id)
  }

  /// A tap changes the picture, holding it switches the view-only mode, as on the header's.
  private var person: some View {
    Section {
      let layout = type.isAccessibilitySize ? AnyLayout(VStackLayout(alignment: .leading, spacing: 12)) : AnyLayout(HStackLayout(spacing: 16))
      layout {
        PersonCircle(model.person, size: 64, isMuted: shell.readOnly)
            .overlay {
              if model.isSettingPicture {
                ProgressView().tint(.white).frame(width: 64, height: 64).background(.black.opacity(0.4), in: .circle)
              }
            }
            .overlay(alignment: .bottomTrailing) {
              if !shell.readOnly {
                Image(systemName: "camera.fill").font(.system(size: 11)).frame(width: 24, height: 24).background(.background, in: .circle)
                  .offset(x: 4, y: 4)
              }
            }
            .contentShape(.circle)
            .onTapGesture { if !model.isSettingPicture { isPicking = true } }
            .onLongPressGesture(perform: toggleReadOnly)
            .accessibilityElement()
            .accessibilityAddTraits(.isButton)
            .accessibilityAction { if !model.isSettingPicture { isPicking = true } }
            .accessibilityLabel(tr(S.set_profile_picture))
            .accessibilityAction(named: tr(S.advanced_settings_readonly_mode_title), toggleReadOnly)
            .accessibilityIdentifier("picture")
        VStack(alignment: .leading) {
          Text(model.name).font(.title3.weight(.bold))
          if !model.email.isEmpty {
            Text(model.email).foregroundStyle(.secondary).environment(\.layoutDirection, .leftToRight)
          }
        }
        .accessibilityElement(children: .combine)
      }
      .padding(.vertical, 4)
      if model.pictureFailed { Notice(tr(S.errors_unable_to_set_profile_picture), .problem) }
    }
  }

  private func toggleReadOnly() {
    Haptics.shared.play(.longPress)
    shell.onReadOnly(!shell.readOnly)
  }

  /// What only the user can settle about the connection. Being offline is nothing to settle.
  @ViewBuilder private var trouble: some View {
    if let link = model.link {
      if link.notThisServer { Section { Notice(tr(S.connect_other_server), .problem) } }
      if link.localNetworkDenied {
        Section {
          Notice(tr(S.connect_local_network))
          Button(tr(S.manage_media_access_settings)) { open(URL(string: UIApplication.openSettingsURLString)) }
        }
      }
      if link.unverifiedNetwork != nil, link.state != .unreachable {
        Section {
          Notice(tr(S.connect_unverified_network, ["server": .text(link.address)]))
          MainButton(tr(S.connect_approve_network), isBusy: model.isApproving) { Task { await model.approveNetwork() } }
            .disabled(model.isApproving)
            .accessibilityIdentifier("approve")
        }
      }
    }
  }

  private func version(_ notice: VersionNotice) -> some View {
    Section {
      switch notice {
      case .unknown: Notice(tr(S.unable_to_check_version), .problem)
      case .appOutOfDate: update(S.app_update_available)
      case .serverOutOfDate: update(S.server_update_available)
      }
    }
    .accessibilityIdentifier("notice-\(notice)")
  }

  private func update(_ text: StringKey) -> some View {
    Button { open(links.releases) } label: {
      HStack {
        Notice(tr(text))
        Spacer(minLength: 8)
        Text(tr(S.view)).foregroundStyle(accent.color)
      }
    }
  }

  private func storage(_ usage: StorageUsage) -> some View {
    Section(tr(S.backup_controller_page_server_storage)) {
      VStack(alignment: .leading, spacing: 10) {
        ProgressView(value: usage.fraction).tint(accent.color)
        Text(tr(S.backup_controller_page_storage_format, ["used": .text(usage.used), "total": .text(usage.total)]))
          .foregroundStyle(.secondary)
      }
      .accessibilityElement(children: .combine)
      .accessibilityIdentifier("storage")
    }
  }

  private var server: some View {
    Section {
      fact(S.server_info_box_app_version, model.appVersion)
      fact(S.server_version, model.server.version?.description ?? "–")
      if let link = model.link { fact(S.server_info_box_server_url, link.address) }
      if let newest = model.newest { fact(S.latest_version, newest.description) }
      if let status { Text(status).foregroundStyle(.secondary).accessibilityIdentifier("status") }
    }
  }

  private var status: String? {
    guard let link = model.link, !link.notThisServer, link.unverifiedNetwork == nil else { return nil }
    return switch link.state {
    case .reachable: tr(S.server_online)
    case .unknown: nil
    case .unreachable: link.offline ? tr(S.offline) : tr(S.server_offline)
    }
  }

  /// Addresses and versions read from left to right everywhere.
  private func fact(_ label: StringKey, _ value: String) -> some View {
    LabeledContent(tr(label)) { Text(value).environment(\.layoutDirection, .leftToRight).textSelection(.enabled) }
  }
}

/// Whose work is in this app.
private struct LicensesScreen: View {
  private struct Work: Identifiable {
    let name: String
    let license: String
    let text: String
    var id: String { name }
  }

  @Environment(\.strings) private var tr

  private static let works = [
    Work(
      name: "Immich", license: "AGPL-3.0",
      text: "Copyright (c) Immich contributors. This app and the server it talks to are free software under the GNU Affero General Public "
        + "License, version 3: https://www.gnu.org/licenses/agpl-3.0.html"
    ),
    Work(
      name: "SQLite", license: "Public domain", text: "The author disclaims copyright to this source code: https://www.sqlite.org/copyright.html"
    ),
    Work(
      name: "ThumbHash", license: "MIT",
      text: """
        Copyright (c) 2023 Evan Wallace

        Permission is hereby granted, free of charge, to any person obtaining a copy of this software and associated documentation \
        files (the "Software"), to deal in the Software without restriction, including without limitation the rights to use, copy, \
        modify, merge, publish, distribute, sublicense, and/or sell copies of the Software, and to permit persons to whom the Software \
        is furnished to do so, subject to the following conditions:

        The above copyright notice and this permission notice shall be included in all copies or substantial portions of the Software.

        THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES \
        OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE \
        LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR \
        IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.
        """
    ),
  ]

  var body: some View {
    List(Self.works) { work in
      DisclosureGroup {
        Text(work.text).font(.footnote).textSelection(.enabled)
      } label: {
        LabeledContent(work.name, value: work.license)
      }
      .environment(\.layoutDirection, .leftToRight)
    }
    .pageColor()
    .navigationTitle(tr(S.licenses))
    .inlineTitle()
  }
}
#endif
