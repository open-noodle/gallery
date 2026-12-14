# Mobile notifications: opt-out notifications that bring people back

Status: approved 2026-12-14 (r2, revised after review). Native apps only (`gallery-ios/`, `gallery-android/`); everything ships on `main` in one branch; the Flutter app is out of scope.

## Why

People should open Gallery more often: a new memory, new photos in a space someone shares with them, a cleanup waiting, a backup that failed. Each is a reason to come back, so the apps should say so. Equally firm: everyone must be able to decide whether and when they are notified, per kind and per space, and turn any of it off without turning off the app.

Success: people who allow notifications open the app more often, and the notifications are rare and relevant enough that few of them turn them off again.

## Goals

- A Notifications screen on iOS and Android: one control per kind, per space, how often (memories), and when (delivery hours).
- "Seen in one place, quiet everywhere": a notification read in the web's bell or by opening the thing it is about never fires on a phone; one opened or dismissed on a phone is marked read on the server and disappears from the web bell and the user's other phones.
- Opting out at the moment of annoyance: "Turn off" and "Mute for a week" on the notification itself.
- New kinds of notification can be added later without a migration per kind, and older apps stay correct when a newer server adds one.

## Non-goals

- Real-time push (APNs / FCM, a relay). Notifications arrive when the OS next gives the app background time: iOS `BGTaskScheduler` refresh (it backs off up to 4 h), Android `JobScheduler` (every 6 h, hourly on a charger; `Schedule.kt`). Accepted by the owner. The device table below is where a push token goes later.
- Web settings for these notifications in this version. The web bell shows the rows; it does not configure them. There is no "phone only, not the web bell" choice: when a user's phone is active, their web bell gets the same rows.
- The Flutter app.

## Anti-goals (a failure even if it works)

- Noise: one notification per photo, the same event twice, a flood after days offline, an event already seen on the web or in the app, a daily nag about a standing backlog.
- Changing anything for users who have no phone with notifications allowed: no rows in their web bell, no emails.
- Breaking stock Immich clients or older Gallery apps.
- Private details on a locked screen: names of people or spaces, file names, images.

## Kinds in the first version

| Kind (`kind` key) | Source | Values | Default |
| --- | --- | --- | --- |
| New photos in a space (`spaceNewAssets`) | server | on / off, plus per space: on / off / muted until | on; each space on |
| Invited to a space (`spaceInvite`) | server | on / off | on |
| New memory (`memory`) | server | daily / weekly / off | weekly |
| Cleanup reminder (`cleanup`) | server | on / off | off |
| Backup failed (`backupFailed`) | phone | on / off | on |
| Backup completed (`backupCompleted`) | phone | on / off | off |

Later (the model below absorbs them without a migration): new photos of a favourite person (scoped per person), people-review suggestions, storage low, new server version, weekly "years ago", and upstream's own `AlbumInvite` / `AlbumUpdate` rows on the phone.

## Approaches considered

- **A. Everything on the phone.** Background runs diff synced data and post local notifications; settings per device. No server work, but logic twice (Swift, Kotlin) and no link between phone and web.
- **B. The server decides, the phone delivers (chosen).** Server-known events become rows in Immich's per-user `notification` table (it has `readAt`, an unread filter and the web bell). Phones fetch unread rows in their background runs and post them; reading anywhere marks the row read. Phone-only facts (backup) stay local. Chosen by the owner for the cross-device de-duplication.
- **C. Real push through a relay.** Rejected for now: hours of delay are acceptable, and push needs Apple/Google credentials a self-hosted server cannot hold.

## Control: whether and when

| Control | Where it is stored | Scope |
| --- | --- | --- |
| Any notifications on this phone at all | OS permission | device |
| Per kind (on/off, memory frequency) | server, `notification_preference` | account: same on every phone |
| Per space (on / off / muted until a date) | server, `shared_space_member` | account |
| Delivery hours (default 08:00–21:00 local) and memory hour (default 09:00) | phone | device |
| Backup failed / completed | phone | device |
| Android system controls | one channel per kind | device; the screen reads channel state and shows a kind turned off there as off, with a link to the system page |

