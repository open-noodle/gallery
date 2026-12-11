let schema2 = """
  -- Slice 16: what the user changed and the server confirmed, until a stream that began after that has said how it is now. A
  -- line of a stream that was under way may be from before the change: what it says of the field is held instead, in `value`.
  CREATE TABLE patch (
    entity TEXT NOT NULL,
    -- The key of the row, its ids one after the other.
    id BLOB NOT NULL,
    -- A column; 'deleted' for an asset that is gone for good.
    field TEXT NOT NULL,
    -- sync_state.stream when it was confirmed.
    stream INTEGER NOT NULL,
    at INTEGER NOT NULL,
    held INTEGER NOT NULL CHECK (held IN (0, 1)),
    value ANY,
    PRIMARY KEY (entity, id, field)
  ) STRICT, WITHOUT ROWID;

  -- Counts streams. The number is taken before the server is asked.
  ALTER TABLE sync_state ADD COLUMN stream INTEGER NOT NULL DEFAULT 0;
  """
