let schema9 = """
  -- Every frame of a burst is a photo of its own (issue 1626). burst_id is the same for all of them; burst_role is
  -- BurstPlace.Role: 0 the one Photos shows for the burst, 1 picked, 2 one Photos shows only inside of it. 0 without a burst.
  ALTER TABLE device_asset ADD COLUMN burst_id TEXT;
  ALTER TABLE device_asset ADD COLUMN burst_role INTEGER NOT NULL DEFAULT 0 CHECK (burst_role IN (0, 1, 2));
  CREATE INDEX device_asset_burst ON device_asset (burst_id) WHERE burst_id IS NOT NULL;

  -- What the timeline shows, and nothing else.
  DROP INDEX device_asset_timeline;
  CREATE INDEX device_asset_timeline ON device_asset (group_day DESC, created_at DESC, row_key DESC, is_shared, tile, shape)
    WHERE burst_role <> 2;

  -- The frames that were always there are in no history: the next scan looks at everything.
  UPDATE device_state SET change_token = NULL;
  """
