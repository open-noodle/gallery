# iOS fixtures

What only this app replays: pictures it decodes and recordings of servers. Rules are cases of the shared fixtures
(`gallery-android/fixtures`), which both apps replay.

| File | What | Source of the answers |
| --- | --- | --- |
| `images/` | One picture in every format a server or a library may send, run by `DecodeTests` | The Android app's (`core/image/src/androidTest/assets`), byte for byte. 120 by 80 in four colors, or turned into it; `quad.jxl` is 16 by 16, and `turned.dng` has no raw data, only a preview |
| `albums_contract/` | What current Gallery, an older Gallery and stock Immich answered to each album change, run by `AlbumContractTests` | Android's recordings (`gallery-android/contracts/collections`, `tools/record_collections.py`), the album files |
| `spaces_contract/` | The same for spaces, run by `SpaceContractTests` | Android's recordings of the same run, the spaces files (create to member changes, add and remove, lists, leave, delete) |
| `space_albums_contract/` | Albums of spaces and their folders: links, folders, the album's place, hiding in the space, unlinking twice, run by `SpaceAlbumContractTests` | Android's recordings of the same run (`gallery-android/contracts/collections`), files 040 to 053 and 068 to 070 without the per-viewer hiding (054 to 057, which the Flutter app has not), copied unchanged |
| `sharing_contract/` | Links, partners and activity: 41 requests to current Gallery, Gallery 5.1 and stock Immich, `world.json` names the ids | Recorded from real servers for Android (`gallery-android/contracts/sharing`, `gallery-android/tools/record_sharing.py`), copied unchanged; replayed by `SharingContractTests` |
