-- Files this app moved to the phone's trash because a photo of the user's own with their bytes went to the server's trash (slice 33,
-- device trash mirroring, opt-in). Brought back when such a photo is out of the server's trash again; forgotten once back, or once the
-- phone's trash no longer has them. Not a synced table: a reset keeps it. owner_id: whose server trash moved it.
CREATE TABLE device_trash_mirror (
  volume TEXT NOT NULL,
  store_version TEXT NOT NULL,
  media_id INTEGER NOT NULL,
  owner_id BLOB NOT NULL,
  checksum BLOB NOT NULL,
  type TEXT NOT NULL,
  PRIMARY KEY (volume, store_version, media_id)
) STRICT, WITHOUT ROWID;
CREATE INDEX device_trash_mirror_owner ON device_trash_mirror (owner_id, checksum);