iOS has no per-kind system switch; the in-app controls are the only grain there. A per-kind "not on this phone" mute is left for later; the model allows it as a device-scoped value.

The screen:

```
Notifications
  Notifications on this phone ........ Allowed   [Open Settings]
  Deliver between ................... 08:00 – 21:00
  Spaces
    New photos in a space ..................... [on]
      Family [on] · Holidays 2026 [muted until 21 Dec] · Book club [off]
    Invited to a space ........................ [on]
  Memories
    New memory ...................... [Weekly ▾]  (Daily · Weekly · Off)
    Notify at ................................. 09:00
  Cleanup
    Cleanup reminder ......................... [off]
  Backup (this phone)
    Backup failed ............................. [on]
    Backup completed ......................... [off]
```

"New photos in a space" is a master switch. While it is off, each space's bell on the space page and the per-space list show disabled with "Turned off in Notifications". When permission is denied, every switch shows disabled under the existing "Allow in Settings" row.

## Design

### Turning it on

- **New installs or users never asked:** the app asks for permission at a moment of value: after the first backup completes, or when the first memory appears. On iOS, provisional authorization (quiet delivery to Notification Center without a prompt) is used until then, so the first notifications can earn the full prompt. Options now include `.sound`; today's request (`FeatureBackup/System.swift:163`) asks only `[.alert, .badge]`.
- **Existing installs where permission is already allowed** (every current backup user: the iOS app already requests it and Android declares `POST_NOTIFICATIONS`): on the first launch of the new version, the app registers the device and the defaults apply. A one-time in-app card says what Gallery will now notify about, with "Manage" opening the screen. This follows the owner's opt-out decision.
- Registering is `POST` check-in of the device (below). The server stores no preference rows until a user changes something: an absent row means the default from the server's registry.

### Server storage

All fork tables, keyed to Immich ids; their FKs are listed in `server/src/schema/gallery-upstream-fks.json`.

- **`notification_device`**: `sessionId` (PK, FK `session.id` ON DELETE CASCADE), `platform`, `permission` (`allowed` / `provisional` / `denied`), `registeredAt`, `lastSeenAt`. Written by an explicit `POST` check-in on every background run and foreground start, which reports the OS permission. Signing out deletes the session and with it the device. A future push token is a column here.
- **Eligibility:** the server creates Gallery rows for a user only if they have a device with permission `allowed` or `provisional` and `lastSeenAt` within 30 days. Web-only users, and users whose last phone was signed out, revoked or uninstalled, get nothing.
- **`notification_preference`**: `(userId FK user.id CASCADE, kind text, value text, updatedAt)`, PK `(userId, kind)`. A row exists only for values the user changed. A server-side registry (`server/src/gallery/utils/notification-kinds.ts`) lists each kind with its allowed values and default. Adding a kind is a registry entry, not a migration.
- **Per space:** two columns on the fork table `shared_space_member`: `notifyNewAssets boolean default true`, `notifyMutedUntil timestamptz null`. They are set through the existing caller-only `PATCH /shared-spaces/:id/members/me/preferences` (`shared-space.controller.ts`, `updateMemberPreferences`) and returned as optional fields of `SharedSpaceMemberResponseDto`. Never through `updateMember`, which editors can call on other members. A third column `notifiedUpTo timestamptz null` is the space watermark (below).
- **`notification_state`**: `(userId, kind)` → `watermark timestamptz`, `data jsonb`, for the memory and cleanup producers.
- **Endpoints** (fork controller under `server/src/gallery/`):
  - `GET /gallery/notifications/preferences` returns `{ kinds: [{ kind, value, allowedValues, default }] }`.
  - `PATCH` takes a partial map of kind to value. It is per key, so an older app never resets a kind it does not know.
  - `POST /gallery/notifications/devices/check-in` takes `{ platform, permission }`.
  - The capability is advertised as a server feature the apps already read (`ServerFacts`).

