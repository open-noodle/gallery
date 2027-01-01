# Storage Migration

Noodle Gallery has a built-in tool for moving files between disk and S3-compatible object storage. It runs in both directions: all your existing files from disk to S3, or from S3 back to disk.

## Features

- Migrates in both directions, disk to S3 or S3 to disk.
- You choose which file types to move: originals, thumbnails, previews, full-size images, encoded videos, sidecars, person thumbnails and profile images.
- Before you start, the page shows how many files are on disk and in S3, and how large the originals are.
- An interrupted migration resumes. Start it again and the files already migrated are skipped.
- Running a migration several times is safe. Already-migrated files are detected and skipped.
- Every migration has a batch ID. With it, a migration that keeps the old copies can be rolled back as a whole.
- You set how many files migrate in parallel.
- Optimistic concurrency keeps the migration from colliding with files that are being uploaded while it runs.

## Prerequisites

1. Configure S3 storage. Set up your S3 environment variables as described in the [S3 Storage documentation](/features/s3-storage).

2. Set `IMMICH_STORAGE_BACKEND` to match the migration direction:
   - To migrate to S3: set `IMMICH_STORAGE_BACKEND=s3`
   - To migrate to disk: set `IMMICH_STORAGE_BACKEND=disk`

   New uploads made during the migration then go to the correct backend.

3. Recreate the containers after changing environment variables, with `docker compose up -d`. A restart alone does not apply them.

## Using the Admin UI

### Starting a Migration

