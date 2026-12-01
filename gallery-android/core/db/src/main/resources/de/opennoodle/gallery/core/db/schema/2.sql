-- What a stream brought that this version cannot read (4.4, rule 3), as of the last whole stream. The server sends it again.
CREATE TABLE sync_held (
  type TEXT NOT NULL PRIMARY KEY,
  -- It decides which of the viewer's own photos the server has.
  decides_backup INTEGER NOT NULL CHECK (decides_backup IN (0, 1))
) STRICT, WITHOUT ROWID;

-- The reset generation in which a stream last ended with SyncCompleteV1. `resetting` can outlast it: while something is held,
-- what only that could have brought back stays stale.
ALTER TABLE sync_state ADD COLUMN completed_mark INTEGER;
UPDATE sync_state SET completed_mark = mark WHERE resetting = 0 AND completed_at IS NOT NULL;
