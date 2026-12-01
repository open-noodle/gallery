# Replacing the Flutter app on Android: notes

Collected on 2026-12-01 while writing [`../2026-12-01-native-android-app-design.md`](../2026-12-01-native-android-app-design.md). The owner decided that replacing the Flutter app is considered only after a long period of testing the native app beside it, in a spec of its own. These are findings from reading code, not decisions.

## What an in-place update would have to carry

- Session: token, server address and endpoint, device id, current user, headers, cookies and certificate alias (`immich.ssl`), AndroidKeyStore `client_cert`, PIN (secure storage), locale.
- Device rows: album choice, linked album, checksum, previous checksum, unsupported flag, trash records with source. Hashes are matched by id, name and modified time, because Flutter stores neither generation nor size; size is recorded on the first scan and matched rows are re-hashed at low priority before their device copy may be freed. The MediaStore marker is dropped and a full scan runs.
- Every setting, including legacy StoreKey ids and moved keys; `StoreKey` 4, 114, 126, 137, 138 and 90001 to 90010.
- Widgets: `HomeWidgetPreferences`, each widget's own settings; receivers keep their names through aliases and each placed widget gets a refresh job. The plain-text widget token is encrypted and the old copy wiped later.
- `app_flutter/library_cleanup/*.json` (unapplied marks).
- Notification channel ids, so users' choices hold. Background-worker preferences. Unfinished downloads are finished or reported.
- Read with the WAL, off the main thread, with the bundled SQLite. No job starts until it commits; unknown queued worker classes must not crash startup. Then `DELETE /sync/ack` and a full sync.

## Also found

- The Flutter token keeps its server sync checkpoints. An empty database with that token receives only changes, so checkpoints must be reset first. The reverse holds for a Flutter hotfix taking over again: a Flutter release before any rollout must learn to reset checkpoints when it finds the native app's marker.
- Widgets, pinned icons and queued jobs are stored by class name (`app.alextran.immich.*`), so names need aliases and old jobs need cancelling.
- A Play update cannot be downgraded: Flutter's files stay untouched for several releases, version codes leave room for a Flutter hotfix, and the rollout is staged.
- Upgrade tests: several released versions, placed widgets, pinned icon, granted permissions, a queued Flutter job, a killed migration, a very old database, an unreadable one.
