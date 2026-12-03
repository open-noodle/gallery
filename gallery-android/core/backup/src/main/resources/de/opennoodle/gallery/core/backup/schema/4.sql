-- Device albums into server albums (slice 32). Kept here and not in the core: a reset of sync leaves the links as they were.

-- Each chosen device album goes into a server album of its name.
ALTER TABLE account ADD COLUMN sync_albums INTEGER NOT NULL DEFAULT 0 CHECK (sync_albums IN (0, 1));

-- Which server album a device album goes into.
CREATE TABLE album_link (
  account INTEGER NOT NULL REFERENCES account (id) ON DELETE CASCADE,
  volume TEXT NOT NULL,
  bucket_id TEXT NOT NULL,
  -- NULL: the server album was deleted. It is made again only when the user chooses albums or turns this on.
  remote_id BLOB CHECK (length(remote_id) = 16),
  name TEXT NOT NULL,
  PRIMARY KEY (account, volume, bucket_id)
) STRICT, WITHOUT ROWID;

-- What was put into a server album from here. What the user took out of it again is not put back.
CREATE TABLE album_added (
  account INTEGER NOT NULL REFERENCES account (id) ON DELETE CASCADE,
  album BLOB NOT NULL CHECK (length(album) = 16),
  asset BLOB NOT NULL CHECK (length(asset) = 16),
  PRIMARY KEY (account, album, asset)
) STRICT, WITHOUT ROWID;
