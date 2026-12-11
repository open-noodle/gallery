-- The journal (4.5): what cannot be derived. Everything but the install's own id belongs to one account.

CREATE TABLE account (
  id INTEGER PRIMARY KEY,
  user_id BLOB NOT NULL,
  local TEXT NOT NULL,
  -- What the user chose; kept while a session that the server ended waits for its user.
  enabled INTEGER NOT NULL DEFAULT 0 CHECK (enabled IN (0, 1)),
  mobile_photos INTEGER NOT NULL DEFAULT 0 CHECK (mobile_photos IN (0, 1)),
  mobile_videos INTEGER NOT NULL DEFAULT 0 CHECK (mobile_videos IN (0, 1)),
  UNIQUE (user_id, local)
) STRICT;

CREATE TABLE install (
  one INTEGER PRIMARY KEY CHECK (one = 1),
  device_id TEXT NOT NULL
) STRICT;

-- A file of the media store is (volume, store_version, media_id); one that was shared is ('', '', the id of its request).

-- The last try for each file. Deleted when the server has it.
CREATE TABLE attempt (
  account INTEGER NOT NULL REFERENCES account (id) ON DELETE CASCADE,
  volume TEXT NOT NULL,
  store_version TEXT NOT NULL,
  media_id INTEGER NOT NULL,
  size INTEGER NOT NULL,
  modified_at INTEGER NOT NULL,
  -- NULL: it could not even be read.
  sha1 BLOB CHECK (length(sha1) = 20),
  request_id TEXT NOT NULL,
  -- sending: on its way. checking: nobody knows. failed: the server does not have it.
  phase TEXT NOT NULL CHECK (phase IN ('sending', 'checking', 'failed')),
  tries INTEGER NOT NULL,
  changes INTEGER NOT NULL,
  failed_at INTEGER NOT NULL,
  next_at INTEGER NOT NULL,
  error TEXT,
  detail TEXT,
  PRIMARY KEY (account, volume, store_version, media_id)
) STRICT, WITHOUT ROWID;

-- Bytes the server took or has in another form, until a sync says the same.
CREATE TABLE accepted (
  account INTEGER NOT NULL REFERENCES account (id) ON DELETE CASCADE,
  sha1 BLOB NOT NULL CHECK (length(sha1) = 20),
  remote_id BLOB NOT NULL,
  -- same: the asset has these bytes. other: it has others, the server keeps it instead. unknown: it could not be looked at.
  relation TEXT NOT NULL CHECK (relation IN ('same', 'other', 'unknown')),
  trashed INTEGER NOT NULL CHECK (trashed IN (0, 1)),
  accepted_at INTEGER NOT NULL,
  -- The end of the last complete sync when it was accepted, and of the first one after that without it.
  synced_at INTEGER,
  absent_at INTEGER,
  PRIMARY KEY (account, sha1)
) STRICT, WITHOUT ROWID;

-- What is still to do for an accepted one. Nothing of it ever fails the upload.
CREATE TABLE followup (
  id INTEGER PRIMARY KEY,
  account INTEGER NOT NULL REFERENCES account (id) ON DELETE CASCADE,
  sha1 BLOB NOT NULL CHECK (length(sha1) = 20),
  remote_id BLOB NOT NULL,
  -- remember: the file's next edit replaces these bytes. stack: on the asset with the bytes of target. album, space: add it
  -- to the one target names.
  kind TEXT NOT NULL CHECK (kind IN ('remember', 'stack', 'album', 'space')),
  volume TEXT NOT NULL,
  store_version TEXT NOT NULL,
  media_id INTEGER NOT NULL,
  target BLOB NOT NULL,
  tries INTEGER NOT NULL DEFAULT 0,
  failed_at INTEGER NOT NULL DEFAULT 0,
  next_at INTEGER NOT NULL DEFAULT 0,
  UNIQUE (account, sha1, kind, volume, store_version, media_id, target)
) STRICT;

-- What the user asked to upload.
CREATE TABLE manual (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  account INTEGER NOT NULL REFERENCES account (id) ON DELETE CASCADE,
  volume TEXT NOT NULL,
  store_version TEXT NOT NULL,
  media_id INTEGER NOT NULL,
  -- Of a shared file only.
  path TEXT,
  name TEXT NOT NULL,
  video INTEGER NOT NULL CHECK (video IN (0, 1)),
  created_at INTEGER NOT NULL,
  -- "album <id>" and "space <id>", one per line.
  destinations TEXT NOT NULL,
  state TEXT NOT NULL CHECK (state IN ('waiting', 'failed')),
  error TEXT,
  detail TEXT
) STRICT;
CREATE INDEX manual_file ON manual (account, volume, store_version, media_id);
