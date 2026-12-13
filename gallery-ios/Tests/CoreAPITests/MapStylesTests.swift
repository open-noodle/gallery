import Foundation
import Testing
@testable import CoreAPI

/// The server's styles are the only ones a map draws (I4); what is not a web address is no style.
struct MapStylesTests {
  @Test func onlyWebAddressesAreStyles() {
    let s = MapStyles(light: " https://tiles.example/light.json ", dark: "http://192.168.1.2/dark.json", isOff: false)
    #expect(s.style(dark: false)?.absoluteString == "https://tiles.example/light.json")
    #expect(s.style(dark: true)?.absoluteString == "http://192.168.1.2/dark.json")
    for bad in [nil, "", "file:///etc/passwd", "javascript:alert(1)", "maplibre://demo", "https://", "tiles.example/light.json"] {
      #expect(MapStyles(light: bad, dark: nil, isOff: false).light == nil, "\(bad ?? "nil")")
    }
  }

  /// A map turned off on the server stays off whatever its styles say.
  @Test func offIsKept() {
    #expect(MapStyles(light: "https://a/b.json", dark: nil, isOff: true).isOff)
  }
}
