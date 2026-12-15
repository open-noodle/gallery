@testable import FeatureSettings
import CoreAPI
import GalleryStrings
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
    for code in ["de", "fr", "it", "nl", "pl", "es", "ru", "zh-Hans", "zh-Hant"] {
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
