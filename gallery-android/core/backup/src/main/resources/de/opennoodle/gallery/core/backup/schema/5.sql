-- Kept off the server (owner, 2026-12-06): of what the user leaves out, what they kept on this phone after the server deleted it.
ALTER TABLE attempt ADD COLUMN kept_off INTEGER NOT NULL DEFAULT 0 CHECK (kept_off IN (0, 1));

-- Version 4 wrote a photo left out without a try as one the phone could not read: nothing failed. Real failures are written in
-- lower case and have a wait after them.
UPDATE attempt SET error = NULL, tries = 0 WHERE error = 'Unreadable' AND request_id = '' AND sha1 IS NULL AND detail IS NULL AND failed_at = next_at;
