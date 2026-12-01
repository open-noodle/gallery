-- The user leaves this version of the file out: it is neither tried again nor counted as failed.
ALTER TABLE attempt ADD COLUMN ignored INTEGER NOT NULL DEFAULT 0 CHECK (ignored IN (0, 1));

-- When every photo was last checked against the server, and when backup last got something done or had nothing to do.
ALTER TABLE account ADD COLUMN verified_at INTEGER;
ALTER TABLE account ADD COLUMN backed_up_at INTEGER;
