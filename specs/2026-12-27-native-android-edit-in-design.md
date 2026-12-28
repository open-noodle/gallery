# Native Android "Edit in" External Editor Support

**Status:** Implemented 2026-12-27
**Scope:** Native Android app only.

## Problem

The native Android viewer needs a way to send an opened still image or video to another installed photo/video editor. The action should use Android's application chooser instead of naming or linking to a single editor.

The first FileProvider-based implementation did not work reliably with Google Photos:

- a raw device MediaStore URI could fail URI-grant validation;
- a private app cache `content://` URI was rejected or unsupported by Google Photos on the test device;
- MediaStore staging using a URI owned by Gallery worked for the tested photo/video handoff.

## Goals

- Show **Edit in** in the native Android viewer overflow menu for still images and videos.
- Open Android's chooser for apps that handle `ACTION_EDIT`.
- Stage originals outside the app's private outgoing cache as MediaStore-owned image/video rows.
- Preserve external-editor saved copies in the MediaStore folders used by normal device sync/backup.
- Remove temporary staging rows when no saved copy or modification is detected.
- Avoid crashing during MediaStore reconciliation or provider permission failures.

## Non-goals

- Automatically merging externally edited files back into the server's original asset.
- Replacing the server copy or deleting an uploaded server asset.
- Guaranteeing a generic Android editor's save-copy behavior.
- Implementing iOS/Flutter parity in this change.
- Automatically determining that an editor's save-copy option was selected. Android's generic `ACTION_EDIT` contract does not provide a standard saved-copy callback.

## User flow

1. The user opens a still image or video in the native Android viewer.
2. The viewer overflow menu offers **Edit in**.
3. Gallery prepares the original and stages it in MediaStore:
   - images: `Pictures/Noodle Gallery/Edit`
   - videos: `Movies/Noodle Gallery/Edit`
4. Gallery launches `ACTION_EDIT` in Android's chooser with the staged URI and MIME type.
5. The user chooses an editor.
6. If the editor saves a copy, Gallery reconciliation recognizes the new staged-folder MediaStore row and retains it.
7. If no copy or modification is detected, Gallery removes the staged source after the grace period.

Staged files keep the original basename and append a compact UTC timestamp in `yyyyMMddHHmmss`
format instead of a UUID, for example `holiday-20261228051155.jpg`. MediaStore or the external
editor may still add its own deconfliction suffix (for example `~2`) when saving a copy.

## Architecture

### Viewer action eligibility

`ViewerAction.EditIn` is added to the native viewer action model. It is shown for open still-image/video contexts with a server or device copy.

### External intent

The app builds:

- `Intent.ACTION_EDIT`;
- staged MediaStore URI as `data`;
- editor MIME type;
- read/write URI grant flags.

The intent is placed in Android's chooser.

### MediaStore staging

The staged source is copied from:

- the existing prepared-share `SharedFile.Copy`, or
- the device MediaStore URI for `SharedFile.OnDevice`.

Staging uses:

- `MediaStore.Images` for still images;
- `MediaStore.Video` for videos;
- `IS_PENDING` while writing;
- normal MediaStore visibility after write completion.

Staging in MediaStore is intentional: Google Photos accepted the tested MediaStore URI and rejected the private app cache URI in the device test performed for this change.

### External-edit sessions

`ExternalEditSessions` persists pending sessions in app preferences. A session records:

- staged media kind;
- staged MediaStore ID;
- launch time;
- baseline `DATE_MODIFIED`.

Reconciliation runs on external-editor return and app startup. It:

- queries newly added non-pending media in the staging folder;
- retains uncertain sessions during a grace period;
- deletes the staged source when a saved copy is detected;
- deletes a source after the grace period when no copy/modification is detected;
- catches MediaStore/provider deletion failures so reconciliation cannot crash the process.

The saved-copy check is heuristic: an editor may name, timestamp, or place output differently. This implementation is scoped to the observed Google Photos behavior and needs editor-specific hardening for other apps.

## Tests

- `EligibilityTest` verifies `EditIn` is offered for images and videos and remains restricted to supported viewer contexts.
- `ViewerFixtureTest` preserves native/Flutter action-model parity expectations and treats `EditIn` as a Gallery-only native action.
- Pixel 8 Pro manual validation covered photo/video `Edit in`, Google Photos chooser launch, save-copy behavior, staging-folder discovery, cleanup, and no-crash startup/reconciliation.

Automated MediaStore and external-editor integration tests should be added before broader editor support is claimed.

## Known limitations

- Generic `ACTION_EDIT` does not provide a reliable standard "save copy selected" signal.
- Saved-copy detection can be affected by editor naming, timestamps, provider ownership, MediaStore indexing, and folder placement.
- A staging source and any editor copy remain MediaStore content and may be eligible for normal backup/folder sync according to the user's backup configuration.
- External edits are not automatically imported into/replaced on the server asset.
- The native-only scope should be documented for upstream/native parity reviews.

## Alternatives considered

### Pass the original private `FileProvider` URI

Rejected for this tested Google Photos flow because the private app cache URI was unsupported/rejected.

### Pass the raw device MediaStore URI

Rejected after Android URI-grant validation caused the Gallery app to crash on the tested device.

### Stage a copy in MediaStore

Selected. It gave Gallery ownership/control of the staged row and worked for the tested Google Photos photo/video handoff.

### Direct original URI for all assets

Possible future optimization for native MediaStore assets, but unsafe to assume universally because server-only, merged, private, and provider-backed assets need different handling.
