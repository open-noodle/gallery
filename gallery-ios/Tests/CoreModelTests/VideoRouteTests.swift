import CoreModel
import Testing

/// `data_saver_video_test.dart`, case by case.
struct VideoRouteTests {
  private func route(original: Bool = false, saver: Bool = true, offered: Bool = true, _ cost: NetworkCost = .unmetered) -> VideoRoute {
    VideoRoute.choose(original: original, dataSaver: saver, offered: offered) { cost }
  }

  @Test func streamsTheSmallCopyOnMobileDataAndOnAHotspot() { #expect(route(.metered) == .dataSaver) }
  @Test func streamsTheNormalVideoOnWiFi() { #expect(route(.unmetered) == .playback) }
  @Test func streamsTheNormalVideoWhenTheUserTurnedTheSwitchOff() { #expect(route(saver: false, .metered) == .playback) }
  @Test func fallsBackWhenTheNetworkCannotBeRead() { #expect(route(.unknown) == .playback) }
  @Test func theOriginalIsTheOriginalOnEveryNetwork() {
    for cost in NetworkCost.allCases { #expect(route(original: true, cost) == .original) }
  }

  @Test func neverAsksAServerThatDoesNotOfferItNorReadsTheNetworkForIt() {
    var read = 0
    func cost() -> NetworkCost {
      read += 1
      return .metered
    }
    #expect(VideoRoute.choose(original: false, dataSaver: true, offered: false, cost: cost) == .playback)
    #expect(VideoRoute.choose(original: false, dataSaver: false, offered: true, cost: cost) == .playback)
    #expect(VideoRoute.choose(original: true, dataSaver: true, offered: true, cost: cost) == .original)
    #expect(read == 0)
  }

  @Test func itIsOnUntilTheUserTurnsItOff() {
    let s = ViewerSettings()
    #expect(s.dataSaver && s.autoplay && s.loop && !s.loadOriginal && !s.originalVideo && !s.tapToNavigate && !s.preferRemote)
  }

  @Test func paths() {
    let id = RemoteId(high: 1, low: 2)
    #expect(VideoRoute.original.path(id) == ["assets", "\(id)", "original"])
    #expect(VideoRoute.playback.path(id) == ["assets", "\(id)", "video", "playback"])
    #expect(VideoRoute.dataSaver.path(id) == ["assets", "\(id)", "video", "data-saver"])
  }
}
