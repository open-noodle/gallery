#if canImport(UIKit)
import CoreAPI
import GalleryStrings
import SwiftUI
import UIDesign
import UIMotion
import UniformTypeIdentifiers

/// The settings' page of the bar: the bar as it will look, with places dragged into it, along it and out of it, and the same as
/// a list for whoever does not drag (VoiceOver, Voice Control). Each change is saved at once, and the bar follows it.
public struct BarScreen: View {
  private let settings: AppSettingsPort
  @State private var arrangement: BarArrangement
  /// What is being dragged, from the bar or from the list.
  @State private var dragging: ShellPlace?
  /// Put into the bar while it is dragged over it: it leaves again if the drag goes elsewhere.
  @State private var trying: ShellPlace?
  /// A drag is over the bar. A drag let go of elsewhere says nothing, so only this dims the place being dragged.
  @State private var hovering = false
  /// The list's rows are made again after a drop: a row put in while a drag was under way otherwise has no controls.
  @State private var generation = 0
  /// A place that did not fit: the note says why.
  @State private var refused = false
  @Environment(\.strings) private var tr
  @Environment(\.motionPolicy) private var policy

  public init(_ settings: AppSettingsPort, bar: ShellBar) {
    self.settings = settings
    _arrangement = State(initialValue: BarArrangement(bar))
  }

  public var body: some View {
    VStack(spacing: 0) {
      BarPreview(
        places: arrangement.places, dragging: $dragging, hovering: hovering, drop: barDrop,
        earlier: { change({ $0.shift($1, by: -1) }, $0) }, later: { change({ $0.shift($1, by: 1) }, $0) }, remove: remove
      )
      .padding(.horizontal, 14)
      .padding(.vertical, 10)
      list
    }
    .pageColor()
    .navigationTitle(tr(S.setting_nav_bar))
    .inlineTitle()
    .onChange(of: arrangement) { _, now in
      let names = now.chosen.map(\.rawValue), isWide = now.isWide
      // A wide window's bar is arranged apart: the one being looked at is the one changed.
      settings.change { if isWide { $0.barWide = names } else { $0.bar = names } }
      if !now.isFull { refused = false }
    }
  }

  private var list: some View {
    List {
      Section {
        fixedRow(.photos)
        ForEach(Array(arrangement.places.dropFirst().dropLast())) { place in
          row(place).deleteDisabled(place.isFixed).id("\(place.rawValue) \(generation)")
        }
        .onMove { from, to in change { $0.move(fromOffsets: from, toOffset: to) } }
        .onDelete { offsets in
          let middle = Array(arrangement.places.dropFirst().dropLast())
          for at in offsets { remove(middle[at]) }
        }
        fixedRow(.search)
      } header: {
        Text(tr(S.setting_nav_bar_in))
      } footer: {
        Text(tr(S.setting_nav_bar_fixed))
      }
      Section {
        ForEach(arrangement.others) { place in
          Button { add(place) } label: {
            HStack(spacing: 14) {
              Image(systemName: "plus.circle.fill").font(.title3).foregroundStyle(.white, arrangement.isFull ? .gray : .green)
              row(place)
            }
          }
          .foregroundStyle(.primary)
          .accessibilityLabel(tr(place.title))
          .accessibilityHint(tr(S.add))
          .accessibilityIdentifier("bar-add-\(place.rawValue)")
          .onDrag { drag(place) }
        }
        // A list takes drops into its rows this way only.
        .onInsert(of: [UTType.text]) { _, _ in _ = outDrop() }
      } header: {
        Text(tr(S.setting_nav_bar_more))
      } footer: {
        Text(tr(S.setting_nav_bar_full, ["count": .number(arrangement.limit)]))
          .foregroundStyle(refused ? Color.red : Color.secondary)
          .accessibilityIdentifier("bar-full")
      }
    }
    .environment(\.editMode, .constant(.active))
    .scrollContentBackground(.hidden)
    .formWidth()
  }

  private func row(_ place: ShellPlace) -> some View {
    Label(tr(place.title), systemImage: place.symbol).accessibilityIdentifier("bar-row-\(place.rawValue)")
  }

  /// Photos and Search stand where they are.
  private func fixedRow(_ place: ShellPlace) -> some View {
    HStack {
      row(place)
      Spacer()
      Image(systemName: "lock.fill").font(.footnote).foregroundStyle(.secondary).accessibilityHidden(true)
    }
    .moveDisabled(true)
  }

  // MARK: Changes

  private func change(_ edit: (inout BarArrangement, ShellPlace) -> Bool, _ place: ShellPlace) {
    var next = arrangement
    guard edit(&next, place) else { return }
    Haptics.shared.play(.tick)
    withAnimation(policy.move(Motion.snappy)) { arrangement = next }
  }

  private func change(_ edit: (inout BarArrangement) -> Void) {
    var next = arrangement
    edit(&next)
    guard next != arrangement else { return }
    withAnimation(policy.move(Motion.snappy)) { arrangement = next }
  }

  private func add(_ place: ShellPlace) {
    guard !arrangement.isFull else { return refuse() }
    change({ $0.add($1) }, place)
  }

  private func remove(_ place: ShellPlace) { change({ $0.remove($1) }, place) }

  private func refuse() {
    Haptics.shared.play(.reject)
    withAnimation(policy.fade()) { refused = true }
  }

