@testable import FeatureSettings
import CoreAPI
import CoreLocation
import GalleryStrings
import Synchronization
import Testing

/// What the networking page says: Android's `NetworkingScreenTest` and `networking_settings_test.dart`, with iOS's own ways of
/// keeping the name of the Wi-Fi from an app.
struct NetworkingTests {
  private let strings = StringCatalog.shared.strings(.english)

  @Test func itSaysWhatKeepsItFromSwitchingAndWhatHelps() {
    let cases: [(Bool, WifiPermission, SwitchingHelp?)] = [
      (true, .allowed, nil),
      (false, .allowed, .ask),
      (false, .notAsked, .ask),
      (true, .notAsked, .ask),
      (true, .denied, .denied),
      (false, .denied, .denied),
      (true, .approximate, .approximate),
      // Nothing an app can ask for helps then.
      (true, .servicesOff, .servicesOff),
      (false, .servicesOff, .servicesOff),
    ]
    for (disclosed, permission, help) in cases {
      #expect(SwitchingHelp(disclosed: disclosed, permission: permission) == help, "\(disclosed) \(permission)")
    }
    #expect(SwitchingHelp.ask.action == .ask)
    #expect(SwitchingHelp.denied.action == .openSettings && SwitchingHelp.approximate.action == .openSettings)
    #expect(SwitchingHelp.servicesOff.action == nil)
    let all: [SwitchingHelp] = [.ask, .denied, .approximate, .servicesOff]
    #expect(Set(all.map { strings($0.text) }).count == all.count)
    #expect(all.allSatisfy { !strings($0.text).contains("Android") })
  }

