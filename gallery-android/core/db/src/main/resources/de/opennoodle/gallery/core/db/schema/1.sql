-- The core database, version 1. Spec 3.5: ids are 16-byte blobs, times epoch milliseconds, enums text, JSON text.
-- Each numbered file runs once, in order; a fresh install runs them all.
--
-- Remote tables hold what the server sent to one account (sync_state.account). They have no foreign keys: streams
-- arrive in any order (4.4, rule 2). `mark` is the reset generation a row was last seen in; a row below
-- sync_state.mark is stale: still shown, never counted as backed up, removed by the resync's SyncCompleteV1 (rule 6).
-- Link tables are WITHOUT ROWID: the row is its key, so a second b-tree holding the same bytes would only cost.

CREATE TABLE account (
  id INTEGER PRIMARY KEY,
  user_id BLOB NOT NULL,
  local TEXT NOT NULL,
  UNIQUE (user_id, local)
) STRICT;

-- Row identity (RowKey) for remote_asset and device_asset together, so a photo keeps its number across local -> merged.
CREATE TABLE row_sequence (
  id INTEGER PRIMARY KEY CHECK (id = 1),
  next INTEGER NOT NULL
) STRICT;
INSERT INTO row_sequence VALUES (1, 1);

CREATE TABLE sync_state (
  id INTEGER PRIMARY KEY CHECK (id = 1),
  account INTEGER REFERENCES account (id),
  -- The session whose checkpoints the rows follow. The server keeps those per session, so a new one starts from nothing.
  generation INTEGER,
  mark INTEGER NOT NULL,
  resetting INTEGER NOT NULL CHECK (resetting IN (0, 1)),
  -- When a stream of that session last ended with SyncCompleteV1. Null: what is missing here may only not have arrived.
  completed_at INTEGER
) STRICT;
INSERT INTO sync_state VALUES (1, NULL, NULL, 1, 0, NULL);

-- Acks of batches already written. `sent` turns 1 once the server has it.
CREATE TABLE sync_ack (
  type TEXT NOT NULL PRIMARY KEY,
  ack TEXT NOT NULL,
  sent INTEGER NOT NULL CHECK (sent IN (0, 1))
) STRICT, WITHOUT ROWID;

-- Server config, features, version and the like, as the server sent them.
CREATE TABLE server_cache (
  account INTEGER NOT NULL REFERENCES account (id) ON DELETE CASCADE,
  key TEXT NOT NULL,
  value TEXT NOT NULL,
  fetched_at INTEGER NOT NULL,
  PRIMARY KEY (account, key)
) STRICT, WITHOUT ROWID;

-- File types the server takes. No row for an account means the server sent no list: everything is accepted.
CREATE TABLE server_media_type (
  account INTEGER NOT NULL REFERENCES account (id) ON DELETE CASCADE,
  extension TEXT NOT NULL,
  PRIMARY KEY (account, extension)
) STRICT, WITHOUT ROWID;

-- Remote tables: people and accounts

CREATE TABLE user (
  id BLOB NOT NULL PRIMARY KEY,
  name TEXT NOT NULL,
  email TEXT NOT NULL,
  has_profile_image INTEGER NOT NULL,
  profile_changed_at INTEGER NOT NULL,
  avatar_color TEXT NOT NULL,
  mark INTEGER NOT NULL
) STRICT, WITHOUT ROWID;

CREATE TABLE auth_user (
  id BLOB NOT NULL PRIMARY KEY,
  name TEXT NOT NULL,
  email TEXT NOT NULL,
  is_admin INTEGER NOT NULL,
  has_profile_image INTEGER NOT NULL,
  profile_changed_at INTEGER NOT NULL,
  avatar_color TEXT NOT NULL,
  quota_size_in_bytes INTEGER NOT NULL,
  quota_usage_in_bytes INTEGER NOT NULL,
  pin_code TEXT,
  mark INTEGER NOT NULL
) STRICT, WITHOUT ROWID;

CREATE TABLE user_metadata (
  user_id BLOB NOT NULL,
  key TEXT NOT NULL,
  value TEXT NOT NULL,
  mark INTEGER NOT NULL,
  PRIMARY KEY (user_id, key)
) STRICT, WITHOUT ROWID;

CREATE TABLE partner (
  shared_by_id BLOB NOT NULL,
  shared_with_id BLOB NOT NULL,
  in_timeline INTEGER NOT NULL,
  mark INTEGER NOT NULL,
  PRIMARY KEY (shared_by_id, shared_with_id)
) STRICT, WITHOUT ROWID;
CREATE INDEX partner_shared_with ON partner (shared_with_id);

