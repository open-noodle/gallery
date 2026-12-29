let schema9 = """
  -- Whether backup leaves out what others already share with the user (#1455). Of the account like the album choices, which say too
  -- what is backed up: it stays with a reset of the server's data and goes with them. Android's schema 11.
  ALTER TABLE account ADD COLUMN skip_shared INTEGER NOT NULL DEFAULT 0 CHECK (skip_shared IN (0, 1));
  """
