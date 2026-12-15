let schema8 = """
  -- Whether the owner pinned an album to the top of the list (AlbumV3, immich-30893). Albums already here are not; the first stream
  -- that asks for AlbumsV3 sends every album again, with it. Android's schema 10.
  ALTER TABLE remote_album ADD COLUMN is_pinned INTEGER NOT NULL DEFAULT 0 CHECK (is_pinned IN (0, 1));
  """