### Row format

Rows go into upstream's `notification` table with `type = Custom` and `data.gallery = { v: 1, kind, …target, expiresAt? }`, e.g. `{ "v": 1, "kind": "spaceNewAssets", "spaceId": "…", "actorIds": ["…"], "count": 23 }`. `title` and `description` hold an English rendering, which is what stock Immich web and older Gallery web show. `NotificationType` stays upstream's. No mobile client reads `/notifications` today, so no app is affected by the new rows until it learns the kinds.

Producers create rows and emit upstream's `on_notification` socket event, so an open web bell refreshes.

### Producers (server)

- **New photos in a space.**
  - Fork listeners on space asset additions with a human actor (adding assets; linking or contributing an album) queue one debounced job per space (delay about 5 minutes, re-armed on each add, and a maximum wait of 30 minutes from the first pending add). External-library scans into library-linked spaces and face-match auto-adds do not notify.
  - When the job fires, it goes through each member who is eligible, has the kind on, has the space on and is not muted. It counts assets added by people other than that member since `greatest(notifiedUpTo, lastViewedAt)`. The count uses a variant of `getNewAssetCount` (`shared-space.repository.ts`) without its library arm, with deleted assets already excluded. When the count is 0 it writes nothing (the member has already looked). Otherwise it writes one row and sets `notifiedUpTo`.
  - Text: "Anna added 23 photos to Family" or "Anna and 2 others…". Rows are never edited after they are written.
- **Opening a space marks it seen.** Where `lastViewedAt` is stamped, the user's unread `spaceNewAssets` rows for that space are marked read. Looking at the space on the web or on any phone silences the notification everywhere.
- **Invited to a space.** When a member is added: one row for them, if they are eligible and the kind is on.
- **Membership and deletion.** When a member is removed or a space deleted, that user's unread rows for the space are marked read (not deleted, so the phones withdraw them cleanly).
- **New memory.** A daily job, separate from generation. Generation only prepares today −3 to +3 days (`memory.service.ts`, `DAYS = 3`), on UTC day boundaries.
  - `daily`: one row each day that has a visible memory.
  - `weekly`: one row on the first day at least 7 days after the `memory` watermark that has a visible memory, naming that day's richest one (most assets, then most years back).
  - The row carries `memoryId`, `showAt` and `hideAt`; `expiresAt = hideAt`. Copy for birthday memories does not say "today", since they show 3 days early.
- **Cleanup reminder.** A daily job counts each cleanup queue with the defaults the apps' cleanup screen uses (`cleanup.repository.ts` `countQueue`). The last counts are kept in `notification_state.data`. A row is written only when a queue grew since the last reminder: "12 new photos to tidy up". A previous unread reminder is marked read when a new one is written. At most one a day.
- **Retention.** A fork job deletes Gallery rows read more than 7 days ago and unread ones past `expiresAt` or older than 30 days. Upstream's own cleanup never removes a row read long ago (`notification.repository.ts:22-26`), and these rows are more frequent than upstream's. No upstream edit.

### Delivering (phones)

- **Hook:** iOS `alsoRun` in `CoreBackup/BackgroundBackup.swift`; Android's `JobScheduler` jobs (`app/.../background/AndroidJobs.kt`). Each run: check in, fetch preferences, fetch `GET /notifications?unread=true&type=Custom`, keep known `kind`s.
- **No floods:**
  - The phone posts only rows created after this device registered and within the last 3 days, and skips rows past `expiresAt`.
  - When more than 5 qualify, it posts one summary ("5 updates in Gallery") that opens the app.
  - Older rows stay in the web bell.
  - The posted-id store is kept per account and cleared on sign-out, when the phone also withdraws everything it posted.
