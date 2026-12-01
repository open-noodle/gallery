/// A copy of every version that has shipped, as `Sql.schema` prints it. A version is frozen with the first build that testers get.
let frozenSchemas: [Int: String] = [
  1: """
    index asset_edit_asset: CREATE INDEX asset_edit_asset ON asset_edit (asset_id)
    index asset_face_asset: CREATE INDEX asset_face_asset ON asset_face (asset_id)
    index asset_face_person: CREATE INDEX asset_face_person ON asset_face (person_id, asset_id) WHERE is_visible = 1 AND deleted_at IS NULL
    index asset_ocr_asset: CREATE INDEX asset_ocr_asset ON asset_ocr (asset_id)
    index device_album_asset_row: CREATE INDEX device_album_asset_row ON device_album_asset (row_key)
    index device_album_link_album: CREATE INDEX device_album_link_album ON device_album_link (remote_album_id)
    index device_asset_backup: CREATE INDEX device_asset_backup ON device_asset ( created_at DESC, row_key DESC, is_shared, available, checksum, state, extension, playback_style, in_cloud, paired_checksum, inherited )
    index device_asset_checksum: CREATE INDEX device_asset_checksum ON device_asset (checksum, row_key, is_shared) WHERE checksum IS NOT NULL
    index device_asset_cloud_id: CREATE INDEX device_asset_cloud_id ON device_asset (cloud_id) WHERE cloud_id IS NOT NULL
    index device_asset_inherited: CREATE INDEX device_asset_inherited ON device_asset (created_at DESC) WHERE inherited = 1
    index device_asset_state: CREATE INDEX device_asset_state ON device_asset (state, created_at DESC)
    index device_asset_timeline: CREATE INDEX device_asset_timeline ON device_asset (group_day DESC, created_at DESC, row_key DESC, is_shared, tile)
    index memory_asset_asset: CREATE INDEX memory_asset_asset ON memory_asset (asset_id)
    index partner_shared_with: CREATE INDEX partner_shared_with ON partner (shared_with_id)
    index person_owner: CREATE INDEX person_owner ON person (owner_id)
    index remote_album_asset_asset: CREATE INDEX remote_album_asset_asset ON remote_album_asset (asset_id)
    index remote_asset_checksum: CREATE INDEX remote_asset_checksum ON remote_asset (checksum, owner_id, deleted_at, mark)
    index remote_asset_cloud_id_cloud: CREATE INDEX remote_asset_cloud_id_cloud ON remote_asset_cloud_id (cloud_id) WHERE cloud_id IS NOT NULL
    index remote_asset_library: CREATE INDEX remote_asset_library ON remote_asset (library_id) WHERE library_id IS NOT NULL
    index remote_asset_live_photo: CREATE INDEX remote_asset_live_photo ON remote_asset (live_photo_video_id) WHERE live_photo_video_id IS NOT NULL
    index remote_asset_owner_checksum: CREATE UNIQUE INDEX remote_asset_owner_checksum ON remote_asset (owner_id, checksum) WHERE library_id IS NULL
    index remote_asset_owner_library_checksum: CREATE UNIQUE INDEX remote_asset_owner_library_checksum ON remote_asset (owner_id, library_id, checksum) WHERE library_id IS NOT NULL
    index remote_asset_stack: CREATE INDEX remote_asset_stack ON remote_asset (stack_id) WHERE stack_id IS NOT NULL
    index remote_asset_timeline: CREATE INDEX remote_asset_timeline ON remote_asset ( group_day DESC, created_at DESC, row_key DESC, id, owner_id, library_id, stack_id, tile ) WHERE deleted_at IS NULL AND visibility = 'timeline'
    index remote_exif_city: CREATE INDEX remote_exif_city ON remote_exif (city) WHERE city IS NOT NULL
    index remote_exif_place: CREATE INDEX remote_exif_place ON remote_exif (latitude, longitude) WHERE latitude IS NOT NULL
    index shared_space_album_asset_asset: CREATE INDEX shared_space_album_asset_asset ON shared_space_album_asset (asset_id)
    index shared_space_album_folder_space: CREATE INDEX shared_space_album_folder_space ON shared_space_album_folder (space_id)
    index shared_space_album_link_album: CREATE INDEX shared_space_album_link_album ON shared_space_album_link (album_id)
    index shared_space_asset_asset: CREATE INDEX shared_space_asset_asset ON shared_space_asset (asset_id)
    index shared_space_library_library: CREATE INDEX shared_space_library_library ON shared_space_library (library_id)
    index shared_space_member_user: CREATE INDEX shared_space_member_user ON shared_space_member (user_id, show_in_timeline)
    index sqlite_autoindex_account_1:
    index sqlite_autoindex_asset_ocr_1:
    index sqlite_autoindex_device_album_1:
    index sqlite_autoindex_device_asset_1:
    index sqlite_autoindex_remote_asset_1:
    index sqlite_autoindex_remote_exif_1:
    index stack_primary_asset: CREATE INDEX stack_primary_asset ON stack (primary_asset_id)
    table account: CREATE TABLE account ( id INTEGER PRIMARY KEY, user_id BLOB NOT NULL, local TEXT NOT NULL, UNIQUE (user_id, local) ) STRICT
    table asset_edit: CREATE TABLE asset_edit ( id BLOB NOT NULL PRIMARY KEY, asset_id BLOB NOT NULL, action TEXT NOT NULL, parameters TEXT NOT NULL, sequence INTEGER NOT NULL, mark INTEGER NOT NULL ) STRICT, WITHOUT ROWID
    table asset_face: CREATE TABLE asset_face ( id BLOB NOT NULL PRIMARY KEY, asset_id BLOB NOT NULL, person_id BLOB, image_width INTEGER NOT NULL, image_height INTEGER NOT NULL, bounding_box_x1 INTEGER NOT NULL, bounding_box_y1 INTEGER NOT NULL, bounding_box_x2 INTEGER NOT NULL, bounding_box_y2 INTEGER NOT NULL, source_type TEXT NOT NULL, is_visible INTEGER NOT NULL, deleted_at INTEGER, mark INTEGER NOT NULL ) STRICT, WITHOUT ROWID
    table asset_ocr: CREATE TABLE asset_ocr ( id BLOB NOT NULL PRIMARY KEY, asset_id BLOB NOT NULL, x1 REAL NOT NULL, y1 REAL NOT NULL, x2 REAL NOT NULL, y2 REAL NOT NULL, x3 REAL NOT NULL, y3 REAL NOT NULL, x4 REAL NOT NULL, y4 REAL NOT NULL, box_score REAL NOT NULL, text_score REAL NOT NULL, recognized_text TEXT NOT NULL, is_visible INTEGER NOT NULL, mark INTEGER NOT NULL ) STRICT
    table auth_user: CREATE TABLE auth_user ( id BLOB NOT NULL PRIMARY KEY, name TEXT NOT NULL, email TEXT NOT NULL, is_admin INTEGER NOT NULL, has_profile_image INTEGER NOT NULL, profile_changed_at INTEGER NOT NULL, avatar_color TEXT NOT NULL, quota_size_in_bytes INTEGER NOT NULL, quota_usage_in_bytes INTEGER NOT NULL, pin_code TEXT, mark INTEGER NOT NULL ) STRICT, WITHOUT ROWID
    table device_album: CREATE TABLE device_album ( album_key INTEGER PRIMARY KEY, id TEXT NOT NULL UNIQUE, name TEXT NOT NULL, kind TEXT NOT NULL CHECK (kind IN ('library', 'user', 'smart', 'shared')), updated_at INTEGER ) STRICT
    table device_album_asset: CREATE TABLE device_album_asset ( album_key INTEGER NOT NULL REFERENCES device_album (album_key) ON DELETE CASCADE, row_key INTEGER NOT NULL REFERENCES device_asset (row_key) ON DELETE CASCADE ON UPDATE CASCADE, PRIMARY KEY (album_key, row_key) ) STRICT, WITHOUT ROWID
    table device_album_choice: CREATE TABLE device_album_choice ( account INTEGER NOT NULL REFERENCES account (id) ON DELETE CASCADE, album_id TEXT NOT NULL, selection TEXT NOT NULL CHECK (selection IN ('selected', 'none', 'excluded')), PRIMARY KEY (account, album_id) ) STRICT, WITHOUT ROWID
    table device_album_link: CREATE TABLE device_album_link ( account INTEGER NOT NULL REFERENCES account (id) ON DELETE CASCADE, album_id TEXT NOT NULL, remote_album_id BLOB NOT NULL, seen INTEGER NOT NULL CHECK (seen IN (0, 1)), PRIMARY KEY (account, album_id) ) STRICT, WITHOUT ROWID
    table device_asset: CREATE TABLE device_asset ( row_key INTEGER PRIMARY KEY, id TEXT NOT NULL UNIQUE, name TEXT NOT NULL, extension TEXT NOT NULL, type TEXT NOT NULL, playback_style TEXT NOT NULL, is_shared INTEGER NOT NULL CHECK (is_shared IN (0, 1)), adjusted_at INTEGER, created_at INTEGER NOT NULL, width INTEGER, height INTEGER, resource_name TEXT NOT NULL, modified_at INTEGER, duration_ms INTEGER, is_favorite INTEGER NOT NULL, latitude REAL, longitude REAL, other_parts INTEGER NOT NULL, cloud_id TEXT, available INTEGER NOT NULL DEFAULT 1 CHECK (available IN (0, 1)), in_cloud INTEGER NOT NULL DEFAULT 0 CHECK (in_cloud IN (0, 1)), state TEXT NOT NULL CHECK (state IN ('pending', 'hashed', 'unreadable')), checksum BLOB, paired_checksum BLOB, inherited INTEGER NOT NULL DEFAULT 0 CHECK (inherited IN (0, 1)), previous_checksum BLOB, group_day INTEGER NOT NULL, color INTEGER NOT NULL, tile INTEGER NOT NULL GENERATED ALWAYS AS ( (group_day << 40) | ((color & 0xffffff) << 16) | ((color <> 0) << 15) | 64 | (type = 'video') | ((playback_style = 'livePhoto') << 1) | (is_favorite << 2) | ((playback_style = 'imageAnimated') << 7) ) VIRTUAL, CHECK ((checksum IS NOT NULL) = (state = 'hashed')), CHECK (paired_checksum IS NULL OR (checksum IS NOT NULL AND inherited = 0)), CHECK (inherited = 0 OR checksum IS NOT NULL) ) STRICT
    table device_hash_failure: CREATE TABLE device_hash_failure ( row_key INTEGER PRIMARY KEY REFERENCES device_asset (row_key) ON DELETE CASCADE ON UPDATE CASCADE, reason TEXT NOT NULL, attempts INTEGER NOT NULL, retry_at INTEGER NOT NULL ) STRICT
    table device_state: CREATE TABLE device_state ( id INTEGER PRIMARY KEY CHECK (id = 1), zone TEXT, change_token BLOB ) STRICT
    table library: CREATE TABLE library ( id BLOB NOT NULL PRIMARY KEY, name TEXT NOT NULL, owner_id BLOB NOT NULL, created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL, mark INTEGER NOT NULL ) STRICT, WITHOUT ROWID
    table memory: CREATE TABLE memory ( id BLOB NOT NULL PRIMARY KEY, created_at INTEGER NOT NULL, deleted_at INTEGER, owner_id BLOB NOT NULL, type TEXT NOT NULL, data TEXT NOT NULL, is_saved INTEGER NOT NULL, memory_at INTEGER NOT NULL, seen_at INTEGER, show_at INTEGER, hide_at INTEGER, mark INTEGER NOT NULL ) STRICT, WITHOUT ROWID
    table memory_asset: CREATE TABLE memory_asset ( memory_id BLOB NOT NULL, asset_id BLOB NOT NULL, mark INTEGER NOT NULL, PRIMARY KEY (memory_id, asset_id) ) STRICT, WITHOUT ROWID
    table partner: CREATE TABLE partner ( shared_by_id BLOB NOT NULL, shared_with_id BLOB NOT NULL, in_timeline INTEGER NOT NULL, mark INTEGER NOT NULL, PRIMARY KEY (shared_by_id, shared_with_id) ) STRICT, WITHOUT ROWID
    table person: CREATE TABLE person ( id BLOB NOT NULL PRIMARY KEY, created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL, owner_id BLOB NOT NULL, name TEXT NOT NULL, face_asset_id BLOB, is_favorite INTEGER NOT NULL, is_hidden INTEGER NOT NULL, color TEXT, birth_date INTEGER, mark INTEGER NOT NULL ) STRICT, WITHOUT ROWID
    table remote_album: CREATE TABLE remote_album ( id BLOB NOT NULL PRIMARY KEY, name TEXT NOT NULL, description TEXT NOT NULL, created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL, thumbnail_asset_id BLOB, is_activity_enabled INTEGER NOT NULL, asset_order TEXT NOT NULL, mark INTEGER NOT NULL ) STRICT, WITHOUT ROWID
    table remote_album_asset: CREATE TABLE remote_album_asset ( album_id BLOB NOT NULL, asset_id BLOB NOT NULL, mark INTEGER NOT NULL, PRIMARY KEY (album_id, asset_id) ) STRICT, WITHOUT ROWID
    table remote_album_user: CREATE TABLE remote_album_user ( album_id BLOB NOT NULL, user_id BLOB NOT NULL, role TEXT NOT NULL, mark INTEGER NOT NULL, PRIMARY KEY (album_id, user_id) ) STRICT, WITHOUT ROWID
    table remote_asset: CREATE TABLE remote_asset ( row_key INTEGER PRIMARY KEY, id BLOB NOT NULL UNIQUE, owner_id BLOB NOT NULL, checksum BLOB NOT NULL, name TEXT NOT NULL, type TEXT NOT NULL, visibility TEXT NOT NULL, created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL, uploaded_at INTEGER, local_date_time INTEGER, deleted_at INTEGER, width INTEGER, height INTEGER, duration_ms INTEGER, is_favorite INTEGER NOT NULL, is_edited INTEGER NOT NULL, live_photo_video_id BLOB, stack_id BLOB, library_id BLOB, thumb_hash BLOB, group_day INTEGER NOT NULL, color INTEGER NOT NULL, tile INTEGER NOT NULL GENERATED ALWAYS AS ( (group_day << 40) | ((color & 0xffffff) << 16) | ((color <> 0) << 15) | 32 | (type = 'video') | ((live_photo_video_id IS NOT NULL) << 1) | (is_favorite << 2) | (is_edited << 3) | ((stack_id IS NOT NULL) << 4) | ((type = 'image' AND live_photo_video_id IS NULL AND coalesce(duration_ms, 0) > 0) << 7) ) VIRTUAL, mark INTEGER NOT NULL ) STRICT
    table remote_asset_cloud_id: CREATE TABLE remote_asset_cloud_id ( asset_id BLOB NOT NULL PRIMARY KEY, cloud_id TEXT, created_at INTEGER, adjustment_time INTEGER, latitude REAL, longitude REAL, mark INTEGER NOT NULL ) STRICT, WITHOUT ROWID
    table remote_exif: CREATE TABLE remote_exif ( asset_id BLOB NOT NULL PRIMARY KEY, city TEXT, state TEXT, country TEXT, date_time_original INTEGER, description TEXT, height INTEGER, width INTEGER, exposure_time TEXT, f_number REAL, file_size INTEGER, focal_length REAL, latitude REAL, longitude REAL, iso INTEGER, make TEXT, model TEXT, lens TEXT, orientation TEXT, time_zone TEXT, rating INTEGER, projection_type TEXT, mark INTEGER NOT NULL ) STRICT
    table row_sequence: CREATE TABLE row_sequence ( id INTEGER PRIMARY KEY CHECK (id = 1), next INTEGER NOT NULL ) STRICT
    table server_cache: CREATE TABLE server_cache ( account INTEGER NOT NULL REFERENCES account (id) ON DELETE CASCADE, key TEXT NOT NULL, value TEXT NOT NULL, fetched_at INTEGER NOT NULL, PRIMARY KEY (account, key) ) STRICT, WITHOUT ROWID
    table server_media_type: CREATE TABLE server_media_type ( account INTEGER NOT NULL REFERENCES account (id) ON DELETE CASCADE, extension TEXT NOT NULL, PRIMARY KEY (account, extension) ) STRICT, WITHOUT ROWID
    table shared_space: CREATE TABLE shared_space ( id BLOB NOT NULL PRIMARY KEY, name TEXT NOT NULL, description TEXT, color TEXT, created_by_id BLOB NOT NULL, thumbnail_asset_id BLOB, thumbnail_crop_y INTEGER, face_recognition_enabled INTEGER NOT NULL, pets_enabled INTEGER NOT NULL, last_activity_at INTEGER, created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL, mark INTEGER NOT NULL ) STRICT, WITHOUT ROWID
    table shared_space_album: CREATE TABLE shared_space_album ( id BLOB NOT NULL PRIMARY KEY, name TEXT NOT NULL, description TEXT, thumbnail_asset_id BLOB, created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL, is_activity_enabled INTEGER NOT NULL, asset_order TEXT NOT NULL, mark INTEGER NOT NULL ) STRICT, WITHOUT ROWID
    table shared_space_album_asset: CREATE TABLE shared_space_album_asset ( album_id BLOB NOT NULL, asset_id BLOB NOT NULL, mark INTEGER NOT NULL, PRIMARY KEY (album_id, asset_id) ) STRICT, WITHOUT ROWID
    table shared_space_album_folder: CREATE TABLE shared_space_album_folder ( id BLOB NOT NULL PRIMARY KEY, space_id BLOB NOT NULL, parent_id BLOB, name TEXT NOT NULL, created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL, mark INTEGER NOT NULL ) STRICT, WITHOUT ROWID
    table shared_space_album_hidden: CREATE TABLE shared_space_album_hidden ( space_id BLOB NOT NULL, album_id BLOB NOT NULL, user_id BLOB NOT NULL, mark INTEGER NOT NULL, PRIMARY KEY (space_id, album_id, user_id) ) STRICT, WITHOUT ROWID
    table shared_space_album_link: CREATE TABLE shared_space_album_link ( space_id BLOB NOT NULL, album_id BLOB NOT NULL, show_in_timeline INTEGER NOT NULL, folder_id BLOB, added_by_id BLOB, created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL, mark INTEGER NOT NULL, PRIMARY KEY (space_id, album_id) ) STRICT, WITHOUT ROWID
    table shared_space_asset: CREATE TABLE shared_space_asset ( space_id BLOB NOT NULL, asset_id BLOB NOT NULL, mark INTEGER NOT NULL, PRIMARY KEY (space_id, asset_id) ) STRICT, WITHOUT ROWID
    table shared_space_library: CREATE TABLE shared_space_library ( space_id BLOB NOT NULL, library_id BLOB NOT NULL, added_by_id BLOB, created_at INTEGER NOT NULL, mark INTEGER NOT NULL, PRIMARY KEY (space_id, library_id) ) STRICT, WITHOUT ROWID
    table shared_space_member: CREATE TABLE shared_space_member ( space_id BLOB NOT NULL, user_id BLOB NOT NULL, role TEXT NOT NULL, joined_at INTEGER NOT NULL, show_in_timeline INTEGER NOT NULL, mark INTEGER NOT NULL, PRIMARY KEY (space_id, user_id) ) STRICT, WITHOUT ROWID
    table stack: CREATE TABLE stack ( id BLOB NOT NULL PRIMARY KEY, created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL, owner_id BLOB NOT NULL, primary_asset_id BLOB NOT NULL, mark INTEGER NOT NULL ) STRICT, WITHOUT ROWID
    table sync_ack: CREATE TABLE sync_ack ( type TEXT NOT NULL PRIMARY KEY, ack TEXT NOT NULL, sent INTEGER NOT NULL CHECK (sent IN (0, 1)) ) STRICT, WITHOUT ROWID
    table sync_held: CREATE TABLE sync_held ( type TEXT NOT NULL PRIMARY KEY, decides_backup INTEGER NOT NULL CHECK (decides_backup IN (0, 1)) ) STRICT, WITHOUT ROWID
    table sync_state: CREATE TABLE sync_state ( id INTEGER PRIMARY KEY CHECK (id = 1), account INTEGER REFERENCES account (id), generation INTEGER, mark INTEGER NOT NULL, resetting INTEGER NOT NULL CHECK (resetting IN (0, 1)), completed_at INTEGER, completed_mark INTEGER ) STRICT
    table user: CREATE TABLE user ( id BLOB NOT NULL PRIMARY KEY, name TEXT NOT NULL, email TEXT NOT NULL, has_profile_image INTEGER NOT NULL, profile_changed_at INTEGER NOT NULL, avatar_color TEXT NOT NULL, mark INTEGER NOT NULL ) STRICT, WITHOUT ROWID
    table user_metadata: CREATE TABLE user_metadata ( user_id BLOB NOT NULL, key TEXT NOT NULL, value TEXT NOT NULL, mark INTEGER NOT NULL, PRIMARY KEY (user_id, key) ) STRICT, WITHOUT ROWID
    """,
]
