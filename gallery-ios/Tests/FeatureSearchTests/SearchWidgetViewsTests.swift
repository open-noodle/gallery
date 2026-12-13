import CoreModel
@testable import FeatureSearch
import Testing

/// The view half of the catalogue: a widget's own view at the sizes it declares, the generic one everywhere else.
struct SearchWidgetViewsTests {
  @Test func ownViewsWhereDeclaredGenericElsewhere() {
    var views = SearchWidgetViews<String>()
    views.register(.people, .small, "faces")
    // Favorites declares no size of its own, so a view registered for it is not drawn.
    views.register(.favorites, .tile, "heart")
    let people = SearchWidgetID.people.descriptor, favorites = SearchWidgetID.favorites.descriptor
    let generic = { (size: WidgetSize) in "generic \(size)" }
    #expect(people.sizes.map { views.content(people, $0, generic: generic) } == [
      "generic tile", "faces", "generic medium", "generic large",
    ])
    #expect(views.content(favorites, .tile, generic: generic) == "generic tile")
    #expect(views.picker(people) { "list" } == "list" && views.picker(SearchWidgetID.camera.descriptor) { "list" } == "list")
    views.registerPicker(.people, "faces grid")
    views.registerPicker(.camera, "camera")
    #expect(views.picker(people) { "list" } == "faces grid" && views.picker(SearchWidgetID.camera.descriptor) { "list" } == "list")
  }

  @Test func whatIsStillDrawnGenericIsListed() {
    var views = SearchWidgetViews<String>()
    let people = [SearchWidgetID.people.descriptor]
    #expect(views.missing(people) == ["people small", "people medium", "people large", "people picker"])
    for size in WidgetSize.allCases { views.register(.people, size, "faces") }
    views.registerPicker(.people, "faces grid")
    #expect(views.missing(people) == [])
  }
}