-- Remote tables: assets

CREATE TABLE remote_asset (
  row_key INTEGER PRIMARY KEY,
  id BLOB NOT NULL UNIQUE,
  owner_id BLOB NOT NULL,
  checksum BLOB NOT NULL,
  name TEXT NOT NULL,
  type TEXT NOT NULL,
  visibility TEXT NOT NULL,
  created_at INTEGER NOT NULL,
  updated_at INTEGER NOT NULL,
  uploaded_at INTEGER,
  -- Wall clock of the place the photo was taken, as if it were UTC. Never converted.
  local_date_time INTEGER,
  deleted_at INTEGER,
  width INTEGER,
  height INTEGER,
  duration_ms INTEGER,
  is_favorite INTEGER NOT NULL,
  is_edited INTEGER NOT NULL,
  live_photo_video_id BLOB,
  stack_id BLOB,
  library_id BLOB,
  thumb_hash BLOB,
  -- Derived when written: the day the photo sits under (days since 1970) and the average color (ARGB, 0 unknown).
  group_day INTEGER NOT NULL,
  color INTEGER NOT NULL,
  -- All a timeline reads of a row, in one integer: 32 bits day, 24 bits color, 1 bit whether there is one, 7 bits TileFlags.
  tile INTEGER NOT NULL GENERATED ALWAYS AS (
    (group_day << 32) | ((color & 0xffffff) << 8) | ((color <> 0) << 7) | 32 | (type = 'video')
      | ((live_photo_video_id IS NOT NULL) << 1) | (is_favorite << 2) | (is_edited << 3) | ((stack_id IS NOT NULL) << 4)
  ) VIRTUAL,
  mark INTEGER NOT NULL
) STRICT;
CREATE UNIQUE INDEX remote_asset_owner_checksum ON remote_asset (owner_id, checksum) WHERE library_id IS NULL;
CREATE UNIQUE INDEX remote_asset_owner_library_checksum
  ON remote_asset (owner_id, library_id, checksum) WHERE library_id IS NOT NULL;
-- Covering: the timeline reads nothing but this index.
CREATE INDEX remote_asset_timeline ON remote_asset (
  group_day DESC, created_at DESC, row_key DESC, id, owner_id, library_id, stack_id, tile
) WHERE deleted_at IS NULL AND visibility = 'timeline';
-- Matches a device file to any server row with its bytes, whatever its visibility.
CREATE INDEX remote_asset_checksum ON remote_asset (checksum, owner_id, deleted_at, mark);
CREATE INDEX remote_asset_stack ON remote_asset (stack_id) WHERE stack_id IS NOT NULL;
CREATE INDEX remote_asset_library ON remote_asset (library_id) WHERE library_id IS NOT NULL;
CREATE INDEX remote_asset_live_photo ON remote_asset (live_photo_video_id) WHERE live_photo_video_id IS NOT NULL;
CREATE INDEX remote_asset_uploaded ON remote_asset (uploaded_at);

CREATE TABLE remote_exif (
  asset_id BLOB NOT NULL PRIMARY KEY,
  city TEXT,
  state TEXT,
  country TEXT,
  date_time_original INTEGER,
  description TEXT,
  height INTEGER,
  width INTEGER,
  exposure_time TEXT,
  f_number REAL,
  file_size INTEGER,
  focal_length REAL,
  latitude REAL,
  longitude REAL,
  iso INTEGER,
  make TEXT,
  model TEXT,
  lens TEXT,
  orientation TEXT,
  time_zone TEXT,
  rating INTEGER,
  projection_type TEXT,
  mark INTEGER NOT NULL
) STRICT;
CREATE INDEX remote_exif_place ON remote_exif (latitude, longitude) WHERE latitude IS NOT NULL;
CREATE INDEX remote_exif_city ON remote_exif (city) WHERE city IS NOT NULL;

CREATE TABLE remote_asset_cloud_id (
  asset_id BLOB NOT NULL PRIMARY KEY,
  cloud_id TEXT,
  created_at INTEGER,
  adjustment_time INTEGER,
  latitude REAL,
  longitude REAL,
  mark INTEGER NOT NULL
) STRICT, WITHOUT ROWID;

CREATE TABLE asset_edit (
  id BLOB NOT NULL PRIMARY KEY,
  asset_id BLOB NOT NULL,
  action TEXT NOT NULL,
  parameters TEXT NOT NULL,
  sequence INTEGER NOT NULL,
  mark INTEGER NOT NULL
) STRICT, WITHOUT ROWID;
CREATE INDEX asset_edit_asset ON asset_edit (asset_id);

