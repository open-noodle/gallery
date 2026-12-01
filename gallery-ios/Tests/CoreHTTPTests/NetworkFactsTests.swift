@testable import CoreHTTP
import Testing

struct NetworkFactsTests {
  private func ip(_ text: String) -> IPAddress { IPAddress(text)! }
  private func net(_ text: String, _ length: Int) -> NetworkFacts.Net { .init(address: ip(text), length: length) }

  private var home: NetworkFacts {
    NetworkFacts(kinds: [.wifi], gateways: [ip("192.168.1.1"), ip("fe80::1234")], addresses: [net("192.168.1.20", 24), net("2001:db8::20", 64)])
  }

  private var vpn: NetworkFacts { NetworkFacts(kinds: [.vpn], addresses: [net("100.64.0.7", 32)]) }
  private var phone: NetworkFacts { NetworkFacts(kinds: [.cellular], gateways: [ip("10.1.1.1")], addresses: [net("10.1.1.2", 30)]) }

  private func of(_ active: NetworkFacts, _ below: NetworkFacts...) -> String? { NetworkFacts.fingerprint(active, below: below) }
  private func home(_ change: (inout NetworkFacts) -> Void) -> NetworkFacts {
    var copy = home
    change(&copy)
    return copy
  }

  @Test func theSameNetworkIsTheSameWhateverAddressThisDeviceOrTheProvidersPrefixHasToday() {
    #expect(of(home) == of(home { $0.addresses = [net("192.168.1.99", 24), net("2001:db8:1::99", 64)] }))
    #expect(of(home) == of(home { $0.gateways = [ip("fe80::1234"), ip("192.168.1.1"), ip("2001:db8::1")] }))
  }

  @Test func eachThingThatDiffersMakesAnotherNetwork() {
    let others = [
      home { $0.kinds = [.wired] },
      home { $0.gateways = [ip("192.168.1.1"), ip("fe80::9999")] },
      home { $0.gateways = [ip("192.168.1.2"), ip("fe80::1234")] },
      home { $0.addresses = [net("192.168.1.20", 25)] },
      home { $0.addresses = [net("192.168.2.20", 24)] },
    ]
    #expect(Set((others + [home]).map { of($0) }).count == others.count + 1)
  }

  @Test func aVPNIsToldByWhatItRunsOverForTheAddressesItLeavesToIt() {
    #expect(of(vpn, home) != of(home))
    #expect(of(vpn, home { $0.gateways = [ip("192.168.1.1"), ip("fe80::9999")] }) != of(vpn, home))
    #expect(of(vpn, home, phone, vpn) == of(vpn, home), "a phone network beside a Wi-Fi says nothing")
    #expect(of(vpn, phone) != nil)
    #expect(of(vpn) == nil, "nor is the VPN alone a place")
  }

  @Test func aKindOfNetworkAloneIsNoPlace() {
    #expect(of(NetworkFacts(kinds: [.wifi])) == nil)
    #expect(of(NetworkFacts(kinds: [.wifi], gateways: [ip("2001:db8::1")])) == nil)
    #expect(of(vpn, NetworkFacts(kinds: [.wifi])) == nil)
  }

  @Test func withoutAVPNOnlyTheNetworkInUseCounts() { #expect(of(home, phone) == of(home)) }

  @Test func thisMachineHasANetworkThatIsTheSameEachTimeItIsAsked() async {
    let network = SystemNetwork()
    await eventually("a path") { network.fingerprint() != nil || !network.isConnected }
    #expect(network.fingerprint() == network.fingerprint())
  }
}
