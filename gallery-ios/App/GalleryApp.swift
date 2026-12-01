import CoreModel
import SwiftUI
import UIDesign
import UIMotion

/// Wires everything; the only place that sees implementations (spec 4.1). Sign-in arrives with slice 5.
@main
struct GalleryApp: App {
  var body: some Scene {
    WindowGroup {
      ContentUnavailableView("Gallery Preview", systemImage: "photo.on.rectangle.angled")
    }
  }
}
