# Backup can skip photos others share with you (native apps)

Status: built for iOS and Android together, 2026-12-24. Step 2 of issue 1455; step 1 (one tile for a photo on the phone and in a
space) is merged, step 3 (one tile for two server copies) is not part of this.

## The problem

Two people were at the same party and share a space, or are partners. The photos of one are on the phone of the other as well.
Duplicates are recognised per account, so the other's backup stores a second copy, and their timeline shows each photo twice.

## Decision

A backup option in both native apps, **Skip photos shared with me**, off by default. While it is on, a photo on the phone that
somebody else already shows the user in their timeline is not backed up, and the backup page says so.

It is off by default because it changes what a backup means: a skipped photo has no copy of the user's own on the server.

**The app decides, not the server.** The first attempt was a server setting that answered "duplicate". Every upload path then had to
know the rule, one admin decided for everybody, and a client that deletes what the server calls a duplicate (`immich-cli
--delete-duplicates`) would delete the only copy its user has. The apps already hold the synced data and one query that decides what
is work, so the rule sits there. The server, the web app and the API are unchanged.

## What counts as shared

The bytes must be the same (the checksum of the original), and somebody else's asset must be one that the user's timeline shows. That
is the timeline's own rule, taken from the timeline's code (`MainTimeline.SHOWS_OF_OTHERS` / `showsOfOthers`), not written again:

| Condition | Otherwise |
| --- | --- |
| The owner is a partner shown in the timeline, or the asset is in a space (added, by a linked album, by a connected library) that the user shows in the timeline | backed up |
| The space's album is not hidden from the timeline by the user | backed up |
| Not archived, locked, hidden or trashed | backed up |
| Not under the cover of a stack | backed up |
| For a Live Photo on iOS: the other asset has a video too | backed up, or the video would be nowhere |
| The user has no copy of their own, in any state, not even in the trash | the own copy decides, as before |

A file that is not fingerprinted yet cannot be recognised, so the fingerprint comes first, as it did.

## Where it lives

`account.skip_shared` in the core database (Android schema 11, iOS schema 9), beside the choice of albums. The plan is one SQL query, so
it can read the setting itself, and a change of it wakes the plan the way a change of albums does. It is per account and per phone.

- **Totals.** Shared photos are outside of the total, as unsupported ones are: "everything is backed up" stays reachable, and the page
  lists them in a group of their own, "Shared with you, not backed up".
- **Order.** The user's own copy, then what the journal says was accepted, then unsupported, then shared, then waiting. A photo already
  accepted by the server when it becomes shared is a copy of the user's own and counts as one.
- **By hand.** "Upload" on a photo, "Back up after all" in the group and the share sheet still make a copy of the user's own. The group
  says of a photo that was asked for that it goes next, or that the server cannot be reached, until it is uploaded or refused.
- **Verify and Free up space.** Verify puts these photos in a group of their own, never under "backed up". Free up space looks only at
  the user's own copies, so it never offers a skipped photo.

### When it is shared no more

Nothing is remembered about a skipped photo. When the owner trashes it, archives it or stops sharing, or the user leaves the space or
hides it from the timeline, the next sync changes the answer and the phone uploads its own copy, if it still has the file.

### Uploads outside of the app (iOS)

- **The upload extension** (iOS 27) has no access to the database and cannot know what is shared. It is switched off while the setting is
  on, and the backup page says why, unless it could not send anyway (an old server, no https). The app's own foreground and background runs do its work, so new photos may arrive later.
- **Files handed to the system** before the photo was shared, or before the setting was turned on, are taken back when that is known,
  unless the user asked for that upload. A file whose bytes are already at the server by then stays there.

## What each pairing sees

| Pairing | Effect |
| --- | --- |
| New app, any Gallery server | Works: it uses only data that is synced already. |
| Older native app, Flutter app, stock Immich app, web, CLI | Unchanged: they upload as before. |
| Two phones of one user | Each phone has its own setting. If one uploads the photo, the user has a copy and both show it as backed up. |
| Switching back to Immich | Nothing to undo: no server data. |

## Known limits

- A skipped photo is not a backup. If its owner deletes it for good while this phone no longer has the file, it is gone. The option's
  text says that it is not backed up, and the user docs say the rest.
- **Sync albums** puts the user's own copies into the server albums. A skipped photo has none, so it is not in them.
- The match is by the original's bytes. A shared photo that was cropped or trimmed on the server still matches the original here, and
  the same picture sent through a chat app does not match.
- Between the owner's removal and the phone's next sync the app does not know that the photo is gone. If the phone deletes the file in
  that time, nothing uploads it.
