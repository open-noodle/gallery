# Mobile notifications: opt-out notifications that bring people back

Status: draft, 2026-12-14. Native apps only (`gallery-ios/`, `gallery-android/` on `feat/native-apps`); the Flutter app is out of scope.

## Why

People should open Gallery more often: a new memory, new photos in a space someone shares with them, a cleanup waiting, a backup that failed. Each of these is a reason to come back, so the apps should say so. The other half of the brief is equally firm: everyone must be able to turn any kind of notification off, easily, without turning off the app.

Success: people who allow notifications open the app more often, and the notifications are rare and relevant enough that few of them turn them off again.

## Goals

- A Notifications screen on iOS and Android with one switch per kind of notification.
- Per-space control over new-photo notifications.
- "Seen in one place, quiet everywhere": a notification read in the web's bell never fires on the phone, and one opened or dismissed on the phone is marked read on the server (and so disappears from the web bell and from the user's other phones).
- Opting out is possible at the moment of annoyance: from the notification itself, not only from settings.

## Non-goals

- Real-time push (APNs / FCM, a relay service). Notifications arrive when the OS next gives the app background time: on iOS that can be hours. The owner accepted this on 2026-12-14. Nothing here should make adding push later harder.
- Web settings for these notifications in the first version (the web bell shows the rows; it does not configure them).
- The Flutter app.

## Anti-goals (a failure even if it works)

- Noise: one notification per photo, the same event twice, an event already seen on the web, a daily nag when there is nothing to do.
- Changing the experience of users who never allowed notifications on a phone: no new rows in their web bell, no emails.
- Breaking stock Immich apps or older Gallery apps that read `GET /notifications`.
- A notification on a locked screen that shows a private file name or image the user could not otherwise see.

## Kinds in the first version

| Kind | Source | Default once the user allows notifications | Per space? |
| --- | --- | --- | --- |
| New photos in a space | server | on | yes (on / off per space) |
| Invited to a space | server | on | no |
| New memory | server | once a week (user can pick daily, weekly or off) | no |
| Daily cleanup reminder | server | off | no |
| Backup failed | phone | on | no |
| Backup completed | phone | off | no |

Later (designed for, not built): new photos of a favourite person, people-review suggestions, storage low (phone or server quota), new server version, weekly "years ago". Also later: surfacing upstream's existing rows (album invite / album update, `AlbumInvite` / `AlbumUpdate`) on the phone.

## Approaches considered

- **A. Everything on the phone.** Background runs diff the synced data and post local notifications; settings per device. No server change and no version-mixing work, but the logic is written twice (Swift, Kotlin) and nothing ties phone and web together.
- **B. The server decides, the phone delivers (chosen).** Server-known events become rows in Immich's existing per-user `notification` table (it has `readAt`, an unread filter and a web bell, `NotificationPanel.svelte`). The phone fetches unread rows in its background run, shows each once, and marks it read when opened or dismissed. Phone-only facts (backup) stay local notifications. Chosen by the owner because it de-duplicates across web and phones: read anywhere means quiet everywhere.
- **C. Real push through a relay.** Rejected for now: delay is acceptable, and push needs Apple/Google credentials a self-hosted server cannot hold.

## Design

### Turning it on

Nothing is created for a user until they allow notifications on a phone. The app asks for the system permission at a moment of value, not at first launch: after the first backup completes, or when the first memory appears (Android 13+ `POST_NOTIFICATIONS` is asked at the same moments). When the user allows, the app writes the default settings above to the server. Until then the server holds no settings row for the user and creates no Gallery notification rows for them, so web-only users see no change.