1. Go to **Administration > Storage Migration** in the web UI. The page shows where your files are and moves them to the storage the server saves new uploads to. To move them the other way, change `IMMICH_STORAGE_BACKEND` and recreate the containers.
2. Every file type moves unless you leave some out with **Choose file types**.
3. On the way to S3, turn on **Include external libraries** if their files should move too. See [External Libraries](#external-libraries) first.
4. Under **After a file is copied**, choose whether the old copy is kept or deleted. Only a migration that keeps the old copies can be [rolled back](#rolling-back).
5. Under **Files moved at the same time**, set how many files move in parallel (default: 5). More is faster but uses more resources.
6. Click **Start migration**. If the old copies will be deleted, the page sums up what happens and asks you to confirm.

### External Libraries

By default, a migration to S3 leaves [external libraries](/features/libraries) alone: their original files and sidecars stay in your own folders. Thumbnails and other files Gallery makes for them move with the rest.

To move them too, turn on **Include external libraries**. If you also choose to delete each file after it is copied, the photos are deleted **from your own folders**, and S3 holds the only copy.

A library stays on disk when its folder is `/library`, `/upload`, `/thumbs`, `/encoded-video`, `/profile` or `/backups`, or lies inside one of them. Gallery's own folders have these names, so the library's files would get the same names in the bucket as Gallery's own files, such as uploaded photos. Those files fail and stay in your folder. Mounting the folder under another path would let them move, but at a cost: Gallery knows a library photo by its path, so the next scan imports every file as a new photo and moves the old photos to the trash, with their albums, favorites, edits and faces.

Once an external photo is on S3:

- Library scans leave it alone. Changing, moving or deleting the file in your folder no longer changes the photo in Gallery.
- If the file is still in your folder and you delete the photo in Gallery for good, the next scan imports it again.
- Deleting the library removes its photos from Gallery but leaves their files in the bucket. Files that a running migration has not moved yet stay in your folder. So does a file it is moving at that moment, and a copy of that file is left in the bucket.
- A migration back to disk puts the file back at its original path. The folder must be mounted, writable and still one of the library's import paths. Otherwise those files fail and stay on S3; fix the folder or the import path and run the migration again.
- If several photos use the same file, such as two libraries on one folder or a RAW and a JPEG with one sidecar, the source file is deleted only after all of them have moved.
- A library with one of the folder names above can be on S3 from an earlier release. A migration back to disk puts its files back in your folder and keeps their copies in the bucket, even if the migration deletes the old copies, because an uploaded photo can have the same name there. A rollback does not point such a photo back at the bucket: it stays on disk and counts as failed.
- Before [going back to an earlier release](/install/upgrading#rolling-back-to-an-earlier-release) up to v6.0.1, move external libraries back to disk. Library scans in those releases move external photos on S3 to the trash.

:::warning
Up to v6.0.1, every migration to S3 included external libraries, and the next library scan moved the migrated photos to the trash. If the files are still in your folders, scan the library again to bring the photos back. If they were deleted, run a migration to disk with **Originals** selected to return them to your folders, then scan the library. Do this before the trash is emptied, which happens after 30 days by default.
:::

### Monitoring Progress

While a migration runs, the page shows how many files are still to go and how many are being copied. You can close it: the migration runs on the server.

When the migration has ended, the page counts your files again and shows how many are still in the old place. A file that could not be moved stays where it is and keeps working. The server log names it and says why.

The page that started the migration also shows the **batch ID**, unless the migration deletes the old copies. Save it if you may want to roll back: the page stops showing it once you leave. The server log has it too, in the line `Finished queueing … files for storage migration (batchId=…)`, but Docker usually deletes that log when the container is recreated, for example by an update or a changed environment variable.

### Rolling Back

If you need to undo a migration:

1. Find the **batch ID** of the migration, on the page that started it or in the server log.
2. Open **Roll back a migration** at the bottom of the page and enter it.
3. Click **Roll back**. Gallery then uses the old location of every file of that batch again.

:::warning
Rollback only reverts the **database paths**. If the old copies were deleted, by the migration or by you, your photos will not load after a rollback, and no later migration repairs that. To go back, run a migration in the opposite direction instead.
:::

## Using the API

The migration tool exposes four API endpoints under `/storage-migration`:

### Get Estimate

```
GET /storage-migration/estimate?direction=toS3
```

Returns file counts by type and the size of the originals in bytes. Add `&includeExternalLibraries=true` to count external libraries for a migration to S3.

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
- Keep the old copies in your first migration, so you can check that everything works before deleting them. Do not empty the folder or the bucket by hand: files that were not moved are still used from there. After a migration to S3, the nightly integrity check lists the old photos, videos and thumbnails as untracked files under **Administration > Maintenance**, and you can delete them there. After that, the migration can no longer be rolled back.
- Only one migration runs at a time. Starting a second one while the first is in progress returns an error.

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

A file already at the target (usually this file's own copy, from an earlier run or from a migration in the other direction that kept the old copies) is reused only when its size matches the source. A different size fails that file with an error naming both paths, and the asset keeps its current file rather than being pointed at the wrong one. To fix it, first open the target file named in the error. If it shows the same photo or video as the source, even cut short, it is left over: delete it and start the migration again. If it shows a different one, it belongs to another asset: leave it where it is. The asset that failed keeps working from its current location. Interrupted copies never leave a partial target: disk writes go to a temporary file that is renamed into place, and S3 uploads are atomic. A partial target is left by an older release, or by a host crash or power loss right after a disk write. Thumbnails and encoded videos made while Gallery stores files in S3 are rendered on disk at this same path and then uploaded, so a render that stopped part-way or an upload that failed also leaves a file at the target of a later migration to disk.

### Path Transformation

The migration converts between absolute disk paths and relative S3 keys:

- Disk to S3: strip the media location prefix, so `/usr/src/app/upload/library/...` becomes `library/...`
- S3 to Disk: prepend the media location prefix
- External libraries: the key is the whole path without its leading slash, so `/mnt/photos/a.jpg` becomes `mnt/photos/a.jpg`, and a migration to disk restores the same path

The S3 storage backend uses relative paths, the disk backend absolute ones. That convention lets [dual backend routing](/features/s3-storage#dual-backend-routing) work transparently.

### Concurrency Safety

Each per-file job uses **optimistic concurrency** when updating the database: the UPDATE statement includes a WHERE clause matching the old path. If the path was changed by a concurrent upload or another migration job, the UPDATE affects 0 rows and the job logs a skip rather than corrupting data. This makes migrations safe to run while the system is serving live uploads.

### Rollback

Rollback reads every log entry for a given `batchId` and reverses each path update with the same optimistic concurrency pattern (UPDATE WHERE path = newPath, SET path = oldPath). If all reversals succeed, the log entries for that batch are deleted. If any fail, the log is kept for debugging. A file the [storage template](/features/s3-storage#storage-template-on-s3) moved after the migration no longer has the migrated path, so rollback skips it. An original or a sidecar of an external library whose old key is inside one of Gallery's own folders (`library/`, `upload/` and so on) is not reversed either: it counts as failed and stays on disk, because an uploaded photo can have that key by now. Rollback never moves files. It only reverts database paths, so if source files were deleted during the migration you need a migration in the opposite direction to bring the files back.
