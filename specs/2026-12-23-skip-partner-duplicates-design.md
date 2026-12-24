# Skip uploading photos a partner already shares with you

Status: implemented. Part of issue 1455.

## Problem

A shares their library with B through partner sharing, with "show in timeline" on. B's phone holds many of the same
files. Duplicates are recognised per account only, so B's backup stores a second copy and B's timeline shows the photo
twice.

## Decision

A server setting, `server.skipPartnerDuplicates`, off by default. When it is on, the server answers "duplicate" (with
the partner's asset id) for a file that a partner already shares into the uploader's timeline. It is opt-in because it
changes what a backup means: a skipped photo has no copy in the uploader's own library.

A partner's asset counts only when all of these hold:

| Condition                                                                           | Why                                                                                                  |
| ----------------------------------------------------------------------------------- | ---------------------------------------------------------------------------------------------------- |
| The setting is on and the request is not a shared-link upload                       | A link guest must not learn about, or be handed, someone's partner's asset                           |
| The uploader has nothing of their own with this checksum                            | Their own asset (trashed or not) and their own tombstone answer exactly as before                    |
| A `partner` row shares the owner with the uploader, `inTimeline`, owner not deleted | Only what the uploader already sees in their timeline                                                |
| Same checksum, `visibility = timeline`, `status = active`, `deletedAt IS NULL`      | Archived, locked, hidden and trashed assets are not in the uploader's timeline      |
| Not a video with an `asset_exif.livePhotoCID`                                       | An edited Live Photo would be handed the partner's video id, and `requireLivePhotoAccess` refuses it |

Spaces are not covered. Nothing is written for a skipped upload: no row, no sync payload, no migration.

## Where it hooks in

One call each in the three places that answer "duplicate" before reading a file:

- `AssetMediaService.getUploadAssetIdByChecksum`: the `x-immich-checksum` header of `POST /assets` and
  `POST /assets/raw`
- `AssetMediaService.bulkUploadCheck`
- `AssetUploadService.startUpload`: resumable uploads

The rule is in `server/src/gallery/utils/partner-duplicates.ts`, its query in
`server/src/gallery/repositories/partner-duplicate.repository.ts`. A file sent without a checksum is stored as before:
the server only knows its digest after it has the bytes, and the constraint it then hits is per owner.

## The matrix

`server/test/medium/specs/gallery/partner-duplicate-upload-matrix.medium.spec.ts` runs every combination through all
three entry points against a real database.

| Setting | Relation of owner to uploader      | State of the owner's asset          | Answer    |
| ------- | ---------------------------------- | ----------------------------------- | --------- |
| on      | partner, in timeline               | timeline                            | duplicate |
| on      | partner, in timeline               | archived, locked, hidden or trashed | accepted  |
| on      | partner, not in timeline           | any                                 | accepted  |
| on      | the uploader shares with the owner | any                                 | accepted  |
| on      | none (also: uploader is an admin)  | any                                 | accepted  |
| on      | partner who is deleted             | any                                 | accepted  |
| off     | any                                | any                                 | accepted  |

## When the answer changes

The server keeps no memory of a skipped file. When the partner trashes or deletes theirs, archives it, or stops
sharing, the next check says "accept", and an app that asks again uploads its own copy.

## What each client sees

| Client                                     | Effect                                                                                                 |
| ------------------------------------------ | ------------------------------------------------------------------------------------------------------ |
| Gallery native iOS and Android, old or new | They ask before sending, so they skip the file. No app change is needed, and no new field is sent      |
| Web upload                                 | Reports a duplicate. Adding to an album adds the partner's asset, which partner sharing already allows |
| `immich-cli`                               | Reports a duplicate. `--delete-duplicates` deletes the local file                                      |
| Gallery Flutter app and stock Immich apps  | No change: they send neither a checksum header nor a bulk check, so their uploads are stored as before |
| New app, old server                        | The setting does not exist and nothing is skipped                                                      |
| Stock Immich server on a Gallery database  | Ignores the setting. `scripts/revert-to-immich.sql` removes the key                                    |

## Known limits

- A skipped photo is not a backup of the uploader's own. It exists only in the partner's library until the uploader's
  app uploads its own copy.
- Linked albums and spaces receive the partner's asset, not a copy owned by the uploader. It leaves them if the partner
  deletes it.
- Live Photo videos are never matched. Where a client sends the video before asking about the still (the iOS upload
  extension, or a folder upload of both files), the video is stored for the uploader although the still is skipped. The
  extension sends it hidden; a folder upload leaves a separate video.
- The native apps treat an asset of another owner as unknown (`Settler.relation`): the backup page keeps counting these
  photos as "confirming", and "Check every photo" lists them as missing. A follow-up changes both apps together.
- "Free up space" offers only photos the user owns on the server, so it keeps the device copy.
