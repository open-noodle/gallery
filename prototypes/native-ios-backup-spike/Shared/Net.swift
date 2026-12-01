import Foundation

enum Net {
  static let base = "http://192.168.178.138:8899"
  static func log(_ who: String, _ text: String) async {
    var r = URLRequest(url: URL(string: "\(base)/log")!, timeoutInterval: 5)
    r.httpMethod = "POST"
    r.httpBody = "\(who): \(text)".data(using: .utf8)
    _ = try? await URLSession.shared.data(for: r)
  }
}