  private func drag(_ place: ShellPlace) -> NSItemProvider {
    dragging = place
    trying = nil
    refused = false
    return NSItemProvider(object: place.rawValue as NSString)
  }

  // MARK: Dropping

  /// Over the bar, at a slot of it: a place of the bar moves there, another one goes in there while it is held over it.
  private func barDrop(_ event: BarPreview.DropEvent) -> Bool {
    guard let place = dragging else { return false }
    switch event {
    case let .over(slot):
      hovering = true
      if arrangement.places.contains(place) {
        var next = arrangement
        if next.move(place, to: slot) { withAnimation(policy.move(Motion.snappy)) { arrangement = next } }
        return true
      }
      guard !arrangement.isFull else {
        if !refused { refuse() }
        return false
      }
      var next = arrangement
      guard next.add(place, at: slot) else { return false }
      trying = place
      Haptics.shared.play(.tick)
      withAnimation(policy.move(Motion.snappy)) { arrangement = next }
      return true
    case .left:
      hovering = false
      // Only what came in with this drag leaves again; what was in the bar stays, as a drag let go of nowhere leaves it.
      if let trying, trying == place {
        var next = arrangement
        next.remove(trying)
        withAnimation(policy.move(Motion.snappy)) { arrangement = next }
        self.trying = nil
      }
      return true
    case .dropped:
      let isIn = arrangement.places.contains(place)
      dragging = nil
      trying = nil
      hovering = false
      generation += 1
      if isIn { Haptics.shared.play(.confirm) }
      return isIn
    }
  }

  /// Onto the list of the others: out of the bar.
  private func outDrop() -> Bool {
    guard let place = dragging else { return false }
    dragging = nil
    trying = nil
    hovering = false
    generation += 1
    guard arrangement.places.contains(place) else { return false }
    guard !place.isFixed else {
      Haptics.shared.play(.reject)
      return false
    }
    remove(place)
    return true
  }
}

/// The bar as the shell draws it: the places in one capsule of glass, Search last. Not the system's bar, which cannot be drawn
/// twice: the same symbols and titles, at the size of a phone's.
struct BarPreview: View {
  enum DropEvent { case over(Int), left, dropped }

  let places: [ShellPlace]
  @Binding var dragging: ShellPlace?
  let hovering: Bool
  let drop: (DropEvent) -> Bool
  let earlier: (ShellPlace) -> Void
  let later: (ShellPlace) -> Void
  let remove: (ShellPlace) -> Void
  @Environment(\.strings) private var tr

  var body: some View {
    GeometryReader { geo in
      HStack(spacing: 0) {
        ForEach(places) { place in item(place, isChosen: place == .photos) }
      }
      .padding(.horizontal, 4)
      .frame(width: geo.size.width, height: geo.size.height)
      .contentShape(.capsule)
      .onDrop(of: [UTType.text], delegate: IntoBar(width: geo.size.width, count: places.count, drop: drop))
    }
    .frame(height: 62)
    .glassEffect(.regular, in: .capsule)
    // As wide as the bar of a phone: about as far from the edges.
    .padding(8)
    .background(.background.secondary, in: .rect(cornerRadius: 26))
    .accessibilityElement(children: .contain)
    .accessibilityIdentifier("bar-preview")
  }

  private func item(_ place: ShellPlace, isChosen: Bool) -> some View {
    let isPinned = place == .photos || place == .search
    return VStack(spacing: 3) {
      Image(systemName: place.symbol).font(.system(size: 20, weight: .medium)).frame(height: 26)
      Text(tr(place.title)).font(.system(size: 10, weight: .semibold)).lineLimit(1)
    }
    .foregroundStyle(isChosen ? AnyShapeStyle(.tint) : AnyShapeStyle(.primary))
    .frame(maxWidth: .infinity, maxHeight: .infinity)
    .opacity(hovering && dragging == place ? 0.35 : 1)
    .contentShape(.rect)
    .modifier(Dragged(place: place, isOn: !isPinned, dragging: $dragging))
    .accessibilityElement(children: .ignore)
    .accessibilityLabel(tr(place.title))
    .accessibilityIdentifier("bar-item-\(place.rawValue)")
    .accessibilityActions {
      if !isPinned {
        Button(tr(S.library_move_earlier)) { earlier(place) }
        Button(tr(S.library_move_later)) { later(place) }
      }
      if !place.isFixed { Button(tr(S.remove)) { remove(place) } }
    }
  }
}

/// Places other than Photos and Search are lifted out of the bar.
private struct Dragged: ViewModifier {
  let place: ShellPlace
  let isOn: Bool
  @Binding var dragging: ShellPlace?

  func body(content: Content) -> some View {
    if isOn {
      content.onDrag {
        dragging = place
        return NSItemProvider(object: place.rawValue as NSString)
      }
    } else {
      content
    }
  }
}

/// Where in the capsule a drag is: its slot, the places being of one width.
private struct IntoBar: DropDelegate {
  let width: CGFloat
  let count: Int
  let drop: (BarPreview.DropEvent) -> Bool

  func dropUpdated(info: DropInfo) -> DropProposal? {
    let slot = Int(info.location.x / max(width / CGFloat(max(count, 1)), 1))
    return DropProposal(operation: drop(.over(min(max(slot, 1), count - 1))) ? .move : .forbidden)
  }

  func dropExited(info: DropInfo) { _ = drop(.left) }
  func performDrop(info: DropInfo) -> Bool { drop(.dropped) }
}
#endif
