import SwiftUI
import WidgetKit

/// Slice 35.
@main
struct Widgets: WidgetBundle {
  var body: some Widget { EmptyWidget() }
}

private struct EmptyWidget: Widget {
  var body: some WidgetConfiguration { EmptyWidgetConfiguration() }
}