- **Timing:** rows that arrive outside the delivery hours are held until the window opens. Memory rows are scheduled for the memory hour (`UNCalendarNotificationTrigger`; `AlarmManager` on Android), so a weekly memory does not arrive at 3 a.m. UTC.
- **Collapsing:** a space's unread rows collapse into one notification. On iOS it uses the same identifier and `threadIdentifier`; on Android, tag = space id with `setOnlyAlertOnce`. The text sums them ("Anna and Tom added 40 photos to Family"), and a later batch updates it silently.
- **Actions:**
  - Opening deep-links to the space, memory or cleanup.
  - "Turn off" sets the kind off (for a space notification, that space).
  - "Mute for a week" (spaces) sets `notifyMutedUntil`.
  - Opening, dismissing or either action marks every row behind the notification read.
  - A 403/404 on a deep link marks the row read and shows the "no longer available" state.
- **Marking read:**
  - `PUT /notifications` with the ids, through a local outbox flushed on the next run or foreground.
  - A 4xx on a batch falls back to per id, and a 4xx on one id counts as done.
  - Dismiss handlers run briefly and possibly offline; "Clear All" and auto-expiry may never report. Dismissing therefore does not guarantee the row is marked read. Accepted.
- **Withdrawing:** on every run and foreground, notifications whose rows are now read or gone are withdrawn (iOS `removeDeliveredNotifications`, Android `cancel`). Two phones may both show a row until the second one's next run. Accepted.
- **iOS** has no `UNUserNotificationCenterDelegate` today. The delegate, categories with `customDismissAction`, cold-launch deep links and `willPresent` (do not show a banner for the space the user is looking at) are new work.
- **Lock screen:**
  - Android: `VISIBILITY_PRIVATE` with a generic `publicVersion` ("New photos in a space").
  - iOS: `hiddenPreviewsBodyPlaceholder`, with the content relying on "Show Previews: When Unlocked".
  - No thumbnails and no file names anywhere.
- **Text** is rendered on the phone from `data.gallery` in the app language; the row's English `title` is the fallback.
- **Android channels:** one per kind; the existing backup channels keep their ids.

### Backup (phone only)

The existing backup notices (`BackupNotifications.kt`, the iOS equivalent) gain the two switches. They stay local and never create server rows.

### Web

One hook line in the `default:` branch of the click handler in `NotificationPanel.svelte` calls `web/src/lib/gallery/notifications.ts`. It deep-links from `data.gallery` and renders the text through the i18n overlay, falling back to `title`. Today a `Custom` row's click only marks it read.

## Versions and compatibility (rule 6)

