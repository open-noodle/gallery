# App lock

## Problem

Anyone holding an unlocked phone can open Gallery and see every photo on the server. Some Android builds lock an
app behind the device check, but that depends on the vendor's ROM: stock Android and most custom ROMs have no app
lock at all. The locked folder protects a chosen set of photos, not the app.

## Behaviour

App lock is a switch in Settings → Preferences, off by default. When it is on, the app asks for the device's own
check (fingerprint, face, or the screen lock's PIN, pattern or password, whichever the device offers) when:

- the app starts, and
- the app comes back from the background after the chosen time: immediately (the default), 30 seconds, 1, 5 or
  15 minutes.

Until the check succeeds a lock screen covers the app, saying it is locked, with an Unlock button that asks again.
The prompt opens by itself; the button is for after a failed or cancelled attempt. The app stays mounted under the
lock screen, so the page, its scroll position and any half-finished work are there after an unlock.

The check is the one the locked folder already uses (`LocalAuthService` → `local_auth`), with its default prompt
text. `local_auth` falls back from biometrics to the screen lock, so a device without biometrics still works.

Turning app lock on takes one successful check first. A device with no screen lock at all cannot pass one, so the
switch stays off and a message says to set up a screen lock; without this, turning it on could lock the user out.
Turning it off needs no check (the app is already unlocked to reach the setting) and lifts any lock at once.

"Background" is Flutter's `paused` state: the app is no longer visible. Pulling down the notification shade or a
system dialog over the app (`inactive`) does not count, so they never lock it. While the prompt shows, the app may
itself be paused (Android shows the screen lock as a separate activity); leaving and returning then is not counted,
or a successful unlock would lock the app again at once. Only one prompt shows at a time.

## Mobile

Everything is in `mobile/lib/gallery/app_lock/`:

- `app_lock.provider.dart`: `appLockSettingsProvider` (the switch and the timeout, read from and written to the
  `Store`) and `appLockProvider`, whose state is `locked` and `authenticating`. It starts locked when app lock is
  on, records when the app went to the background, and on return locks if the time away reached the timeout, then
  asks. The clock is a provider (`appLockClockProvider`) so tests set the time.
- `app_lock_overlay.widget.dart`: `AppLockOverlay`, a `Stack` of the app and, while locked, the lock screen. It
  listens to the app lifecycle with an `AppLifecycleListener` of its own, so `ImmichAppState`'s lifecycle switch
  is untouched, and asks once after the first frame on a cold start.
- `app_lock_setting.dart`: the Preferences section: the switch, and the timeout menu while it is on.

The settings are two fork `StoreKey`s in the 90000 block: `appLockEnabled<bool>` (90011) and
`appLockTimeout<int>` (90012, in seconds). An unknown stored timeout reads as immediately. Nothing is sent to the
server.

## Upstream files

Against `refs/upstream/v3.4.2`:

- `mobile/lib/main.dart`: +8 −4 before, +9 −4 now (the import; `AppLockOverlay` wraps `GalleryHeroScope` in the
  `MaterialApp.router` builder, one line changed).
- `mobile/lib/domain/models/store.model.dart`: +19 −2 before, +22 −2 now (the two keys and their comment).
- `mobile/lib/widgets/settings/preference_settings/preference_setting.dart`: +2 −1 before, +3 −1 now (the import;
  `AppLockSetting` added to the list, one line changed).

## Version pairings

App lock is local to the app and adds no API, so every server pairing (older Gallery server, stock Immich) behaves
the same. An older Gallery app ignores the two store ids, so a downgrade simply has no app lock.

## Strings

Ten keys in `i18n/gallery/` (`app_lock*`), in English and the nine maintained locales. The times are ICU plurals
(`app_lock_seconds`, `app_lock_minutes`), so each locale gets its own plural forms. The unlock prompt reuses
upstream's `please_auth_to_access`.

## Tests

`mobile/test/gallery/app_lock/`:

- `app_lock_test.dart`: the lock: off never asks; on starts locked; a 60 s timeout stays unlocked after 59 s and
  locks after 60 s; the default timeout locks on every return; a failed, cancelled or throwing prompt keeps the lock
  and the next unlock asks again; one prompt at a time, and the prompt pausing the app does not lock it again; turning
  it off lifts the lock without a prompt; the store ids and an unknown stored timeout.
- `app_lock_widget_test.dart`: the overlay covering the app with the app still mounted, asking by itself, the
  Unlock button after a failure, covering again after a real lifecycle round trip (`paused` then `resumed`), never
  covering when off; the setting asking before turning on, staying off after a refused prompt, refusing without a
  screen lock and saying why, turning off without a prompt, and the timeout menu.

## Known limits

- The recent-apps screen shows the app's last frame. Hiding it (Android's `FLAG_SECURE`) also blocks screenshots and
  screen recording everywhere in the app, which is a separate decision.
- The share-to-Gallery flow opens the app and is locked like any other start.
