# Native Android app: map engine

Slice 24 of `specs/2026-12-01-native-android-app-design.md`. Decided 2026-12-01: **MapLibre Native Android, its OpenGL build,
behind `MapEngine` in `ui:map`**, which is the only module that sees it.

| Candidate | Why, why not |
| --- | --- |
| MapLibre Native 13.8.0 (`org.maplibre.gl:android-sdk-opengl`) | Draws the server's styles (`mapLightStyleUrl`, `mapDarkStyleUrl`) as the web and the Flutter app do. BSD-2-Clause. No Google services. Taken |
| The same with Vulkan (`android-sdk`, its default since 12) | 13.1 MB for arm64 instead of 11.1, and a driver question on each Android 11 phone. OpenGL ES 3 is on all of them |
| `maplibre-compose` | A second layer over the same library; we need a `View` with a texture and little else |
| Google Maps, Mapbox | Need a key, an account or Google services; do not draw the server's style |
| osmdroid | Raster tiles only |
| Drawn by ourselves | Vector styles, fonts and labels are what an engine is for |

| Checked | Result |
| --- | --- |
| License | BSD-2-Clause; its geojson and turf Apache 2.0; all on the licenses page. The map's own credits (OpenStreetMap, OpenMapTiles) come from the tiles' attribution and are always shown |
| 16 KB pages | Segments of `libmaplibre.so` are aligned to 0x4000; `nativeAlignmentCheckRelease` covers it |
| Size | `libmaplibre.so` is 11.1 MB on arm64, 4.4 MB compressed. The release for all processors grows from 11.3 to about 42 MB, because libraries lie in it uncompressed; a store or a split per processor sends about a third. 32-bit x86 is no longer shipped (nothing of Android 11 or later runs it; the Flutter app has none either). Measured: `gallery-android/bench/apk-size.tsv` |
| R8 | Works in full mode with the library's own rules, checked in the release build on a device |
| Permissions it would add | `ACCESS_WIFI_STATE` is removed. Location is ours: the app asks for it itself, on a tap, and reads it with Android's `LocationManager` |
| Network | Its HTTP goes through a client of ours (`tileClient`): no cookies, no token, no headers of the session, no certificate, 16 MB for an answer. The address of the style and of what it names is the server's choice, so a server can make the phone ask other hosts, as on the web |
| What it keeps | Tiles in `cacheDir/map` (its ambient cache, 50 MB). It tells which places somebody looked at, so it goes with the session's caches |
| Offline | The style and tiles in its cache show; without a style the photos lie on a plain ground |
| TalkBack | The library's view is hidden from it. The page says what the map shows, has zoom actions, and lists the photos in sight |

## Markers

Not the engine's clustering. It would take all photos as GeoJSON (200,000 are about 20 MB of JSON, parsed on each change), and what a
cluster shows would be chosen in an expression. `MarkerIndex` clusters in plain Kotlin over the arrays of `MapMarkers`: at one whole zoom
the newest photo that is left takes everything within 44 dp, and so on, so clusters do not depend on where the map is, and their picture
is their newest photo. The engine only ever gets the few dozen in sight, each a bitmap. There is no limit of 10,000: the Flutter app's
drops photos at random beyond it (`map.repository.dart`).

## What would change the decision

`MapEngine` is two functions: a map on the screen and a map as a picture. Another engine is another implementation of it, chosen in
`AppGraph`.
