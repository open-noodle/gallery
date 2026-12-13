let schema4 = """
  -- What a space's card shows that is slow to count: its photos and its cover, as last read. The list opens with them at once
  -- and counts again behind. Kept beside the synced tables, which nothing references: a space's row goes when the list is read
  -- without it, and all of them when the account's data is.
  CREATE TABLE space_summary (
    space_id BLOB NOT NULL PRIMARY KEY,
    photos INTEGER NOT NULL,
    cover INTEGER,
    cover_color INTEGER NOT NULL
  ) STRICT;
  """
