# Storage Migration

Noodle Gallery has a built-in tool for moving files between disk and S3-compatible object storage. It runs in both directions: all your existing files from disk to S3, or from S3 back to disk.

## Features

- Migrates in both directions, disk to S3 or S3 to disk.
- You choose which file types to move: originals, thumbnails, previews, full-size images, encoded videos, sidecars, person thumbnails and profile images.
- An estimate before you start shows file counts and the data size to expect.
- An interrupted migration resumes. Start it again and the files already migrated are skipped.
- Running a migration several times is safe. Already-migrated files are detected and skipped.
- Every migration creates a batch ID, so you can roll a whole batch back to the original file paths.
- You set how many files migrate in parallel.
- Optimistic concurrency keeps the migration from colliding with files that are being uploaded while it runs.

## Prerequisites

1. Configure S3 storage. Set up your S3 environment variables as described in the [S3 Storage documentation](/features/s3-storage).

2. Set `IMMICH_STORAGE_BACKEND` to match the migration direction:
   - To migrate to S3: set `IMMICH_STORAGE_BACKEND=s3`
   - To migrate to disk: set `IMMICH_STORAGE_BACKEND=disk`

   New uploads made during the migration then go to the correct backend.

3. Restart Gallery after changing environment variables.

## Using the Admin UI

### Starting a Migration

1. Go to **Administration > Storage Migration** in the web UI.
2. Select the migration direction (Disk to S3 or S3 to Disk).
3. Click **Get Estimate** to see how many files will be migrated and the estimated data size.
4. Choose which file types to include (all are selected by default).
5. Set the concurrency level (default: 5). Higher values migrate faster but use more resources.
6. Choose whether to delete source files after successful migration.
7. Click **Start Migration**.

### External Libraries

By default, a migration to S3 leaves [external libraries](/features/libraries) alone: their original files and sidecars stay in your own folders. Thumbnails and other files Gallery makes for them move with the rest.

To move them too, turn on **Include external libraries**. If you also delete source files, the photos are deleted **from your own folders**, and S3 holds the only copy.

A library stays on disk when its folder is `/library`, `/upload`, `/thumbs`, `/encoded-video`, `/profile` or `/backups`, or lies inside one of them. Gallery's own folders have these names, so the library's files would get the same names in the bucket as Gallery's own files, such as uploaded photos. Those files fail and stay in your folder. Mounting the folder under another path would let them move, but at a cost: Gallery knows a library photo by its path, so the next scan imports every file as a new photo and moves the old photos to the trash, with their albums, favorites, edits and faces.

Once an external photo is on S3:

