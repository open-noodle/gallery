-- Whether backup leaves out what others already share with the account (#1455). Beside the album choices, which also say what is
-- backed up: the plan reads both. Off until the user says so.
ALTER TABLE account ADD COLUMN skip_shared INTEGER NOT NULL DEFAULT 0 CHECK (skip_shared IN (0, 1));
