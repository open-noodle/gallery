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
contain only a pending flag or, for an unanswered upload, a random upload id with the
photo's checksum in the key, and no sidecar descriptions, coordinates or file bytes.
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
client learns the asset id. So a second marker is recorded under the photo's checksum
before it is sent. It holds a random upload id, which also goes with the upload as an
asset metadata item (key `gallery-takeout-upload`, value `{ id }`), so the server keeps
the two together. If the photo later turns out to be on the server, the importer reads
the asset's metadata items. With the same id, the photo is this import's own: it gets
its metadata and counts as imported. Without it, the photo came another way (phone
backup, for example) and may have been edited since, so it stays an ordinary duplicate
and the marker is dropped. The marker alone cannot tell the two apart, and comparing
upload times would depend on the clocks of the browser and the server.

The marker is removed when the upload is answered, or refused with a 4xx, which means
the photo was not kept. A 5xx keeps it, because a proxy sends one when it loses the
server's answer. Another attempt reuses the id, since the first may still arrive. If the
server cannot say which items a photo has, the item fails and can be retried; if the
user may not read them, the photo is left alone.

The id stays with the photo: one small row per imported photo. Every app syncs these
items and skips keys it does not know: the Flutter app, Immich's included, and both
native apps store only `mobile-app`. Stock Immich accepts any key, so
switching back needs no cleanup.

One gap remains: when the user edits a photo of this import after its answer was lost
and then imports the export again, Google's values replace those edits. The same holds
for a photo whose metadata update failed.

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
user/server isolation, browser storage recovery, an upload failure before an
asset id exists, lost answers, and photos that arrived another way. The end-to-end
import spec covers the last two against a real server.
