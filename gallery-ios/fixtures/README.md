# iOS fixtures

Cases the shared fixtures (`gallery-android/fixtures`, recorded from Dart) have none for. Written by hand, so each one says where
its answer comes from. They may not go into the shared folder: a new suite there fails Android's coverage test.

| File | What | Source of the answers |
| --- | --- | --- |
| `actions.json` | Surfaces without a row in Android's actions-per-surface table, trash off, tags off, read-only mode | `GeneralBottomSheet` with a timeline origin other than main; `delete.action.dart` |
| `images/` | One picture in every format a server or a library may send, run by `DecodeTests` | The Android app's (`core/image/src/androidTest/assets`), byte for byte. 120 by 80 in four colors, or turned into it; `quad.jxl` is 16 by 16, and `turned.dng` has no raw data, only a preview |
| `albums_contract/` | What current Gallery, an older Gallery and stock Immich answered to each album change, run by `AlbumContractTests` | Android's recordings (`gallery-android/contracts/collections`, `tools/record_collections.py`), the album files |
| `spaces_contract/` | The same for spaces, run by `SpaceContractTests` | Android's recordings of the same run, the spaces files (create to member changes, add and remove, lists, leave, delete) |
| `space_albums_contract/` | Albums of spaces and their folders: links, folders, the album's place, hiding in the space, unlinking twice, run by `SpaceAlbumContractTests` | Android's recordings of the same run (`gallery-android/contracts/collections`), files 040 to 053 and 068 to 070 without the per-viewer hiding (054 to 057, which the Flutter app has not), copied unchanged |
| `sharing_contract/` | Links, partners and activity: 41 requests to current Gallery, Gallery 5.1 and stock Immich, `world.json` names the ids | Recorded from real servers for Android (`gallery-android/contracts/sharing`, `gallery-android/tools/record_sharing.py`), copied unchanged; replayed by `SharingContractTests` |
| `search_layout_golden/` | `searchLayout` read, edited and written for five stored texts, and `GridGeometry`'s frames and landed centres at 2, 4, 8 and 12 columns, run by `SearchLayoutGoldenTests` | Recorded from the Filters code before the grid engine was extracted (#1425), with `GALLERY_RECORD_GOLDENS=1`; the extraction must reproduce them byte for byte |

A case of `actions.json` names our surface (`ActionSurface`), the space role, the settings, the archetypes of the shared
`appendix-b.json` that are selected, and what is offered, what Delete would do and which add-to picker there is.