CREATE TABLE asset_ocr (
  id BLOB NOT NULL PRIMARY KEY,
  asset_id BLOB NOT NULL,
  x1 REAL NOT NULL,
  y1 REAL NOT NULL,
  x2 REAL NOT NULL,
  y2 REAL NOT NULL,
  x3 REAL NOT NULL,
  y3 REAL NOT NULL,
  x4 REAL NOT NULL,
  y4 REAL NOT NULL,
  box_score REAL NOT NULL,
  text_score REAL NOT NULL,
  recognized_text TEXT NOT NULL,
  is_visible INTEGER NOT NULL,
  mark INTEGER NOT NULL
) STRICT;
CREATE INDEX asset_ocr_asset ON asset_ocr (asset_id);

CREATE TABLE asset_face (
  id BLOB NOT NULL PRIMARY KEY,
  asset_id BLOB NOT NULL,
  person_id BLOB,
  image_width INTEGER NOT NULL,
  image_height INTEGER NOT NULL,
  bounding_box_x1 INTEGER NOT NULL,
  bounding_box_y1 INTEGER NOT NULL,
  bounding_box_x2 INTEGER NOT NULL,
  bounding_box_y2 INTEGER NOT NULL,
  source_type TEXT NOT NULL,
  is_visible INTEGER NOT NULL,
  deleted_at INTEGER,
  mark INTEGER NOT NULL
) STRICT, WITHOUT ROWID;
CREATE INDEX asset_face_asset ON asset_face (asset_id);
CREATE INDEX asset_face_person ON asset_face (person_id, asset_id) WHERE is_visible = 1 AND deleted_at IS NULL;

CREATE TABLE person (
  id BLOB NOT NULL PRIMARY KEY,
  created_at INTEGER NOT NULL,
  updated_at INTEGER NOT NULL,
  owner_id BLOB NOT NULL,
  name TEXT NOT NULL,
  face_asset_id BLOB,
  is_favorite INTEGER NOT NULL,
  is_hidden INTEGER NOT NULL,
  color TEXT,
  birth_date INTEGER,
  mark INTEGER NOT NULL
) STRICT, WITHOUT ROWID;
CREATE INDEX person_owner ON person (owner_id);

CREATE TABLE stack (
  id BLOB NOT NULL PRIMARY KEY,
  created_at INTEGER NOT NULL,
  updated_at INTEGER NOT NULL,
  owner_id BLOB NOT NULL,
  primary_asset_id BLOB NOT NULL,
  mark INTEGER NOT NULL
) STRICT, WITHOUT ROWID;
CREATE INDEX stack_primary_asset ON stack (primary_asset_id);

CREATE TABLE memory (
  id BLOB NOT NULL PRIMARY KEY,
  created_at INTEGER NOT NULL,
  deleted_at INTEGER,
  owner_id BLOB NOT NULL,
  type TEXT NOT NULL,
  data TEXT NOT NULL,
  is_saved INTEGER NOT NULL,
  memory_at INTEGER NOT NULL,
  seen_at INTEGER,
  show_at INTEGER,
  hide_at INTEGER,
  mark INTEGER NOT NULL
) STRICT, WITHOUT ROWID;

CREATE TABLE memory_asset (
  memory_id BLOB NOT NULL,
  asset_id BLOB NOT NULL,
  mark INTEGER NOT NULL,
  PRIMARY KEY (memory_id, asset_id)
) STRICT, WITHOUT ROWID;
CREATE INDEX memory_asset_asset ON memory_asset (asset_id);

-- Remote tables: albums

CREATE TABLE remote_album (
  id BLOB NOT NULL PRIMARY KEY,
  name TEXT NOT NULL,
  description TEXT NOT NULL,
  created_at INTEGER NOT NULL,
  updated_at INTEGER NOT NULL,
  thumbnail_asset_id BLOB,
  is_activity_enabled INTEGER NOT NULL,
  asset_order TEXT NOT NULL,
  mark INTEGER NOT NULL
) STRICT, WITHOUT ROWID;

CREATE TABLE remote_album_asset (
  album_id BLOB NOT NULL,
  asset_id BLOB NOT NULL,
  mark INTEGER NOT NULL,
  PRIMARY KEY (album_id, asset_id)
) STRICT, WITHOUT ROWID;
CREATE INDEX remote_album_asset_asset ON remote_album_asset (asset_id);

CREATE TABLE remote_album_user (
  album_id BLOB NOT NULL,
  user_id BLOB NOT NULL,
  role TEXT NOT NULL,
  mark INTEGER NOT NULL,
  PRIMARY KEY (album_id, user_id)
) STRICT, WITHOUT ROWID;

