let schema6 = """
  -- A photo's height over its width, times 4096 and held between a quarter and four times that, 0 where either side is not
  -- known: the nearest level of the timeline shows each photo whole, at its own shape. Generated, so nothing writes it,
  -- and in the timelines' covering indexes, so they still read nothing but those.
  ALTER TABLE remote_asset ADD COLUMN shape INTEGER NOT NULL GENERATED ALWAYS AS (
    CASE WHEN width > 0 AND height > 0 THEN min(16384, max(1024, height * 4096 / width)) ELSE 0 END
  ) VIRTUAL;
  ALTER TABLE device_asset ADD COLUMN shape INTEGER NOT NULL GENERATED ALWAYS AS (
    CASE WHEN width > 0 AND height > 0 THEN min(16384, max(1024, height * 4096 / width)) ELSE 0 END
  ) VIRTUAL;
  DROP INDEX remote_asset_timeline;
  -- Covering: the timeline reads nothing but this index.
  CREATE INDEX remote_asset_timeline ON remote_asset (
    group_day DESC, created_at DESC, row_key DESC, id, owner_id, library_id, stack_id, tile, shape
  ) WHERE deleted_at IS NULL AND visibility = 'timeline';
  DROP INDEX device_asset_timeline;
  CREATE INDEX device_asset_timeline ON device_asset (group_day DESC, created_at DESC, row_key DESC, is_shared, tile, shape);
  """
