-- Slice 30: the locked folder, and what must not be kept of its photos. Few rows of many.
CREATE INDEX remote_asset_locked ON remote_asset (row_key) WHERE visibility = 'locked';