  @Test func consentCountsOnlyWhereTheNameCanBeRead() {
    #expect(SwitchingHelp.agrees(.allowed))
    for permission in [WifiPermission.notAsked, .denied, .approximate, .servicesOff] { #expect(!SwitchingHelp.agrees(permission)) }
  }

  /// iOS tells the name of the Wi-Fi only with the precise location, while in use or always.
  @Test func whatTheSystemSaysOfTheLocationIsWhatItSaysOfTheWifi() {
    // `.authorizedWhenInUse`, which macOS, where these tests run, does not name.
    let whileInUse = CLAuthorizationStatus(rawValue: 4)!
    let cases: [(CLAuthorizationStatus, Bool, WifiPermission)] = [
      (.notDetermined, true, .notAsked),
      (.notDetermined, false, .notAsked),
      (whileInUse, true, .allowed),
      (.authorizedAlways, true, .allowed),
      (whileInUse, false, .approximate),
      (.authorizedAlways, false, .approximate),
      (.denied, true, .denied),
      // Parental controls or a profile: the user cannot say yes either.
      (.restricted, true, .denied),
    ]
    for (status, precise, permission) in cases {
      #expect(WifiPermission(status, precise: precise) == permission, "\(status.rawValue) \(precise)")
    }
  }

  /// Android's order: the page says what is read and why before the system asks, and only then is it on.
  @Test func turningItOnWithoutConsentShowsTheDisclosureFirst() {
    #expect(SwitchingHelp.disclosesFirst(turningOn: true, .ask))
    #expect(!SwitchingHelp.disclosesFirst(turningOn: false, .ask))
    #expect(!SwitchingHelp.disclosesFirst(turningOn: true, nil))
    // Settings or the whole device, not the disclosure, help there.
    for help in [SwitchingHelp.denied, .approximate, .servicesOff] { #expect(!SwitchingHelp.disclosesFirst(turningOn: true, help)) }
  }

  @Test func agreeingCountsOnlyWhereTheSystemThenTellsTheName() async {
    for (answer, counts) in [(WifiPermission.allowed, true), (.approximate, false), (.denied, false), (.servicesOff, false)] {
      let addresses = Disclosures()
      let wifi = WifiAccess(status: { .notAsked }, request: { answer }, openSettings: {})
      #expect(await SwitchingHelp.agree(wifi, addresses) == answer)
      #expect(addresses.disclosed == (counts ? 1 : 0), "\(answer)")
    }
  }

  @Test func everyCheckSaysSomethingOfItsOwnAndLooksTheWayItIs() {
    let said: [(AddressCheck, AddressLook)] = [
      (.unchecked, .unknown), (.checking, .checking), (.works, .works), (.unreachable, .problem), (.handshake, .problem),
      (.notAServer, .problem), (.localNetworkDenied, .problem), (.anotherServer, .problem), (.newNetwork, .unknown),
    ]
    for (check, look) in said { #expect(check.look == look, "\(check)") }
    let texts = said.map { strings($0.0.text) }
    #expect(Set(texts).count == said.count && texts.allSatisfy { !$0.isEmpty && !$0.contains("Android") })
    // A question is asked when the user checks, and until then it is not known.
    for question in [AddressCheck.plainHTTP(server: "http://nas.lan"), .redirect(from: "a", to: "b")] {
      #expect(question.text == AddressCheck.unchecked.text && question.look == .unknown)
    }
  }

  @Test func theAddressInUseSaysWhatIsWrongWithIt() {
    func said(_ link: ServerLink?) -> String? { link.flatMap(\.problem).map { strings($0) } }
    #expect(said(nil) == nil)
    #expect(said(ServerLink(address: "x", state: .reachable)) == nil)
    #expect(said(ServerLink(address: "x", state: .unknown)) == nil, "not asked yet")
    #expect(said(ServerLink(address: "x", state: .unreachable)) == strings(S.server_offline))
    #expect(said(ServerLink(address: "x", state: .unreachable, offline: true)) == strings(S.offline))
    #expect(said(ServerLink(address: "x", state: .reachable, notThisServer: true)) == strings(S.connect_other_server))
    #expect(said(ServerLink(address: "x", unverifiedNetwork: UnverifiedNetwork("n"))) == strings(S.settings_address_new_network))
    #expect(said(ServerLink(address: "x", localNetworkDenied: true)) == strings(S.connect_local_network))
  }

  @Test func aQuestionIsAskedInTheWordsOfTheSignIn() {
    let http = AddressCheck.plainHTTP(server: "http://nas.lan")
    #expect(strings(http.questionTitle!) == strings(S.connect_http_title))
    #expect(strings(AddressCheck.redirect(from: "a", to: "b").questionTitle!) == strings(S.warning))
    #expect(AddressCheck.works.questionTitle == nil)
  }

  /// `location_disclosure_copy_test.dart`: what the app reads and why, before iOS asks, in every language that is kept.
  @Test func theDisclosureSaysWhatIsReadWhyAndWhatIsNotKept() {
    let english = strings(S.location_permission_content_ios)
    for said in [
      "Noodle Gallery", "precise location", "Wi-Fi network name", "saved on this device for matching", "automatic server switching",
      "precise device location is not stored or shared",
    ] { #expect(english.contains(said), "\(said)") }
    #expect(!english.contains("Android") && !english.contains("Immich"))
    for code in ["de", "fr", "it", "nl", "pl", "es", "pt", "ru", "zh-Hans", "zh-Hant"] {
      let there = StringCatalog.shared.strings(AppLocale(code))(S.location_permission_content_ios)
      #expect(there != english && there.contains("Noodle Gallery") && there.contains("iOS") && !there.contains("Android"), "\(code)")
    }
  }

  @Test func aDraggedAddressLandsWhereItWasDropped() {
    // Of a, b, c: a dropped after b; c dropped first; b dropped where it is.
    #expect(NetworkingScreen.place(from: 0, to: 2) == 1)
    #expect(NetworkingScreen.place(from: 2, to: 0) == 0)
    #expect(NetworkingScreen.place(from: 1, to: 1) == 1)
    #expect(NetworkingScreen.place(from: 1, to: 2) == 1)
    #expect(NetworkingScreen.place(from: 0, to: 3) == 2)
  }
}

/// Counts the user's agreement; nothing else is asked of it.
private final class Disclosures: ServerAddresses {
  private let count = Mutex(0)
  var disclosed: Int { count.withLock { $0 } }
  let settings = LiveValue<AddressSettings>.fixed(AddressSettings())
  let checks = LiveValue<[Int: AddressCheck]>.fixed([:])
  func setEnabled(_: Bool) async {}
  func disclose() async { count.withLock { $0 += 1 } }
  func setWifi(_: String) async {}
  func addressOf(_: String) -> String? { nil }
  func originOf(_: Int) -> String? { nil }
  func setLocal(_: String?) async -> Int? { nil }
  func addExternal(_: String) async -> Int? { nil }
  func changeExternal(_: Int, _: String) async -> Bool { false }
  func removeExternal(_: Int) async {}
  func moveExternal(_: Int, to _: Int) async {}
  func check(_: Int, yes _: AddressCheck?) async {}
  func useCurrent() async -> Bool { false }
}