- Library scans leave it alone. Changing, moving or deleting the file in your folder no longer changes the photo in Gallery.
- If the file is still in your folder and you delete the photo in Gallery for good, the next scan imports it again.
- Deleting the library removes its photos from Gallery but leaves their files in the bucket. Files that a running migration has not moved yet stay in your folder. So does a file it is moving at that moment, and a copy of that file is left in the bucket.
- A migration back to disk puts the file back at its original path. The folder must be mounted, writable and still one of the library's import paths. Otherwise those files fail and stay on S3; fix the folder or the import path and run the migration again.
- If several photos use the same file, such as two libraries on one folder or a RAW and a JPEG with one sidecar, the source file is deleted only after all of them have moved.
- A library with one of the folder names above can be on S3 from an earlier release. A migration back to disk puts its files back in your folder and keeps their copies in the bucket, even if you delete source files, because an uploaded photo can have the same name there. A rollback does not point such a photo back at the bucket: it stays on disk and counts as failed.
- Before [going back to an earlier release](/install/upgrading#rolling-back-to-an-earlier-release) up to v6.0.1, move external libraries back to disk. Library scans in those releases move external photos on S3 to the trash.

:::warning
Up to v6.0.1, every migration to S3 included external libraries, and the next library scan moved the migrated photos to the trash. If the files are still in your folders, scan the library again to bring the photos back. If they were deleted, run a migration to disk with **Originals** selected to return them to your folders, then scan the library. Do this before the trash is emptied, which happens after 30 days by default.
:::

### Monitoring Progress

The status panel shows:

- Whether a migration is currently active
- Number of waiting, active, completed, and failed jobs

### Rolling Back

If you need to undo a migration:

1. Copy the **batch ID** from when the migration was started (shown in the UI and server logs).
2. Enter it in the **Rollback** section.
3. Click **Rollback**. This reverts all database path changes for that batch.

:::warning
Rollback only reverts the **database paths**. If you enabled "delete source files" during the migration, the original files are gone and rollback cannot bring them back. To fully revert, run a migration in the opposite direction.
:::

## Using the API

The migration tool exposes four API endpoints under `/storage-migration`:

### Get Estimate

```
GET /storage-migration/estimate?direction=toS3
```

Returns file counts by type and estimated total size in bytes. Add `&includeExternalLibraries=true` to count external libraries for a migration to S3.

### Start Migration

```
POST /storage-migration/start
Content-Type: application/json

{
  "direction": "toS3",
  "deleteSource": false,
  "concurrency": 5,
  "includeExternalLibraries": false,
  "fileTypes": {
    "originals": true,
    "thumbnails": true,
    "previews": true,
    "fullsize": true,
    "encodedVideos": true,
    "sidecars": true,
    "personThumbnails": true,
    "profileImages": true
  }
}
```

Returns a `batchId` that can be used for rollback.

### Check Status

```
GET /storage-migration/status
```

Returns whether a migration is active and job counts.

### Rollback

```
POST /storage-migration/rollback/{batchId}
```

Reverts all path changes from the specified batch.

## Tips

- Back up your database before you start. The migration is built to be safe, but a backup is a cheap extra net.
- Start with a low concurrency (3 to 5) and raise it if your system handles it well.
- Leave "delete source" off for the first migration, so you can check that everything works before removing source files.
- Only one migration runs at a time. Starting a second one while the first is in progress returns an error. The [nightly retry](/features/s3-storage#faq) of uploads that S3 refused counts as one while it runs.

## Technical Implementation

### Migration Log Table

Migrations are tracked in a dedicated `storage_migration_log` table:

```
┌─────────────────────────────┐
│   storage_migration_log     │
├─────────────────────────────┤
│ id (UUID PK)                │
│ entityType (varchar)        │  'asset', 'assetFile', 'person', 'user'
│ entityId (UUID)             │
│ fileType (varchar?)         │  'original', 'thumbnail', 'preview', etc.
│ oldPath (text)              │
│ newPath (text)              │
│ direction (varchar)         │  'toS3' or 'toDisk'
│ batchId (UUID, indexed)     │
│ migratedAt (timestamp)      │
└─────────────────────────────┘
```

Each migrated file gets one log row. The `batchId` groups every file from a single run, so rollback can work a whole batch at a time.

### Job Architecture

Migration uses BullMQ with a two-phase approach:

```
Admin clicks "Start"
        │
        ▼
┌───────────────────┐     ┌───────────────────┐
│ QueueAll job       │     │ Single job (×N)    │
│                   │     │                   │
│ Streams files from│────►│ 1. Check source   │
│ DB in batches of  │     │ 2. Check target   │
│ 1000, queues      │     │    (idempotency)  │
│ individual jobs   │     │ 3. Stream copy    │
│                   │     │ 4. Update DB path │
│ Sets concurrency  │     │ 5. Log migration  │
│ on the queue      │     │ 6. Delete source? │
└───────────────────┘     └───────────────────┘
```

The orchestrator job streams file records from 8 sources (assets, asset files by type, person thumbnails and user profile images), batches them and queues one migration job per file. Worker concurrency follows the value you set, from 1 to 20, default 5.

A file already at the target (usually this file's own copy, from an earlier run or from a migration in the other direction with "delete source" off) is reused only when its size matches the source. A different size fails that file with an error naming both paths, and the asset keeps its current file rather than being pointed at the wrong one. To fix it, first open the target file named in the error. If it shows the same photo or video as the source, even cut short, it is left over: delete it and start the migration again. If it shows a different one, it belongs to another asset: leave it where it is. The asset that failed keeps working from its current location. Interrupted copies never leave a partial target: disk writes go to a temporary file that is renamed into place, and S3 uploads are atomic. A partial target is left by an older release, or by a host crash or power loss right after a disk write. Thumbnails and encoded videos made while Gallery stores files in S3 are rendered on disk at this same path and then uploaded, so a render that stopped part-way or an upload that failed also leaves a file at the target of a later migration to disk.

For originals and sidecars under `library/`, and for those of external libraries, the contents have to match as well. RAW files from one camera often have the same size, and an edit can leave a file at its old size. Gallery can usually tell from the object's ETag that the contents match. If not, for example because the bucket encrypts with its own KMS key, it downloads the object and compares it. Other contents fail like a different size.

While S3 cannot be reached, the [storage template](/features/s3-storage#storage-template-on-s3) can give a photo on disk the name that another photo has in S3. A migration cannot put both in one place. So the second one fails with an error naming both paths, and keeps working from its current location.

A sidecar is always compared by its contents, because an edit can leave its size the same. On the way to S3, an older copy in the bucket that no photo uses is replaced with the current one. On the way to disk, a sidecar with other contents fails like any other file.

"Delete source" keeps a file that another photo or video still uses.

### Path Transformation

The migration converts between absolute disk paths and relative S3 keys:

- Disk to S3: strip the media location prefix, so `/usr/src/app/upload/library/...` becomes `library/...`
- S3 to Disk: prepend the media location prefix
- External libraries: the key is the whole path without its leading slash, so `/mnt/photos/a.jpg` becomes `mnt/photos/a.jpg`, and a migration to disk restores the same path

The S3 storage backend uses relative paths, the disk backend absolute ones. That convention lets [dual backend routing](/features/s3-storage#dual-backend-routing) work transparently.

### Concurrency Safety

Each per-file job uses **optimistic concurrency** when updating the database: the UPDATE statement includes a WHERE clause matching the old path. If the path was changed by a concurrent upload or another migration job, the UPDATE affects 0 rows and the job logs a skip rather than corrupting data. This makes migrations safe to run while the system is serving live uploads.

An original or a sidecar under `library/` also keeps its name reserved while it is copied. Its photo can be renamed or deleted in that time, and the storage template could otherwise give the name to another photo, whose file the copy would then replace.

### Rollback

Rollback reads every log entry for a given `batchId` and reverses each path update with the same optimistic concurrency pattern (UPDATE WHERE path = newPath, SET path = oldPath). If all reversals succeed, the log entries for that batch are deleted. If any fail, the log is kept for debugging. A file the [storage template](/features/s3-storage#storage-template-on-s3) moved after the migration no longer has the migrated path, so rollback skips it. An original or a sidecar of an external library whose old key is inside one of Gallery's own folders (`library/`, `upload/` and so on) is not reversed either: it counts as failed and stays on disk, because an uploaded photo can have that key by now. The same goes for an original or a sidecar whose old path under `library/` is another photo's by now: it keeps its current path and counts as failed. Rollback never moves files. It only reverts database paths, so if source files were deleted during the migration you need a migration in the opposite direction to bring the files back.
