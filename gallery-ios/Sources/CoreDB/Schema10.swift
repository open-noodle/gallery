let schema10 = """
  -- AI stars: the photos a model picked, set on the server and the same for everybody (specs/2026-12-27-ai-stars-design.md).
  -- Android's schema 11.
  ALTER TABLE remote_asset ADD COLUMN is_ai_starred INTEGER NOT NULL DEFAULT 0 CHECK (is_ai_starred IN (0, 1));
  -- A bit of `tile` that was free. Generated and not stored, so only the timeline's index is written again.
  DROP INDEX remote_asset_timeline;
  ALTER TABLE remote_asset DROP COLUMN tile;
  ALTER TABLE remote_asset ADD COLUMN tile INTEGER NOT NULL GENERATED ALWAYS AS (
    (group_day << 40) | ((color & 0xffffff) << 16) | ((color <> 0) << 15) | 32 | (type = 'video')
      | ((live_photo_video_id IS NOT NULL) << 1) | (is_favorite << 2) | (is_edited << 3) | ((stack_id IS NOT NULL) << 4)
      | ((type = 'image' AND live_photo_video_id IS NULL AND coalesce(duration_ms, 0) > 0) << 7) | (is_ai_starred << 8)
  ) VIRTUAL;
  -- Covering: the timeline reads nothing but this index.
  CREATE INDEX remote_asset_timeline ON remote_asset (
    group_day DESC, created_at DESC, row_key DESC, id, owner_id, library_id, stack_id, tile, shape
  ) WHERE deleted_at IS NULL AND visibility = 'timeline';
  -- Photos already here came without their star: everything is synced once more, and stays visible meanwhile (`beginReset`).
  UPDATE sync_state SET mark = mark + 1, resetting = 1 WHERE account IS NOT NULL;
  DELETE FROM sync_ack;
  """
