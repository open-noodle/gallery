# iOS: every frame of a burst is backed up and stacked

Issue 1626. Decided 2026-12-28.

## Problem

A burst reached the server as the one photo Photos shows for it, plus any frame the user or the camera had picked. The other
frames were never uploaded, never counted and never reported as missing.

## Why

PhotoKit leaves those frames out unless `PHFetchOptions.includeAllBurstAssets` is set, also when it is asked for them by
identifier. The app did not set it, and dropped such frames on purpose (`SystemPhotoLibrary.isListed`). Measured on a
simulator with a burst of five: 1 asset by default, 5 with the option. An album, a smart album and Recents keep answering with
the cover only, whatever the option says.

Two more facts decide the design, both held by `SimulatorTests`:

- Deleting the cover deletes every frame. Deleting another frame deletes only that one.
- The history tells of all frames when a burst is added.

## Change

- **Index.** Every frame is a row of `device_asset`, with `burst_id` and `burst_role` (cover, picked, rest). Schema 9 drops the
  change token, so the first scan after the update looks at everything and finds the frames of older bursts.
- **Albums.** A frame, picked or not, is in the albums its cover is in (PhotoKit lists only the cover there), so what is
  selected or excluded for backup holds for the whole burst.
- **On this device** the app shows what Photos shows: frames of role `rest` are left out of the timeline, of device albums and
  of their counts. Backup counts every frame.
- **Stack.** An accepted frame leaves the follow-up `burst` in the journal (schema 7). The follow-ups of a burst become one
  `POST /stacks` with every frame the server has, the cover first. They wait for ten or the end of the run, as those for
  albums do. No server change: the server already merges a stack whose cover is among the ids.
- **What the user did on the server stays.** Only an upload asks for a stack, so one that was taken apart is not made again. A
  cover chosen on the server is kept. Frames in the trash, in the locked folder or in an unrelated stack are left there.
  A stack the server refuses is asked for again, ten times over some days: one frame deleted or locked there since the
  last sync makes it refuse the whole request.
- **Deleting copies.** Free up space, and the removal of what the server deleted, let a cover go only when every other frame is
  safe as well, checked again just before iOS is asked. Under limited access they never let a cover go: the picker gives
  out the cover alone, and deleting it takes the frames that were never seen. "Delete everywhere" stays as it was: the user asked for the photo to
  go, and iOS takes the burst with it, as in Photos.
- **Upload extension.** It finds the same frames, in the same albums. They are stacked when the app next runs.

A frame can show on its own on the server from its upload until the follow-up is done.

## Not covered

A frame the user hid cannot be seen by an app, also not by its burst, so it is not backed up, and deleting the cover still
takes it to Recently Deleted.

Under limited access only what the user picked is backed up, which of a burst is its cover.

A burst whose frames were all on the server before the update is not stacked, because nothing of it is uploaded. Doing so
would also restack what a user took apart.

## Other clients

Android needs no change: MediaStore has no bursts and lists every file, so all of them are uploaded already. The server, the
web and older apps see ordinary assets in an ordinary stack.

## Tests

`BurstTests` (upload and stack against the fake server), `FreeUpTests`, `CheckedDeletionTests`, `DeletedOnServerCopiesTests`,
the timeline, album, schema and scanner suites, and on a simulator `LibraryTests` and `PromptTests` with real bursts.
