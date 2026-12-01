let schema1 = """
  -- The core database, version 1. Spec 3.6: ids are 16-byte blobs, times epoch milliseconds, enums text, JSON text. The remote
  -- half is Android's (slices 6a and 6b), so that both apps mean the same by the same name.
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
    -- When a stream last ended with SyncCompleteV1. Null, or a reset under way: what is missing may only not have arrived.
    completed_at INTEGER,
    -- The reset generation in which a stream last ended with SyncCompleteV1. `resetting` can outlast it: while something is held,
    -- what only that could have brought back stays stale.
    completed_mark INTEGER
  ) STRICT;
  INSERT INTO sync_state VALUES (1, NULL, NULL, 1, 0, NULL, NULL);

  -- What a stream brought that this version cannot read (4.4), as of the last whole stream. The server sends it again.
  CREATE TABLE sync_held (
    type TEXT NOT NULL PRIMARY KEY,
    -- It decides which of the viewer's own photos the server has.
    decides_backup INTEGER NOT NULL CHECK (decides_backup IN (0, 1))
  ) STRICT, WITHOUT ROWID;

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
    -- All a timeline reads of a row, in one integer: 24 bits day, 24 bits color, 1 bit whether there is one, 15 bits TileFlags.
    -- An image with a duration is animated, as in the Flutter app.
    tile INTEGER NOT NULL GENERATED ALWAYS AS (
      (group_day << 40) | ((color & 0xffffff) << 16) | ((color <> 0) << 15) | 32 | (type = 'video')
        | ((live_photo_video_id IS NOT NULL) << 1) | (is_favorite << 2) | (is_edited << 3) | ((stack_id IS NOT NULL) << 4)
        | ((type = 'image' AND live_photo_video_id IS NULL AND coalesce(duration_ms, 0) > 0) << 7)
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
  CREATE INDEX remote_asset_cloud_id_cloud ON remote_asset_cloud_id (cloud_id) WHERE cloud_id IS NOT NULL;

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

  -- Device tables: the photo library of this phone. They survive resets, sign-out and account changes; only choices and links
  -- belong to an account.

  CREATE TABLE device_album (
    album_key INTEGER PRIMARY KEY,
    -- The collection's local identifier.
    id TEXT NOT NULL UNIQUE,
    name TEXT NOT NULL,
    -- library: Recents, which holds every photo that is not shared; its photos are not listed one by one. shared: an iCloud
    -- shared album.
    kind TEXT NOT NULL CHECK (kind IN ('library', 'user', 'smart', 'shared')),
    updated_at INTEGER
  ) STRICT;

  -- By identifier, not by album_key: a choice outlives an album that cannot be seen for a while.
  CREATE TABLE device_album_choice (
    account INTEGER NOT NULL REFERENCES account (id) ON DELETE CASCADE,
    album_id TEXT NOT NULL,
    selection TEXT NOT NULL CHECK (selection IN ('selected', 'none', 'excluded')),
    PRIMARY KEY (account, album_id)
  ) STRICT, WITHOUT ROWID;

  -- The server album a device album is copied into. Survives a reset; unusable until a complete sync. `seen`: a complete sync
  -- has had the album, so one that lacks it proves it gone (one made during the stream is merely not in it yet).
  CREATE TABLE device_album_link (
    account INTEGER NOT NULL REFERENCES account (id) ON DELETE CASCADE,
    album_id TEXT NOT NULL,
    remote_album_id BLOB NOT NULL,
    seen INTEGER NOT NULL CHECK (seen IN (0, 1)),
    PRIMARY KEY (account, album_id)
  ) STRICT, WITHOUT ROWID;
  CREATE INDEX device_album_link_album ON device_album_link (remote_album_id);

  CREATE TABLE device_asset (
    row_key INTEGER PRIMARY KEY,
    -- The photo's local identifier. Another phone has another.
    id TEXT NOT NULL UNIQUE,
    -- The name it uploads with, and its extension in lower case with the dot ('' for none).
    name TEXT NOT NULL,
    extension TEXT NOT NULL,
    type TEXT NOT NULL,
    playback_style TEXT NOT NULL,
    -- In iCloud shared albums only. They show and are backed up only when such an album is selected.
    is_shared INTEGER NOT NULL CHECK (is_shared IN (0, 1)),
    -- The version a hash belongs to: adjusted_at, created_at, width, height, resource_name (the current resource's).
    adjusted_at INTEGER,
    created_at INTEGER NOT NULL,
    width INTEGER,
    height INTEGER,
    resource_name TEXT NOT NULL,
    -- Moves on favorites too: only says "look again".
    modified_at INTEGER,
    duration_ms INTEGER,
    is_favorite INTEGER NOT NULL,
    latitude REAL,
    longitude REAL,
    -- Parts that are never uploaded. 1: the unedited original behind an edit. 2: the RAW beside a JPEG.
    other_parts INTEGER NOT NULL,
    cloud_id TEXT,
    -- 0: the library lists it or may list it again, but it cannot be read now. The row stays, with its checksum and its place.
    available INTEGER NOT NULL DEFAULT 1 CHECK (available IN (0, 1)),
    -- The bytes are only in iCloud, as last seen.
    in_cloud INTEGER NOT NULL DEFAULT 0 CHECK (in_cloud IN (0, 1)),
    -- pending: to hash. hashed. unreadable: gave up.
    state TEXT NOT NULL CHECK (state IN ('pending', 'hashed', 'unreadable')),
    checksum BLOB,
    -- Of the video of a Live Photo. Unknown while the checksum is inherited.
    paired_checksum BLOB,
    -- The checksum came from the server by iCloud id and no byte was read. Enough to show as backed up, never to free the copy.
    inherited INTEGER NOT NULL DEFAULT 0 CHECK (inherited IN (0, 1)),
    -- Of the version before the current one, which the server may hold.
    previous_checksum BLOB,
    -- Derived: the local day in the current zone, the average color once known.
    group_day INTEGER NOT NULL,
    color INTEGER NOT NULL,
    tile INTEGER NOT NULL GENERATED ALWAYS AS (
      (group_day << 40) | ((color & 0xffffff) << 16) | ((color <> 0) << 15) | 64 | (type = 'video')
        | ((playback_style = 'livePhoto') << 1) | (is_favorite << 2) | ((playback_style = 'imageAnimated') << 7)
    ) VIRTUAL,
    CHECK ((checksum IS NOT NULL) = (state = 'hashed')),
    CHECK (paired_checksum IS NULL OR (checksum IS NOT NULL AND inherited = 0)),
    CHECK (inherited = 0 OR checksum IS NOT NULL)
  ) STRICT;
  CREATE INDEX device_asset_timeline ON device_asset (group_day DESC, created_at DESC, row_key DESC, is_shared, tile);
  CREATE INDEX device_asset_checksum ON device_asset (checksum, row_key, is_shared) WHERE checksum IS NOT NULL;
  -- Newest first, the order photos are uploaded in.
  CREATE INDEX device_asset_backup ON device_asset (
    created_at DESC, row_key DESC, is_shared, available, checksum, state, extension, playback_style, in_cloud, paired_checksum,
    inherited
  );
  -- The hash queue, newest first, and what is hashed again when it costs nothing.
  CREATE INDEX device_asset_state ON device_asset (state, created_at DESC);
  CREATE INDEX device_asset_inherited ON device_asset (created_at DESC) WHERE inherited = 1;
  CREATE INDEX device_asset_cloud_id ON device_asset (cloud_id) WHERE cloud_id IS NOT NULL;

  -- A photo is in several albums, or in none.
  CREATE TABLE device_album_asset (
    album_key INTEGER NOT NULL REFERENCES device_album (album_key) ON DELETE CASCADE,
    row_key INTEGER NOT NULL REFERENCES device_asset (row_key) ON DELETE CASCADE ON UPDATE CASCADE,
    PRIMARY KEY (album_key, row_key)
  ) STRICT, WITHOUT ROWID;
  CREATE INDEX device_album_asset_row ON device_album_asset (row_key);

  -- The last failure to hash the current version of a photo. Apart from device_asset, where a write rebuilds the timeline.
  CREATE TABLE device_hash_failure (
    row_key INTEGER PRIMARY KEY REFERENCES device_asset (row_key) ON DELETE CASCADE ON UPDATE CASCADE,
    reason TEXT NOT NULL,
    attempts INTEGER NOT NULL,
    retry_at INTEGER NOT NULL
  ) STRICT;

  CREATE TABLE device_state (
    id INTEGER PRIMARY KEY CHECK (id = 1),
    -- The zone device days were computed in.
    zone TEXT,
    -- The photo library's change token up to which everything is indexed. None under limited access.
    change_token BLOB
  ) STRICT;
  INSERT INTO device_state VALUES (1, NULL, NULL);
  """