The existing permission-only screen (`gallery-ios/Sources/FeatureSettings/NotificationScreen.swift`, Android's counterpart in `feature/settings`) grows into the full screen:

```
Notifications
  System permission ............. Allowed   [Open Settings]
  Spaces
    New photos in a space ...................... [on]
      Family · Holidays 2026 · Book club   >     (per-space list)
    Invited to a space ......................... [on]
  Memories
    New memory .............. [Weekly ▾]  (Daily · Weekly · Off)
  Cleanup
    Daily cleanup reminder ..................... [off]
  Backup (this device)
    Backup failed .............................. [on]
    Backup completed ........................... [off]
```

When permission is denied, the switches are shown disabled under the existing "allow in Settings" row.

Each space's page also gets a bell (New photos: on / off) that writes the same per-space setting.

### Settings storage (server)

- User-level switches: a new fork table, e.g. `notification_setting` (`userId` FK to `user.id` ON DELETE CASCADE, one boolean per server-sourced kind except memories, `memoryFrequency` text `daily` | `weekly` | `off`, the watermarks `memoryNotifiedAt` and `cleanupRemindedAt`, `lastSeenAt`, `createdAt`/`updatedAt`). No row means "never allowed notifications on a phone": nothing is created. Rule 1: this is a fork table keyed to an Immich id, not a new key in upstream's `user_metadata`; its FK is listed in `server/src/schema/gallery-upstream-fks.json`.
- Per-space switch: a new column on the fork table `shared_space_member`, e.g. `notifyNewAssets boolean default true`. It only matters when the user-level "New photos in a space" switch is on.
- Endpoints: `GET` / `PUT` for the caller's settings, and the per-space switch on the caller's own membership. A fork controller under `server/src/gallery/`. A member can only change their own row.
- Backup switches are device facts and stay in the app's local settings.

### Creating rows (server)

All rows go into upstream's `notification` table with `type = Custom` and the Gallery kind in `data`, e.g. `{ "gallery": { "kind": "spaceNewAssets", "spaceId": "…", "actorId": "…", "count": 23 } }`. `title` and `description` hold an English rendering. Why `Custom`: stock Immich web and apps, and older Gallery apps, decode it and show the title and text; a new enum value would be a type they cannot decode (rule 2). `NotificationType` stays upstream's.

- **New photos in a space.** When assets are added to a space (`SharedSpaceService.addAssets`, album links into a space, and any other path that adds assets to a space), queue a debounced job per (space, recipient), following upstream's album-update pattern (`removeJob` + delayed `queue` in `notification.service.ts`). When it fires it writes one row summarising everything added since the recipient's last row for that space: "Anna added 23 photos to Family" (or "Anna and 2 others…"). Recipients: members other than the adder whose user-level switch and per-space switch are on. Rows are never edited after they are written: each batch is a new row, and the phone collapses a space's unread rows into one notification (see Delivering). Only paths with a human actor notify: adding assets, linking or contributing an album. External-library scans into library-linked spaces (`shared_space_library`) and face-match auto-adds do not notify in this version.
- **Invited to a space.** When a member is added, one row for them if their switch is on.
- **New memory.** A daily job, separate from generation (`memory.service.ts` prepares memories days ahead, each with `showAt`/`hideAt` on UTC day boundaries, so the notification keys on `showAt`, not on the generation run). For `daily` users: one row on each UTC day that has memories becoming visible. For `weekly` users (the default): one row per 7 days, on the day in the coming week whose visible memories are richest (most assets, then most years back), chosen from the memories already prepared; `memoryNotifiedAt` keeps it to one per week. The row names the best memory ("5 years ago today: 48 photos") and deep-links to it. All memory types count.
- **Daily cleanup reminder.** A daily job writes one row per opted-in user when the cleanup queues (`server/src/gallery/services/cleanup.service.ts`) gained items since that user's last reminder: "12 new photos to tidy up". The queues are standing backlogs that are rarely empty, so reminding on the backlog itself would nag every day; the watermark (`cleanupRemindedAt` on `notification_setting`) prevents that. At most one per day; an unread previous reminder is deleted when a new one is written.

No emails are sent for any of these.

### Delivering on the phone

- **Phone liveness.** Every background run and foreground start calls the settings `GET`, which stamps `lastSeenAt` on the user's `notification_setting` row. The server creates no rows for a user whose `lastSeenAt` is older than 30 days, so someone who uninstalled the app or revoked permission stops filling their web bell. A second phone that is allowed notifications writes defaults only when no row exists; it never resets another phone's choices. When a phone sees permission revoked, it stops polling (and so stops stamping).
- The background runs the apps already have (iOS `BGTaskScheduler` in `gallery-ios/Sources/FeatureBackup/System.swift`; Android WorkManager in `app/.../background/AndroidJobs.kt`) also call `GET /notifications?unread=true`, keep the rows whose `data.gallery.kind` the app knows, and post one local notification for each row not posted before. The app stores the ids it has posted.
- Unread space rows for the same space collapse into one notification (iOS: same identifier per space, `threadIdentifier` = space; Android: tag = space id with `setOnlyAlertOnce`), its text summing the rows ("Anna and Tom added 40 photos to Family"). A later batch updates that notification silently; it alerts again only once the previous one was opened or dismissed. Opening, dismissing or "Turn off" marks every row behind it read.
- Text is rendered on the phone from `data` in the user's app language; the server's English `title` is the fallback.
- Opening the notification deep-links to its target (the space, the memories, cleanup) and marks the row read (`PUT /notifications/{id}` with `readAt`). Dismissing it also marks it read (iOS: a category with `customDismissAction`; Android: `deleteIntent`).
- Each notification has a "Turn off" action that turns off that kind (for a space: that space) and marks the row read.
- On each run, and when the app comes to the foreground, notifications already posted whose rows are now read or gone are withdrawn (iOS `removeDeliveredNotifications`, Android `cancel`), so reading on the web clears the phone.
- Android: one notification channel per kind, so the system's per-channel switches also work. The existing backup channels keep their ids.
- Lock screen: show text only, never a thumbnail and never a file name.

### Backup (phone only)

The existing backup notices (`BackupNotifications.kt`, iOS equivalent) gain two switches: "Backup failed" (on) and "Backup completed" (off). They are local notifications and never create server rows.

## Where it lands

The server half (table, column, endpoints, producers, capability flag, revert and matrix tests) goes to `main` as its own PR: it creates nothing until an app writes a settings row, so it is safe to ship ahead of the apps. The app halves land on `feat/native-apps`. (Builder's call; owner may override.)

## Versions and compatibility (rule 6)

- **New app, older Gallery server or stock Immich:** the server does not advertise the feature (a new entry in the capabilities the apps already read, e.g. `ServerFacts`), so the app shows only the Backup section. It fails closed: no settings calls, no polling.
- **Older Gallery app, new server:** the old app never writes a settings row, so nothing is created for users who only use it. A user with both an old and a new phone gets rows; the old app does not deliver them, and the web bell shows them as `Custom` notifications.
- **Stock Immich clients:** `Custom` rows are shown as plain notifications with title and text; nothing fails to decode.
- **Web:** the bell shows the rows; marking them read there silences the phone.

## Switching back to Immich (rule 3)

`scripts/revert-to-immich.sql` drops `notification_setting`, drops `shared_space_member.notifyNewAssets` with the table it lives on (already fork), and deletes `notification` rows whose `data` carries a `gallery` key. The new migrations' `down()` drop the table and column; there is nowhere upstream to move notification settings back to.

## Tests that must exist

- Server unit tests for each producer: debounce and merge of space rows, recipients exclude the adder and opted-out members, one memory row per day, no cleanup row when empty.
- An enumerating medium matrix (rule 7) for the settings writes: actor (each space role, non-member, server admin who is not a member) x operation (read/write own user settings, set own per-space switch, set another member's per-space switch). Only the member themself may change their row.
- A medium test that every recipient of a space row can see the space (no row for a removed member).
- Revert spec covers the new table, column and rows.
- App tests: deduplication of posted ids, withdrawal of read rows, "Turn off" action, capability gating against an older server.

## Left to the builder

- Exact table and column names, the capability name, and the debounce window (upstream's album update uses a short delay; a few minutes is a reasonable start).
- Where the space bell sits on each platform's space page.
- How many posted ids the apps keep, and for how long.
- Copy for each kind (English in `i18n/gallery/en.json` plus the nine maintained locales).

## Decisions and their reasons

- Memories notify weekly by default, with a per-user choice of daily, weekly or off: a library of a few years has an "On this day" memory almost every day, and a daily default would nag. (Owner, 2026-12-14.)
- Opt-out after permission rather than opt-in per kind: the point is reach, and the system permission prompt is the real consent. (Owner, 2026-12-14.)
- Server rows plus phone delivery (B) rather than phone-only (A): de-duplication across web and phones. (Owner, 2026-12-14.)
- No push in this version: delay of hours is acceptable. (Owner, 2026-12-14.)
- Per-space setting is on / off only. "Only when I'm in them" was dropped for now: the server has no reliable notion of which person in a space is the viewer. (Builder's call during design.)
- Server rows are immutable; the phone collapses a space's rows into one notification. Avoids the phone missing an edited row (`NotificationDto` has no `updatedAt`). (Builder's call.)
- Cleanup reminds only on new items since the last reminder, not on the standing backlog. (Builder's call.)
- Only human-actor adds notify; library scans and face-match auto-adds do not. (Builder's call.)
- Rows stop after 30 days without a phone checking in (`lastSeenAt`). (Builder's call.)
- `Custom` type with a `data.gallery.kind` payload, so no upstream enum changes and stock clients decode every row. (Builder's call during design.)
