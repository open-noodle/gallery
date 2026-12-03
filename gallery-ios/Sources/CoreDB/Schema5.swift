let schema5 = """
  -- Assets of the user's that the server deleted for good (AssetDeleteV1, or this app's own delete), when a photo of this device
  -- had their bytes then: what the server had and has no more, for the offer to delete them from the device too. Not synced
  -- tables: a reset keeps them, as the server sends no delete for what it no longer has; they go with the account's data.
  CREATE TABLE remote_asset_gone (
    owner_id BLOB NOT NULL,
    checksum BLOB NOT NULL,
    asset_id BLOB NOT NULL,
    PRIMARY KEY (owner_id, checksum)
  ) STRICT, WITHOUT ROWID;
  -- The user's trash, for the same offer: read at every backup status without scanning every asset.
  CREATE INDEX remote_asset_trashed ON remote_asset (owner_id, checksum) WHERE deleted_at IS NOT NULL;
  """
