let schema3 = """
  -- Slice 32: an album the library does not have any more, kept listed because somebody chose it. Its link to a server album is
  -- gone with it, and it gets no new one; the server album stays. An album that comes back is not gone.
  ALTER TABLE device_album ADD COLUMN gone INTEGER NOT NULL DEFAULT 0 CHECK (gone IN (0, 1));
  """
