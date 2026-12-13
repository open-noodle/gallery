import Foundation
import GalleryStrings
import SwiftUI
import UIDesign

/// The language of the app. What is chosen here is what the Settings app shows for it, and the other way round: both are the list
/// of languages in the app's own defaults. The system reads it when the app starts, the app at once.
@MainActor @Observable
public final class AppLanguage {
  /// Nil: the device's.
  public private(set) var chosen: AppLocale?
  public private(set) var strings: Strings
  public let locales: [AppLocale]
  @ObservationIgnored private let defaults: UserDefaults
  @ObservationIgnored private let domain: String
  @ObservationIgnored private let device: () -> [String]
  private static let key = "AppleLanguages"

  /// `device` is the languages the app would have without a choice of its own.
  public init(
    _ defaults: UserDefaults = .standard, domain: String = Bundle.main.bundleIdentifier ?? "", device: @escaping () -> [String] = systemLanguages
  ) {
    self.defaults = defaults
    self.domain = domain
    self.device = device
    let locales = StringCatalog.shared.locales
    self.locales = locales
    let own = (defaults.persistentDomain(forName: domain)?[Self.key] as? [String])?.first
    let chosen = own.map { AppLocale.choose([$0], from: locales) }
    self.chosen = chosen
    strings = StringCatalog.shared.strings(chosen ?? AppLocale.choose(device(), from: locales))
  }

  public var locale: AppLocale { strings.locale }

  public func choose(_ locale: AppLocale?) {
    if let locale { defaults.set([locale.tag], forKey: Self.key) } else { defaults.removeObject(forKey: Self.key) }
    chosen = locale
    strings = StringCatalog.shared.strings(locale ?? AppLocale.choose(device(), from: locales))
  }

  /// In that language, as people who read it look for it.
  static func name(_ locale: AppLocale) -> String {
    let own = locale.locale.localizedString(forIdentifier: locale.tag) ?? ""
    guard let first = own.first else { return locale.tag }
    return String(first).uppercased(with: locale.locale) + own.dropFirst()
  }

  /// Found by its own name, by its name in the language in use, or by its tag.
  static func matches(_ locale: AppLocale, _ query: String, in reader: AppLocale) -> Bool {
    if query.isEmpty { return true }
    return [name(locale), reader.locale.localizedString(forIdentifier: locale.tag) ?? "", locale.tag]
      .contains { $0.localizedCaseInsensitiveContains(query) }
  }
}

/// What the device is set to, whatever the app is.
public func systemLanguages() -> [String] {
  CFPreferencesCopyValue(
    "AppleLanguages" as CFString, kCFPreferencesAnyApplication, kCFPreferencesCurrentUser, kCFPreferencesAnyHost
  ) as? [String] ?? Locale.preferredLanguages
}

struct LanguageScreen: View {
  let language: AppLanguage
  @State private var query = ""
  @Environment(\.strings) private var tr

  var body: some View {
    let found = language.locales.filter { AppLanguage.matches($0, query, in: language.locale) }
    List {
      if query.isEmpty { row(nil, tr(S.settings_device_language)) }
      ForEach(found, id: \.self) { row($0, AppLanguage.name($0)) }
    }
    .overlay {
      if found.isEmpty {
        ContentUnavailableView(tr(S.language_no_results_title), systemImage: "globe", description: Text(tr(S.language_no_results_subtitle)))
      }
    }
    .formWidth()
    .pageColor()
    .searchable(text: $query, prompt: tr(S.language_search_hint))
    .navigationTitle(tr(S.language))
    .inlineTitle()
  }

  private func row(_ locale: AppLocale?, _ name: String) -> some View {
    Button {
      language.choose(locale)
    } label: {
      HStack {
        Text(name).foregroundStyle(Color.primary)
        Spacer()
        if language.chosen == locale { Image(systemName: "checkmark").foregroundStyle(.tint).accessibilityHidden(true) }
      }
      .contentShape(Rectangle())
    }
    .accessibilityAddTraits(language.chosen == locale ? .isSelected : [])
    .accessibilityIdentifier("language-\(locale?.tag ?? "device")")
  }
}
