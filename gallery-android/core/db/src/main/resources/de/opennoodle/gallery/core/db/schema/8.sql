-- Assets of the user's own that the server deleted for good (AssetDeleteV1, or this app's own delete), when a file of this phone had
-- their bytes then: what the server had and has no more, for the offer to delete them from the phone too (owner, 2026-12-06). Not a
-- synced table: a reset keeps it, as the server sends no delete for what it no longer has. It goes with the remote tables of an account.
CREATE TABLE remote_asset_gone (
  owner_id BLOB NOT NULL,
  checksum BLOB NOT NULL,
  asset_id BLOB NOT NULL,
  PRIMARY KEY (owner_id, checksum)
) STRICT, WITHOUT ROWID;
-- The user's trash, for the same offer: read with every backup status without going through every asset.
CREATE INDEX remote_asset_trashed ON remote_asset (owner_id, checksum) WHERE deleted_at IS NOT NULL;
