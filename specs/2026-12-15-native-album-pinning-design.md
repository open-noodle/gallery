# Album pinning in the native apps

Upstream Immich v4 added album pinning (immich-30893): an album's owner pins it, and pinned albums are listed first. The
upstream Flutter app has the whole feature. Since the v4 port, the native apps (`gallery-ios/`, `gallery-android/`) store
`remote_album.is_pinned` and request `AlbumsV3`, but show nothing. This change adds the visible part to both apps, the same
in each. The owner approved the look from the prototype on 2026-12-15:
<https://claude.ai/artifact/4EmWEB8qf1hVKYftvuxHt9>.

## Behaviour

- **Order.** The albums list puts pinned albums first, then the rest, each part in the chosen sort and direction. This is
  upstream's `RemoteAlbumService.sortAlbums`: a stable `sortedBy(isPinned ? 0 : 1)` after the sort and its reversal. It
  applies under every quick filter (All, Shared with me, My albums) and in both grid and list views. Searching the album
  list keeps the same order.
- **Badge.** In grid view, a pinned album's cover has a small surface-coloured circle with an accent pin in its top-right
  corner (upstream `album_tile.dart`: 6 pt inset, 14 pt glyph, light shadow). In list view, a small accent pin follows
  the title. Its accessibility label is `pinned_album`.
- **Action.** "Pin album" / "Unpin album" (`pin_album`, `unpin_album`) is added to the album page's options menu (iOS ⋯,
  Android ⋮), just above Options, where upstream puts it. It is shown only when both are true:
  - the viewer owns the album;
  - the server's `featureLevel` is at least 4 (`ServerFeatureLevel.albumPinning`), the same gate the apps already use
    to request `AlbumsV3`.

  Like the other menu items it follows the album access rules: it is offered while offline, and disabled with the usual
  hint.
- **Write.** `PATCH /albums/{id}` with `{"isPinned": <bool>}` (`UpdateAlbumDto.isPinned`). After a successful write the
  local `remote_album.is_pinned` is updated straight away, the same way the apps already handle other album edits, so the
  list reorders without waiting for sync. On failure the album is left unchanged, and the app shows the existing "unable
  to update album info" error.
- **No toast** on success: the album moving to the top is the confirmation. Upstream shows none either.
- **Not included:** a long-press "Pin album" on the iOS list. Android has no long-press menu there, and the apps keep the
  same behaviour.

All strings already exist upstream (`pin_album`, `unpin_album`, `pinned_album`), so no overlay strings are added.

## Version pairings

| Pairing | What the user sees |
| --- | --- |
| New app, Gallery server with album pinning (rolling v4, featureLevel ≥ 4) | The full feature. |
| New app, older Gallery server (5.11.x, featureLevel 2) | No menu item. `AlbumsV3` is not requested, `is_pinned` stays false, so there are no badges and the order is unchanged. |
| New app, stock Immich v4 server | Same as a Gallery server with pinning: the gate is Immich's own feature level. |
| Old native app, new server | No change. Pinned albums arrive in the database and are not shown. |
| Upstream Flutter app on the same account | The same albums show as pinned, in the same order. |

## Shared fixture

The order is shared behaviour, so a fixture pins it. `gallery-android/fixtures/album_sort/album_sort.json` is exported
from upstream's `RemoteAlbumService.sortAlbums` by `mobile/test/gallery/native_fixtures/album_sort_fixture_test.dart`.
It covers every sort mode × both directions × a mix of pinned and unpinned albums, including ties. Both apps replay it.

## Tests

Each app gets tests for:

- the pinned-first order (the fixture);
- the menu gate: owner × non-owner × featureLevel 3 / 4;
- the write: a success updates the local row and the list order; a failure leaves both unchanged;
- the badge in grid and list views.

Each test is checked to fail with its feature removed. Both apps are then driven on the simulator and the emulator against
a rolling v4 server and a 5.11 server.
