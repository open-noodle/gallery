import SwiftUI

/// The hidden panel: hold the Photos title, or launch with -panel 1.
struct PanelView: View {
  let app: Model
  @Bindable private var p = Proto.shared
  @Environment(\.dismiss) private var dismiss

  var body: some View {
    NavigationStack {
      Form {
        Section("App state") {
          Picker("State", selection: $p.mode) { ForEach(AppMode.allCases, id: \.self) { Text($0.label).tag($0) } }
        }
        Section {
          Button("Go offline") { p.mode = .offline }.disabled(app.offline)
          Button("Take a photo") { later { app.take() } }
          Button("Take six") { later { app.take(6) } }
          Button("Reconnect") { later { app.reconnect() } }.disabled(!app.offline && app.store.waiting().isEmpty)
        } header: { Text("Without the server") } footer: { Text("Go offline, take photos, then reconnect. They stay where they are while they upload.") }
        Section("Look") {
          Picker("Library page", selection: $p.look) { ForEach(LibraryLook.allCases, id: \.self) { Text($0.label).tag($0) } }
          Picker("Second tab", selection: $p.albumsInDock) {
            Text("Spaces").tag(false)
            Text("Albums").tag(true)
          }
          Picker("Theme", selection: $p.theme) {
            Text("System").tag(0)
            Text("Light").tag(1)
            Text("Dark").tag(2)
          }
        }
        Section("Try") {
          Toggle("200,000 photos", isOn: $p.big)
          Toggle("View only", isOn: $p.readOnly)
          Toggle("Right to left", isOn: $p.rtl)
          Toggle("Reduced motion", isOn: $p.reduced)
          Toggle("Haptics", isOn: $p.haptics)
          Toggle("Frame meter", isOn: $p.fps)
        }
        Section("Open decisions") {
          Picker("Dates and zooming", selection: $p.dates) {
            Text("Headings, as before").tag(0)
            Text("Labels when dense").tag(1)
            Text("Labels everywhere").tag(2)
          }
          Picker("D9. How a photo lands", selection: $p.landing) {
            Text("Energetic, like today").tag(0)
            Text("In between").tag(1)
            Text("Soft").tag(2)
          }
          Picker("D12. Reduced motion", selection: $p.reducedKeepsFades) {
            Text("Keeps short fades").tag(true)
            Text("Nothing at all").tag(false)
          }
          Picker("D6. Pinch in Months and Years", selection: $p.pinchInForMore) {
            Text("Together for more").tag(true)
            Text("Apart for more").tag(false)
          }
          Picker("D6. Headings when zoomed out", selection: $p.alwaysDays) {
            Text("Day, month, year").tag(false)
            Text("Always days").tag(true)
          }
          Picker("D6. Years on a wide iPad", selection: $p.yearColumns) {
            Text("2 columns").tag(2)
            Text("3 columns").tag(3)
          }
        }
        Button("Reset everything", role: .destructive) { p.reset() }
      }
      .navigationTitle("Prototype")
      .navigationBarTitleDisplayMode(.inline)
      .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done", systemImage: "checkmark") { dismiss() } } }
    }
    .presentationDetents([.medium, .large])
  }

  private func later(_ f: @escaping () -> Void) {
    dismiss()
    DispatchQueue.main.asyncAfter(deadline: .now() + 0.5, execute: f)
  }
}

struct AccountSheet: View {
  let app: Model
  @Environment(\.dismiss) private var dismiss
  var body: some View {
    NavigationStack {
      List {
        Section {
          HStack(spacing: 16) {
            Text("P").font(.title.weight(.bold)).foregroundStyle(.white).frame(width: 64, height: 64).background(Color.accentColor.gradient, in: .circle)
            VStack(alignment: .leading) {
              Text("Pierre").font(.title3.weight(.bold))
              Text("demo server").foregroundStyle(.secondary)
            }
          }
        }
        Section("Storage") {
          ProgressView(value: 0.42)
          Text("42 GB of 100 GB").foregroundStyle(.secondary)
        }
        Section {
          Label("Backup", systemImage: "arrow.clockwise.icloud")
          Label("Settings", systemImage: "gearshape")
          Label("Free Up Space", systemImage: "internaldrive")
          Label("Logs", systemImage: "doc.text")
        } footer: { Text("These screens come later.") }
        Button("Prototype panel") {
          dismiss()
          DispatchQueue.main.asyncAfter(deadline: .now() + 0.5) { app.panel = true }
        }
      }
      .navigationTitle("Account")
      .navigationBarTitleDisplayMode(.inline)
      .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done", systemImage: "checkmark") { dismiss() } } }
    }
  }
}
