-- A photo's height over its width, times 4096 and held between a quarter and four times that, 0 where either side is not known:
-- the nearest level of the timeline shows each photo whole, at its own shape. Both tables keep width and height already turned
-- by the photo's orientation (the server's asset, MediaRows on the device). Generated, so nothing writes it, rows already here
-- included, and in the timelines' indexes, so the timeline still reads nothing but those.
ALTER TABLE remote_asset ADD COLUMN shape INTEGER NOT NULL GENERATED ALWAYS AS (
  CASE WHEN width > 0 AND height > 0 THEN min(16384, max(1024, height * 4096 / width)) ELSE 0 END
) VIRTUAL;
ALTER TABLE device_asset ADD COLUMN shape INTEGER NOT NULL GENERATED ALWAYS AS (
  CASE WHEN width > 0 AND height > 0 THEN min(16384, max(1024, height * 4096 / width)) ELSE 0 END
) VIRTUAL;
DROP INDEX remote_asset_timeline;
CREATE INDEX remote_asset_timeline ON remote_asset (
  group_day DESC, created_at DESC, row_key DESC, id, owner_id, library_id, stack_id, tile, shape
) WHERE deleted_at IS NULL AND visibility = 'timeline';
DROP INDEX device_asset_timeline;
CREATE INDEX device_asset_timeline ON device_asset (
  group_day DESC, created_at DESC, row_key DESC, album_key, checksum, tile, shape
);