-- Remote tables: Gallery's spaces and libraries

CREATE TABLE library (
  id BLOB NOT NULL PRIMARY KEY,
  name TEXT NOT NULL,
  owner_id BLOB NOT NULL,
  created_at INTEGER NOT NULL,
  updated_at INTEGER NOT NULL,
  mark INTEGER NOT NULL
) STRICT, WITHOUT ROWID;

CREATE TABLE shared_space (
  id BLOB NOT NULL PRIMARY KEY,
  name TEXT NOT NULL,
  description TEXT,
  color TEXT,
  created_by_id BLOB NOT NULL,
  thumbnail_asset_id BLOB,
  thumbnail_crop_y INTEGER,
  face_recognition_enabled INTEGER NOT NULL,
  pets_enabled INTEGER NOT NULL,
  last_activity_at INTEGER,
  created_at INTEGER NOT NULL,
  updated_at INTEGER NOT NULL,
  mark INTEGER NOT NULL
) STRICT, WITHOUT ROWID;

CREATE TABLE shared_space_member (
  space_id BLOB NOT NULL,
  user_id BLOB NOT NULL,
  role TEXT NOT NULL,
  joined_at INTEGER NOT NULL,
  show_in_timeline INTEGER NOT NULL,
  mark INTEGER NOT NULL,
  PRIMARY KEY (space_id, user_id)
) STRICT, WITHOUT ROWID;
CREATE INDEX shared_space_member_user ON shared_space_member (user_id, show_in_timeline);

CREATE TABLE shared_space_asset (
  space_id BLOB NOT NULL,
  asset_id BLOB NOT NULL,
  mark INTEGER NOT NULL,
  PRIMARY KEY (space_id, asset_id)
) STRICT, WITHOUT ROWID;
CREATE INDEX shared_space_asset_asset ON shared_space_asset (asset_id);

CREATE TABLE shared_space_library (
  space_id BLOB NOT NULL,
  library_id BLOB NOT NULL,
  added_by_id BLOB,
  created_at INTEGER NOT NULL,
  mark INTEGER NOT NULL,
  PRIMARY KEY (space_id, library_id)
) STRICT, WITHOUT ROWID;
CREATE INDEX shared_space_library_library ON shared_space_library (library_id);

CREATE TABLE shared_space_album (
  id BLOB NOT NULL PRIMARY KEY,
  name TEXT NOT NULL,
  description TEXT,
  thumbnail_asset_id BLOB,
  created_at INTEGER NOT NULL,
  updated_at INTEGER NOT NULL,
  is_activity_enabled INTEGER NOT NULL,
  asset_order TEXT NOT NULL,
  mark INTEGER NOT NULL
) STRICT, WITHOUT ROWID;

CREATE TABLE shared_space_album_asset (
  album_id BLOB NOT NULL,
  asset_id BLOB NOT NULL,
  mark INTEGER NOT NULL,
  PRIMARY KEY (album_id, asset_id)
) STRICT, WITHOUT ROWID;
CREATE INDEX shared_space_album_asset_asset ON shared_space_album_asset (asset_id);

CREATE TABLE shared_space_album_link (
  space_id BLOB NOT NULL,
  album_id BLOB NOT NULL,
  show_in_timeline INTEGER NOT NULL,
  folder_id BLOB,
  added_by_id BLOB,
  created_at INTEGER NOT NULL,
  updated_at INTEGER NOT NULL,
  mark INTEGER NOT NULL,
  PRIMARY KEY (space_id, album_id)
) STRICT, WITHOUT ROWID;
CREATE INDEX shared_space_album_link_album ON shared_space_album_link (album_id);

CREATE TABLE shared_space_album_folder (
  id BLOB NOT NULL PRIMARY KEY,
  space_id BLOB NOT NULL,
  parent_id BLOB,
  name TEXT NOT NULL,
  created_at INTEGER NOT NULL,
  updated_at INTEGER NOT NULL,
  mark INTEGER NOT NULL
) STRICT, WITHOUT ROWID;
CREATE INDEX shared_space_album_folder_space ON shared_space_album_folder (space_id);

CREATE TABLE shared_space_album_hidden (
  space_id BLOB NOT NULL,
  album_id BLOB NOT NULL,
  user_id BLOB NOT NULL,
  mark INTEGER NOT NULL,
  PRIMARY KEY (space_id, album_id, user_id)
) STRICT, WITHOUT ROWID;

-- Device tables: what is on this phone. They survive resets, sign-out and account changes; only choices and links
-- belong to an account.

