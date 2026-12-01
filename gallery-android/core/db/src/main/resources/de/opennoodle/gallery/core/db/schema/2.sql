-- Slice 7: what the device scan and the hasher remember.

-- 0: the store still lists it or may list it again, but it cannot be read now: not among the photos the user picked, or kept in
-- a cloud. The row stays, with its checksum and its place.
ALTER TABLE device_asset ADD COLUMN available INTEGER NOT NULL DEFAULT 1 CHECK (available IN (0, 1));

DROP INDEX device_asset_backup;
CREATE INDEX device_asset_backup ON device_asset (
  created_at DESC, row_key DESC, album_key, checksum, state, extension, available
);
-- A file of another version of the store is found again by its folder and name.
CREATE INDEX device_asset_name ON device_asset (album_key, name);

-- A pass over a whole volume that has not ended yet. store_version and generation were read before its first row; every
-- media id from before_id up is done.
CREATE TABLE device_pass (
  volume TEXT NOT NULL PRIMARY KEY,
  store_version TEXT NOT NULL,
  generation INTEGER NOT NULL,
  before_id INTEGER NOT NULL
) STRICT, WITHOUT ROWID;

-- Volumes with files that are not mounted. Their files wait for them.
CREATE TABLE device_missing_volume (
  volume TEXT NOT NULL PRIMARY KEY
) STRICT, WITHOUT ROWID;

-- The last failure to hash the current version of a file. Apart from device_asset, where a write rebuilds the timeline.
CREATE TABLE device_hash_failure (
  row_key INTEGER PRIMARY KEY REFERENCES device_asset (row_key) ON DELETE CASCADE ON UPDATE CASCADE,
  reason TEXT NOT NULL,
  attempts INTEGER NOT NULL,
  retry_at INTEGER NOT NULL
) STRICT;
