import CoreModel
@_spi(Bench) import FeatureMemories
@_spi(Bench) import FeatureViewer
import UIKit
@_spi(Bench) import UITimeline

/// The scenes past the grid, as the Android bench has them: the viewer, search with its filters, memories, the bar's tabs, and
/// more of the grid (selecting at a nearer level, a pinch into the nearest, two dozen photos trashed). They run in the shell,
/// which `reach` wires.
extension Bench {
  func app(_ v: GridView) -> [Step] {
    var all: [Step] = []
    let t = t, reach = reach

    // The grid, more of it.
    var width = 0
    all.append(
      Step(
        name: "select z2", seconds: 2,
        prepare: {
          await self.far(2)
          width = 0
        },
        frame: { _ in
          // A row at a time, as a finger drawn down the grid.
          let at = v.topPosition
          for i in 0..<5 { v.select(t.index.key(min(t.index.size - 1, at + width + i))) }
          width += 5
        }, end: { v.clearSelection() }))
    all.append(
      Step(
        name: "pinch z2 to z0", seconds: 4,
        prepare: {
          await self.far(2)
          v.begin(pinchAt: CGPoint(x: v.bounds.midX, y: v.bounds.midY))
        }, frame: { s in v.pinch(by: cos(s * 3) > 0 ? 1.03 : 0.971) }, end: { v.endPinch() }))
    var next = 0.0
    all.append(
      Step(
        name: "remove 24", seconds: 3,
        prepare: {
          await self.far(2)
          next = 0
        },
        frame: { s in
          guard s >= next else { return }
          next = s + 0.7
          t.apply(.remove24)
        }))

    // The viewer: in from the grid and back, a photo after another, into one.
    var opened = -1
    all.append(
      Step(
        name: "viewer open and close", seconds: 4,
        prepare: {
          t.model.go(.all)
          await self.far(2)
          opened = -1
        },
        frame: { s in
          // Four, so the last one closes in the scene: one opened as it ends would still be flying.
          let n = Int(s / 1)
          guard n != opened, n < 4 else { return }
          opened = n
          if n % 2 == 0 {
            let key = t.index.key(v.topPosition + 6 + n)
            reach.openViewer(key, v.rect(key))
          } else {
            reach.viewer()?.close()
          }
        }, end: { reach.viewer()?.close() }))
    var turned = -1
    all.append(
      Step(
        name: "viewer page", seconds: 4,
        prepare: {
          await self.closed()
          let key = t.index.key(v.topPosition + 4)
          reach.openViewer(key, v.rect(key))
          await self.pause(1.5)
          turned = -1
        },
        frame: { s in
          let n = Int(s / 0.6)
          guard n != turned else { return }
          turned = n
          reach.viewer()?.benchTurn()
        }))
    all.append(
      Step(
        name: "viewer zoom", seconds: 3, prepare: { await self.pause(0.5) },
        frame: { s in reach.viewer()?.benchZoom(1 + 1.5 * (0.5 - 0.5 * cos(s * 2.4))) },
        end: {
          reach.viewer()?.benchZoom(1)
          reach.viewer()?.close()
        }))

    // Search on the Library: the field comes and goes, is typed in, asks, and its filters change.
    var shown = -1
    all.append(
      Step(
        name: "search open and close", seconds: 4,
        prepare: {
          await self.closed()
          await self.pause(1)
          await self.far(2)
          shown = -1
        },
        frame: { s in
          let n = Int(s / 1)
          guard n != shown else { return }
          shown = n
          n % 2 == 0 ? reach.startSearch() : reach.endSearch()
        }, end: { reach.endSearch() }))
    let words = "mountains by the lake"
    var typed = 0
    all.append(
      Step(
        name: "search type", seconds: 3,
        prepare: {
          reach.startSearch()
          await self.pause(1)
          reach.typing(true)
          await self.pause(1)
          reach.key("")
          typed = 0
        },
        frame: { s in
          // Seven letters a second, as a quick thumb, through the keyboard's way in.
          let n = min(words.count, Int(s * 7))
          guard n > typed else { return }
          reach.key(String(words.dropFirst(typed).prefix(n - typed)))
          typed = n
        },
        end: {
          reach.type("")
          reach.typing(false)
        }))
    var asked = false
    all.append(
      Step(
        name: "search results", seconds: 3,
        prepare: {
          await self.pause(0.8)
          asked = false
        },
        frame: { _ in
          // Asked on the first frame: the results coming in and covering the page are the scene.
          guard !asked else { return }
          asked = true
          reach.changeSearch { $0.submit("dog") }
        }))
    var change = -1
    all.append(
      Step(
        name: "search filters", seconds: 4,
        prepare: {
          reach.changeSearch { $0.clearQuery() }
          await self.pause(1)
          change = -1
        },
        frame: { s in
          let n = Int(s / 0.7)
          guard n != change else { return }
          change = n
          // A quick filter on, another, one off, as a hand going through the bar.
          reach.changeSearch { state in
            switch n % 4 {
            case 0: state.filters.favoritesOnly.toggle()
            case 1: state.filters.mediaType = state.filters.mediaType == .all ? .image : .all
            case 2: state.filters.minRating = state.filters.minRating == nil ? 3 : nil
            default: state.setSort(state.sort == .newest ? .oldest : .newest)
            }
          }
        }))
    all.append(
      Step(
        name: "search fling", seconds: 3,
        prepare: {
          reach.changeSearch { $0 = SearchState() }
          reach.changeSearch { $0.filters.mediaType = .image }
          await self.pause(1.5)
        },
        frame: { s in v.scroll.contentOffset.y += 220 * exp(-s * 1.1) },
        end: { reach.endSearch() }))

    // Memories: the lane over the top of the grid, one opened from its card, played through, and back into its card.
    all.append(
      Step(
        name: "memory lane", seconds: 3,
        prepare: {
          await self.density(2)
          v.toTop()
          await self.pause(1)
        },
        frame: { s in reach.lane()?.benchSlide(sin(s * 2.1) * 14) }))
    all.append(
      Step(
        name: "memory open", seconds: 3,
        prepare: {
          await self.pause(0.5)
          asked = false
        },
        frame: { _ in
          guard !asked else { return }
          asked = true
          reach.lane()?.benchOpen(0)
        }))
    var shot = -1
    all.append(
      Step(
        name: "memory play", seconds: 4,
        prepare: { shot = -1 },
        frame: { s in
          let n = Int(s / 0.6)
          guard n != shot else { return }
          shot = n
          MemoryViewController.shown?.benchNext(memory: n % 4 == 3)
        }))
    all.append(
      Step(
        name: "memory back", seconds: 2,
        prepare: { asked = false },
        frame: { _ in
          guard !asked else { return }
          asked = true
          MemoryViewController.shown?.benchLeave()
        }))

    // The bar: each tab in front in turn, the first time and again.
    var tab = -1
    let tabs = ["albums", "spaces", "library", "photos"]
    all.append(
      Step(
        name: "tab cycle", seconds: 4.8,
        prepare: { tab = -1 },
        frame: { s in
          let n = Int(s / 0.6)
          guard n != tab else { return }
          tab = n
          reach.tab(tabs[n % tabs.count])
        },
        end: { reach.tab("photos") }, onGrid: false))
    return all
  }

  /// Until the viewer has flown back: one still closing takes no new photo, and what is done to it stops it leaving.
  func closed() async {
    for _ in 0..<40 where reach.viewer() != nil { await pause(0.05) }
  }
}