- **New app, older Gallery server or stock Immich:** no capability, so only the Backup section shows. No check-in, no polling.
- **Older Gallery app, new server:** it never checks in, so nothing is created for users who only use it.
- **Newer server adds a kind an app does not know:** the preferences `GET` lists it, and the app ignores it. Its rows reach that user's web bell and the phones that know the kind; older phones drop them. The kind's default comes from the registry. A user cannot change it from an app that does not know it, which is acceptable because that app never shows it.
- **Stock Immich web:** `Custom` rows show as plain notifications with the English title.
- **Same user on web and phone:**
  - Opening the space or memory, or reading the row in the bell, marks the row read, and the phone withdraws or never posts it.
  - Opening or dismissing on the phone marks the row read, and the bell drops it on its next fetch. (Upstream's `update` emits no socket event, so an open bell is stale until refetched. Accepted.)

## Switching back to Immich (rule 3)

`scripts/revert-to-immich.sql`:
- drops `notification_device`, `notification_preference` and `notification_state`;
- drops the `shared_space_member` columns along with that fork table;
- deletes `notification` rows where `data ? 'gallery'`.

Each migration's `down()` drops what it added: there is nowhere upstream to move notification settings back to.

## Tests that must exist

- **Server unit tests:**
  - debounce and max-wait;
  - counting since `greatest(notifiedUpTo, lastViewedAt)`, with zero writing nothing;
  - library and face-match adds not notifying;
  - weekly memory spacing;
  - cleanup reminding only on growth;
  - eligibility via devices;
  - retention.
- **Enumerating medium matrix (rule 7)** over:
  - actor: each space role, non-member, removed member, server admin who is not a member;
  - settings: kind on/off, space on/off/muted, device eligible or not;
  - event: add assets, link album, library scan, invite, preference writes on your own and another member's row.

  It asserts the rows written and the preference rows changed, snapshots the grid, and is mutation-checked once with the membership filter removed.
- **Revert spec:** covers the new tables, columns and rows.
- **App tests:**
  - flood cap and summary;
  - per-account posted ids and sign-out withdrawal;
  - collapsing;
  - the outbox with 4xx handling;
  - withdrawing read rows;
  - "Turn off" and "Mute for a week";
  - delivery-hours holding;
  - capability gating against an older server.

## API contract

Fixed so the server and both apps can be built in parallel. Every field is additive (rule 6).

- **Capability:** `GET /server/features` gains `galleryNotifications: boolean` (in `GalleryServerFeaturesExtension`). Absent or false: the apps show only the Backup section.
- **`POST /gallery/notifications/devices/check-in`**, body `{ "platform": "ios" | "android", "permission": "allowed" | "provisional" | "denied" }`. It upserts the caller's session's device and stamps `lastSeenAt`, and answers `{ "registeredAt": ISO-8601 }`. A request without a session (API key, shared link) gets a 400.
- **`GET /gallery/notifications/preferences`** answers `{ "kinds": [ { "kind": string, "value": string, "allowedValues": string[], "default": string } ] }`, covering every server-sourced kind in the registry: `spaceNewAssets` (`on`/`off`), `spaceInvite` (`on`/`off`), `memory` (`daily`/`weekly`/`off`), `cleanup` (`on`/`off`).
- **`PATCH /gallery/notifications/preferences`**, body `{ "values": { "<kind>": "<value>" } }`. Partial. An unknown kind or a value not allowed gives a 400 and changes nothing. A value equal to the default deletes the stored row. It answers like `GET`.
- **Per space:** `PATCH /shared-spaces/{id}/members/me/preferences` accepts optional `notifyNewAssets: boolean` and `notifyMutedUntil: ISO-8601 | null`. `SharedSpaceMemberResponseDto` gains optional `notifyNewAssets` and `notifyMutedUntil` (sent for the caller's own member row; other members' rows may omit them).
- **Permissions:** the three `/gallery/notifications` endpoints take the user preference permissions (`userPreference.read` for `GET`, `userPreference.update` for `PATCH` and check-in): they are the caller's own settings, and an API key scoped to preferences can read and change them (check-in still answers 400 to it, having no session).
- **Per-space visibility:** `notifyNewAssets` and `notifyMutedUntil` are sent on the caller's own member row only, in every member list (`GET /shared-spaces`, `GET /shared-spaces/{id}`, `GET /shared-spaces/{id}/members`); other members' rows omit them, so nobody learns who muted a space.
- **Rows:** `GET /notifications?unread=true&type=Custom` (upstream). A Gallery row has `type: "Custom"` and `data.gallery`:
  - common: `v: 1`, `kind`, optional `expiresAt` (ISO-8601);
  - `spaceNewAssets`: `spaceId`, `spaceName`, `actorIds: string[]`, `actorNames: string[]` (at most 3, newest first), `actorCount`, `count`;
  - `spaceInvite`: `spaceId`, `spaceName`, `inviterId`, `inviterName`;
  - `memory`: `memoryId`, `memoryType`, `showAt`, `hideAt`, `yearsAgo?`, `assetCount`;
  - `cleanup`: `newCount`, `queues: { "<queue>": number }`.
- **Marking read:** upstream `PUT /notifications` with `{ "ids": [...], "readAt": ISO-8601 }`.
- **Deep links** (both apps and web): `spaceNewAssets` and `spaceInvite` open the space; `memory` opens that memory; `cleanup` opens Cleanup.

## Slices

1. **Server foundation** : `notification_device`, `notification_preference`, `notification_state`, the `shared_space_member` columns, the kind registry, preferences `GET`/`PATCH`, device check-in, the member-preferences fields, the capability, revert script and spec, FK registry, and the rule 7 matrix for settings writes. Creates no rows.
2. **Server: space producers** (after 1): debounced per-space job with max wait, unseen counting, invite rows, opening a space marks it seen, removal/deletion handling, `on_notification`, and the recipient matrix.
3. **Server: memory, cleanup, retention** (after 1): daily/weekly memory rows, cleanup growth reminders, retention job.
4. **Web bell** (after 1): click hook, deep links, localized rendering of `data.gallery`.
5. **iOS** (after 1; useful after 2): check-in and polling in `alsoRun`, flood cap, collapsing, actions, outbox, withdrawal, delivery hours, the `UNUserNotificationCenterDelegate`, the screen, the space bell, the one-time card, and the permission request with sound.
6. **Android** (after 1; useful after 2): the same as iOS, plus channels per kind and reading their state.
7. **Backup switches** (independent): backup failed / completed on both platforms.

## Left to the builder

- Exact table, column, capability and endpoint names; the debounce delay; the weekly memory "richest" tie-breaks.
- Where the space bell sits on each platform's space page; the one-time card's design.
- How long posted ids are kept.
- Copy for each kind: English in `i18n/gallery/en.json` plus the nine maintained locales, used by web and both apps.

## Decisions and their reasons

- **Opt-out after permission, rather than opt-in per kind:** the point is reach, and the system permission prompt is the real consent. Existing installs that already allowed it get the defaults plus a one-time card. (Owner, 2026-12-14; the card is the builder's call.)
- **Server rows plus phone delivery (B):** de-duplication across web and phones. (Owner.)
- **No push in this version:** delay of hours is acceptable. (Owner.)
- **Memories weekly by default, daily or off by choice:** a library of a few years has a memory almost every day. (Owner.)
- **Keyed preference table plus a kind registry, instead of a column per kind:** new kinds without migrations, and partial writes so older apps never reset newer kinds. (Review.)
- **A device table keyed by session:** eligibility per phone, clean sign-out, and a home for push tokens later. (Review.)
- **Delivery hours and memory hour stored per device, not on the server:** they depend on where the phone is. (Builder's call.)
- **Per-space control is on/off plus mute-until, reusing the caller-only member-preferences endpoint.** "Only when I'm in them" is dropped: the server has no reliable notion of which person in a space is the viewer. (Builder's call.)
- **Rows are immutable; the phone collapses a space's rows.** `NotificationDto` has no `updatedAt`, so an edited row would go unseen. (Builder's call.)
- **Opening a space marks its rows read:** "seen" means seen, wherever. (Review.)
- **Cleanup reminds only when a queue grew:** the queues are standing backlogs. (Builder's call.)
  - The first run for a user only stores the counts; it never notifies.
  - The stored counts are those of the last reminder, lowered on each later run to where the user tidied, so photos that arrive after tidying count as new. `queues` holds the growth of each queue that grew, and `newCount` their sum.
  - The counts use the filters the apps' cleanup screen starts with: blurry at balanced strictness, every reason, faces hidden; space hogs videos from 100 MiB (the apps' default, where the server's own default is every type).
- **Memory rows name only memories that started showing after the last memory row:** a birthday memory shows for four days and must not be announced on each of them. Memories with no `showAt`, with no photo left on the timeline, of a type the user or the admin turned off, or of a user who turned memories off, are never named. (Builder's call.)
- **The daily jobs ride the nightly run** (`QueueService.handleNightlyJobs`, one call into `src/gallery/utils/notification-jobs.ts`) and are not behind an admin nightly-task switch: each user chooses per kind, and retention removes only Gallery rows. (Builder's call.)
- **Only adds with a human actor notify:** library scans and face-match auto-adds do not. (Builder's call.)
- **`Custom` type with a versioned `data.gallery` payload:** no upstream enum change. (Builder's call.)
- **One branch for server, web and apps:** the native apps are on `main` since #1393, so the whole feature is one PR. The server half is still safe on its own: it creates nothing until a device checks in. (Builder's call.)