CREATE TABLE device_volume (
  volume TEXT NOT NULL PRIMARY KEY,
  store_version TEXT NOT NULL,
  generation INTEGER NOT NULL
) STRICT, WITHOUT ROWID;

CREATE TABLE device_album (
  album_key INTEGER PRIMARY KEY,
  volume TEXT NOT NULL,
  bucket_id TEXT NOT NULL,
  name TEXT NOT NULL,
  is_camera INTEGER NOT NULL CHECK (is_camera IN (0, 1)),
  updated_at INTEGER NOT NULL,
  UNIQUE (volume, bucket_id)
) STRICT;

-- By volume and bucket, not by album_key: a choice outlives an album that is empty or on a removed card for a while.
CREATE TABLE device_album_choice (
  account INTEGER NOT NULL REFERENCES account (id) ON DELETE CASCADE,
  volume TEXT NOT NULL,
  bucket_id TEXT NOT NULL,
  selection TEXT NOT NULL CHECK (selection IN ('selected', 'none', 'excluded')),
  PRIMARY KEY (account, volume, bucket_id)
) STRICT, WITHOUT ROWID;

-- The server album a device album is copied into. Survives a reset; unusable until a complete sync. `seen`: a complete sync
-- has had the album, so one that lacks it proves it gone (one made during the stream is merely not in it yet).
CREATE TABLE device_album_link (
  account INTEGER NOT NULL REFERENCES account (id) ON DELETE CASCADE,
  volume TEXT NOT NULL,
  bucket_id TEXT NOT NULL,
  remote_album_id BLOB NOT NULL,
  seen INTEGER NOT NULL CHECK (seen IN (0, 1)),
  PRIMARY KEY (account, volume, bucket_id)
) STRICT, WITHOUT ROWID;
CREATE INDEX device_album_link_album ON device_album_link (remote_album_id);

CREATE TABLE device_asset (
  row_key INTEGER PRIMARY KEY,
  volume TEXT NOT NULL,
  store_version TEXT NOT NULL,
  media_id INTEGER NOT NULL,
  -- A MediaStore row is in exactly one bucket. No cascade: sweeping an album never deletes photos.
  album_key INTEGER NOT NULL REFERENCES device_album (album_key),
  name TEXT NOT NULL,
  -- Lower case, with the dot, of the name it uploads with ('' for none).
  extension TEXT NOT NULL,
  type TEXT NOT NULL,
  playback_style TEXT NOT NULL,
  -- The file version: a hash belongs to this size and time. generation only says "look again".
  size INTEGER NOT NULL,
  modified_at INTEGER NOT NULL,
  generation INTEGER NOT NULL,
  created_at INTEGER NOT NULL,
  width INTEGER,
  height INTEGER,
  duration_ms INTEGER,
  orientation INTEGER NOT NULL,
  is_favorite INTEGER NOT NULL,
  -- pending: to hash. hashed. recheck: hashed, but the store moved; hash again when idle. unreadable: gave up.
  state TEXT NOT NULL CHECK (state IN ('pending', 'hashed', 'recheck', 'unreadable')),
  checksum BLOB,
  -- Of the version before the current one, which the server may hold.
  previous_checksum BLOB,
  -- Derived: the local day in the current zone, the average color once known.
  group_day INTEGER NOT NULL,
  color INTEGER NOT NULL,
  tile INTEGER NOT NULL GENERATED ALWAYS AS (
    (group_day << 32) | ((color & 0xffffff) << 8) | ((color <> 0) << 7) | 64 | (type = 'video')
      | ((playback_style = 'livePhoto') << 1) | (is_favorite << 2)
  ) VIRTUAL,
  UNIQUE (volume, store_version, media_id),
  CHECK ((checksum IS NOT NULL) = (state IN ('hashed', 'recheck')))
) STRICT;
CREATE INDEX device_asset_timeline ON device_asset (
  group_day DESC, created_at DESC, row_key DESC, album_key, checksum, tile
);
CREATE INDEX device_asset_checksum ON device_asset (checksum, row_key, album_key) WHERE checksum IS NOT NULL;
-- Newest first, the order photos are uploaded in.
CREATE INDEX device_asset_backup ON device_asset (created_at DESC, row_key DESC, album_key, checksum, state, extension);
CREATE INDEX device_asset_album ON device_asset (album_key);
-- The hash queue, newest first.
CREATE INDEX device_asset_state ON device_asset (state, created_at DESC);

-- The zone device days were computed in.
CREATE TABLE device_state (
  id INTEGER PRIMARY KEY CHECK (id = 1),
  zone TEXT
) STRICT;
INSERT INTO device_state VALUES (1, NULL);
