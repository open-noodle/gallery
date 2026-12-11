import CoreModel

/// The view half of the widget catalogue (search spec 6.15). A descriptor in `CoreModel/Search/SearchWidgets.swift` says what
/// a widget is and which of its sizes and picker are its own (`content`, `customPicker`); this holds those views by id. Every
/// other size draws the generic content of that size, and every other picker the generic picker: a widget is one descriptor
/// plus its views, and nothing that lists widgets names one.
///
/// Generic over what it holds, so that its rule is tested without drawing.
struct SearchWidgetViews<Drawn> {
  private var content: [SearchWidgetID: [WidgetSize: Drawn]] = [:]
  private var pickers: [SearchWidgetID: Drawn] = [:]

  init() {}

  /// A view of the widget's own at a size its descriptor declares custom.
  mutating func register(_ id: SearchWidgetID, _ size: WidgetSize, _ drawn: Drawn) { content[id, default: [:]][size] = drawn }

  mutating func registerPicker(_ id: SearchWidgetID, _ drawn: Drawn) { pickers[id] = drawn }

  /// Its own view where the descriptor declares one, else the generic one of the size.
  func content(_ widget: SearchWidget, _ size: WidgetSize, generic: (WidgetSize) -> Drawn) -> Drawn {
    widget.content.isCustom(size) ? content[widget.id]?[size] ?? generic(size) : generic(size)
  }

  func picker(_ widget: SearchWidget, generic: () -> Drawn) -> Drawn {
    widget.customPicker ? pickers[widget.id] ?? generic() : generic()
  }

  /// What descriptors declare custom and no view was registered for: drawn generic until it is.
  func missing(_ catalogue: [SearchWidget] = SearchWidget.all) -> [String] {
    catalogue.flatMap { widget in
      widget.sizes.filter { widget.content.isCustom($0) && content[widget.id]?[$0] == nil }.map { "\(widget.id) \($0)" }
        + (widget.customPicker && pickers[widget.id] == nil ? ["\(widget.id) picker"] : [])
    }
  }
}
