import Foundation

// A page's layout as text (#1425): the Filters page's `searchLayout` and the Collections page's `libraryLayout` are one shape,
// `{"hidden": […], "<list>": […], "v": 1, "widgets": [{"id", "size"}…]}`, sorted keys, slashes unescaped. `list` names the
// page's own list of ids: the quick bar's (`quick`), the sections the user touched (`touched`).

/// What a page keeps of its layout, as text.
public struct GridText: Hashable, Sendable {
  public var widgets: [GridStoredEntry]
  public var hidden: [String]
  /// The page's own list.
  public var list: [String]

  public init(widgets: [GridStoredEntry], hidden: [String], list: [String]) {
    self.widgets = widgets
    self.hidden = hidden
    self.list = list
  }

  /// Nil where `text` cannot be read: not JSON of that shape, without the page's list, or another `version`.
  public static func read(_ text: String, version: Int, list: String) -> GridText? {
    let decoder = JSONDecoder()
    decoder.userInfo[Stored.listKey] = list
    guard let stored = try? decoder.decode(Stored.self, from: Data(text.utf8)), stored.v == version else { return nil }
    return stored.text
  }

  public func write(version: Int, list: String) -> String {
    let encoder = JSONEncoder()
    encoder.outputFormatting = [.sortedKeys, .withoutEscapingSlashes]
    encoder.userInfo[Stored.listKey] = list
    let data = (try? encoder.encode(Stored(v: version, text: self))) ?? Data()
    return String(decoding: data, as: UTF8.self)
  }

  private struct Stored: Codable {
    static let listKey = CodingUserInfoKey(rawValue: "gridTextList")!
    let v: Int
    let text: GridText

    init(v: Int, text: GridText) {
      self.v = v
      self.text = text
    }

    struct Key: CodingKey {
      let stringValue: String
      init(_ name: String) { stringValue = name }
      init?(stringValue: String) { self.stringValue = stringValue }
      var intValue: Int? { nil }
      init?(intValue: Int) { nil }
    }

    private static func list(_ info: [CodingUserInfoKey: Any]) -> Key { Key(info[listKey] as? String ?? "list") }

    init(from decoder: any Decoder) throws {
      let box = try decoder.container(keyedBy: Key.self)
      v = try box.decode(Int.self, forKey: Key("v"))
      text = GridText(
        widgets: try box.decode([GridStoredEntry].self, forKey: Key("widgets")),
        hidden: try box.decode([String].self, forKey: Key("hidden")),
        list: try box.decode([String].self, forKey: Self.list(decoder.userInfo)))
    }

    func encode(to encoder: any Encoder) throws {
      var box = encoder.container(keyedBy: Key.self)
      try box.encode(v, forKey: Key("v"))
      try box.encode(text.widgets, forKey: Key("widgets"))
      try box.encode(text.hidden, forKey: Key("hidden"))
      try box.encode(text.list, forKey: Self.list(encoder.userInfo))
    }
  }
}
