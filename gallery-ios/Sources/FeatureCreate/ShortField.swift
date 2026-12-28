#if canImport(UIKit)
import SwiftUI

/// A line of text that stops at `limit`. A binding that only cuts what it is given leaves the rest on screen: nothing changed that
/// SwiftUI would draw again.
struct ShortField: View {
  let name: String, limit: Int
  @Binding var text: String
  @State private var typed: String

  init(_ name: String, limit: Int, text: Binding<String>) {
    (self.name, self.limit, _text) = (name, limit, text)
    _typed = State(initialValue: text.wrappedValue)
  }

  var body: some View {
    TextField(name, text: $typed)
      .onChange(of: typed) {
        let short = String(typed.prefix(limit))
        if typed != short { typed = short }
        if text != short { text = short }
      }
      .onChange(of: text) { if typed != text { typed = text } }
  }
}
#endif
