# Retry unfinished Takeout metadata

Issue: https://github.com/open-noodle/gallery/issues/1247

An upload and its subsequent metadata update are separate requests. Previously,
when the upload succeeded but the metadata request failed, retrying the import
recognized the uploaded photo as a duplicate and skipped the unfinished write.

The uploader now records a pending marker before updating a newly created asset's
metadata. Both duplicate paths (checksum preflight and the upload response) retry
metadata only when that asset has a pending marker. A successful update removes
the marker; another failure keeps it and reports an item error with the known
asset id. The preflight metadata write runs outside the duplicate-check catch,
so its failure cannot fall through into another upload.

Markers live in localStorage, scoped by API base URL, authenticated user id and
asset id. They survive rescanning the export or reopening the importer. They
contain only a pending flag, plus the photo's checksum in the key of an unanswered upload,
and no sidecar descriptions, coordinates or file bytes.
`takeoutMetadataManager` owns the journal and its memory fallback. It is a
singleton class in `web/src/lib/gallery/managers/*.svelte.ts`: the root layering
rule requires new fork code under `gallery/`, so the manager mirrors the web's
manager convention there rather than adding an upstream file.
The existing asset metadata write goes through `gallery/queries/asset.query.ts`
using `asMutation` and `executeMutation`. Its error toast is disabled because the
importer reports per-item errors itself. Since `executeMutation` normally swallows
failures, the wrapper captures `onError` and rethrows after the mutation settles;
otherwise a failed write would incorrectly clear the pending marker.
If browser storage is blocked or full, a memory fallback supports retries within
the current page. The retry uses the selected file's current sidecar and current
import options, including disabled description/archive options. A retry without
a sidecar leaves the marker intact for a subsequent retry with metadata. Upload-time
favorite handling is unchanged.

Ordinary pre-existing duplicates have no marker and retain their metadata. A
completed import removes its marker so a later import cannot overwrite manual
edits. File bytes still count as skipped on a successful duplicate retry; failed
metadata remains an error and is excluded from album creation until the next
successful run. No new automatic retry loop or UI is introduced.

An upload's answer can also get lost after the server has kept the photo, before the
client learns the asset id. So once the duplicate check says the server does not have
a photo, a second marker is recorded under its checksum, before it is sent. If
the photo later turns out to be on the server, it is this import's own: it gets its
metadata and counts as imported. The marker is removed when the upload is answered,
or refused with a 4xx, which means the photo was not kept. A 5xx keeps it, because a
proxy sends one when it loses the server's answer. Without an answer from the
duplicate check no marker is recorded, since the photo may have been there before.

This cannot recover pending work from imports performed before this change. Markers are local to
the browser profile. It changes no server API, authorization or mobile behavior;
older Gallery servers and stock Immich use the existing asset update endpoint.
Old app/new server behavior is unchanged; new web/old server uses the same
existing requests, and stock Immich clients see no change. The uploader is
already a fork-owned file, and the new metadata helper, manager and tests live
in the Gallery namespace, so Immich-owned files gain no divergence.
The existing uploader unit tests also move into `gallery/import/` and use the
API fixture rather than mocking SDK exports; the album grouping tests keep their
existing unit boundary at the album helper.

Regression tests use `#test/unit/fixtures.ts` and its `api` fixture to exercise
real SDK requests from the uploader; only XHR upload and worker hashing are
mocked. They cover:
success followed by metadata failure, retry through each duplicate path,
repeated failure, marker cleanup, existing duplicates, changed import options,
user/server isolation, browser storage recovery, and an upload failure before an
asset id exists.
