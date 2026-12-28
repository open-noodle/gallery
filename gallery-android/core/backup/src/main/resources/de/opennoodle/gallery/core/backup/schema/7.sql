-- The camera bubble: from from_at on, until to_at, what is taken goes into targets as well as into the backup. The window
-- without an end is what is chosen now; one that ended still sorts what was taken in it and is uploaded only later.
-- Targets, one a line: "album <id>", "space <id>" or "space-album <space> <album>".
CREATE TABLE camera_window (
  id INTEGER PRIMARY KEY,
  account INTEGER NOT NULL REFERENCES account (id) ON DELETE CASCADE,
  from_at INTEGER NOT NULL,
  to_at INTEGER,
  targets TEXT NOT NULL
);

CREATE INDEX camera_window_account ON camera_window (account, from_at);
