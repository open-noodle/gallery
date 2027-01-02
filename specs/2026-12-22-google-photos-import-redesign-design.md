# Google Photos import redesign

Replaces the screens of `2026-03-10-google-photos-import-design.md`. Sidecar parsing and matching
(`2026-04-22-google-takeout-gaps-design.md`) and the metadata retry
(`2026-11-20-takeout-metadata-retry-design.md`) are unchanged.

## What was wrong

Found by driving the old wizard in a browser:

- A dropped zip was refused and a dropped folder was uploaded without its albums and dates, because the
  app-wide upload overlay took the drop first.
- **Select Folder** crashed as soon as two albums held a file of the same name.
- **Back** from the review led to a finished scan screen with nowhere to go.
- Leaving the page kept the upload running with nothing to show for it. Coming back started at step one, so a
  second import could be started beside the first.
- Failures were counted but never listed, failed albums were counted as created, and the result was always green.
- Repeating an import created a second copy of every album.

## Shape

Three stages: **Add files**, **Review**, **Import**. The source step had one working option, and the scan needs
no step of its own because every source is read as soon as it is added.

`takeoutImportManager` (`web/src/lib/gallery/managers/`) owns the whole import. It belongs to the app, not to the
page, so an upload survives navigation. `TakeoutImportPanel`, rendered once from the root layout, shows it on
every other page, warns before the tab is closed and holds the wake lock. Everything else is in
`web/src/lib/gallery/import/`.

## Decisions

**Drops are claimed on the window, in the capture phase.** Upstream's overlay listens on the body and cannot be
told to skip a page. Capturing first needs no edit to an upstream file. It is only active while the import page
is mounted.

**Sources are indexed one by one and matched together.** Google can put a photo and its sidecar in different
parts. Each source is parsed once; adding or removing one repeats only the matching.

**A photo is only skipped as added twice when its checksum matches.** The same path and size are not enough: the
exports of two accounts can hold different photos at one path, and RAW files often share a size. Zips list a CRC-32
for every file. For folders and .tgz files it is worked out only for photos that look like one in another source
(`takeout-lookalikes.ts`), since it means reading them whole. If that fails both are kept, and the server turns
away the second if it is the same. Matching prefers the sidecar of a photo's own source for the same reason.

**The two zips read last stay open.** Closing the reader after the scan meant parsing the zip's whole file table
again for every upload. Only table entries are kept, never photo bytes.

**A .tgz is read forwards, twice.** It is one gzip stream without a table of contents, so a photo cannot be
fetched on its own. Adding it unpacks it once, to list the files and parse the sidecars. The import unpacks it a
second time and takes each photo as it passes, which works because the queue keeps the stored order. Only
the current photo is held. Going back, for a retry, starts the archive over. Album covers
would do that for every album, so they are drawn during the first pass, from the first of up to five photos per
album that the browser can decode: Google gives some HEIC photos the name `.jpg`. Unpacking into the browser's own
storage would allow random access, but needs as much free space again as the export.

**Large files are unpacked in pieces.** Browsers cap one buffer at about 2 GB, and Google compresses everything in
its archives, so a video cannot be sliced out of the zip as it is. Entries from 64 MB on are collected as 32 MB
Blobs (`blob-collector.ts`), which the browser keeps on disk. Private windows keep them in memory and run out at
about 2 GB. That only shows when the file is read, where the upload would report a lost connection, so the
collector reads one byte of every piece and says that there is no room.

A normal window has a limit of its own at first: Chrome starts keeping Blobs on disk only some seconds after the
page's first one, and until then refuses what does not fit into about 500 MB of memory. A refused piece is
therefore built again from its bytes, which are still at hand, for up to 15 seconds before the import gives up.
Playwright's headless shell does not have this limit; it takes Chrome itself to see it.

**Albums are filled into an existing album of the same name.** Only albums the user owns count, and of several
the oldest is used. This is what makes repeating an import safe. The cost is that photos can land in an album
that merely shares its name, or that other people can see, so the review marks both cases before anything is
uploaded. The import therefore does not start until the list of albums has loaded, unless no album is selected.
If the list cannot be loaded at the end, no album is touched, since creating them blind could duplicate every one.

**A photo in the trash is not restored.** The server counts it as a duplicate, but calling it "already in library"
would hide that it goes when the trash is emptied, so it gets a count of its own. The user deleted it, so
restoring it is left to them.

**A sidecar is only compared with photos whose names begin like its own.** The matching rules are tried one by
one, and running them for every pair in a folder froze the page for minutes at ten thousand photos. Adding or
removing a part repeats the matching for all of them.

**Albums are filled at the end, on Stop and every 500 photos.** Doing it per photo would multiply the requests. See
`2026-12-31-takeout-album-checkpoints-design.md`; at first they were filled only at the end.

**There is no "skip duplicates" option.** The server rejects a duplicate either way. Turning the option off only
uploaded the file first.

**Resuming after closing the tab means adding the files again.** A page cannot reopen files from an earlier
visit. Only two numbers are stored, per server and user, so the page can say how far the import got. The
duplicate check then skips what was already uploaded.

**Uploads stay one at a time.** Parallel uploads would change server load and memory use and are not part of
this change.

**Logging out drops the import.** The files belong to the person who picked them. An upload already on its way
finishes, and its result is ignored.

## Compatibility

Web only, with no server, API or sync change. A new web app on an older server sends the same requests as before,
plus `PUT /albums/{id}/assets` for existing albums, which every supported server has. Stock Immich and the
mobile apps, which have no Takeout import, see no difference. The only upstream file touched is
`web/src/routes/+layout.svelte`: one import and one line that renders the panel.
