import CoreAPI
import GalleryStrings
import SwiftUI
import UIDesign

/// What the app may see of the photos on this device, and how to change it.
public struct PhotoAccessScreen: View {
  private let catalog: any DeviceCatalog
  @State private var access: PhotoAccess
  @Environment(\.strings) private var tr

  public init(_ catalog: any DeviceCatalog) {
    self.catalog = catalog
    _access = State(initialValue: catalog.index.value.access)
  }

  public var body: some View {
    Form { PhotoAccessSections(catalog: catalog, access: access) }
      .formPage()
      .navigationTitle(tr(S.photos))
      .inlineTitle()
      .task { for await status in catalog.index.values() { access = status.access } }
  }
}

extension View {
  /// A form in the middle of a wide window, with its own background on both sides.
  func formPage() -> some View {
    #if os(iOS)
      formWidth().background(Color(.systemGroupedBackground), ignoresSafeAreaEdges: .all)
    #else
      formWidth()
    #endif
  }
}

/// The same within another page.
struct PhotoAccessSections: View {
  let catalog: any DeviceCatalog
  let access: PhotoAccess
  @State private var isAsking = false
  @Environment(\.strings) private var tr

  var body: some View {
    switch access {
    case .notAsked:
      Section { Text(tr(S.backup_access_explain)) }
      Section { MainButton(tr(S.backup_access_allow), isBusy: isAsking, action: ask).disabled(isAsking).accessibilityIdentifier("allow") }
    case .denied:
      Section {
        Text(tr(S.backup_access_explain))
        Notice(tr(S.backup_access_denied))
        SettingsButton()
      }
    case .restricted:
      Section { Notice(tr(S.backup_access_restricted)) }
    case .limited:
      Section {
        Notice(tr(S.backup_access_limited))
        Button(tr(S.backup_access_choose_more)) { Task { await catalog.pickMore() } }.accessibilityIdentifier("pick-more")
        SettingsButton()
      }
    case .full:
      Section { Notice(tr(S.backup_access_full), .note) }
    }
  }

  private func ask() {
    isAsking = true
    Task {
      await catalog.requestAccess()
      isAsking = false
    }
  }
}

/// To this app's page in the Settings app. The system ends the app when its access is changed there.
private struct SettingsButton: View {
  @Environment(\.strings) private var tr
  @Environment(\.openURL) private var openURL

  var body: some View {
    Button(tr(S.manage_media_access_settings)) {
      #if os(iOS)
        if let url = URL(string: UIApplication.openSettingsURLString) { openURL(url) }
      #endif
    }
    .accessibilityIdentifier("open-settings")
  }
}
