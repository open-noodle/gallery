-- Background backup: what the user chose about it, what ran, and what ended it.

ALTER TABLE account ADD COLUMN charging_only INTEGER NOT NULL DEFAULT 0 CHECK (charging_only IN (0, 1));
-- How long to wait for more photos after a new one.
ALTER TABLE account ADD COLUMN delay_seconds INTEGER NOT NULL DEFAULT 30 CHECK (delay_seconds > 0);
ALTER TABLE account ADD COLUMN paused_until INTEGER;
-- When all that is selected was backed up, as far as a complete sync could tell.
ALTER TABLE account ADD COLUMN good_at INTEGER;

-- What ran without a screen, the newest last. Of one that has not ended nobody knows more: the process ended with it.
CREATE TABLE run (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  account INTEGER NOT NULL REFERENCES account (id) ON DELETE CASCADE,
  kind TEXT NOT NULL,
  began_at INTEGER NOT NULL,
  -- What the phone was like then: standby bucket, network, charger.
  conditions TEXT NOT NULL,
  ended_at INTEGER,
  ended TEXT,
  detail TEXT,
  uploaded INTEGER NOT NULL DEFAULT 0,
  failed INTEGER NOT NULL DEFAULT 0
) STRICT;

-- Of this installation.
CREATE TABLE watch (
  one INTEGER PRIMARY KEY CHECK (one = 1),
  -- Since when the triggers are set. NULL: none are.
  armed_at INTEGER,
  -- Up to when the reasons why the app ended were looked at.
  looked_at INTEGER NOT NULL DEFAULT 0,
  -- The last time all triggers were found gone, and since when that was so at the latest. NULL: not, or the user has seen it.
  interrupted_at INTEGER,
  interrupted_by TEXT
) STRICT;
