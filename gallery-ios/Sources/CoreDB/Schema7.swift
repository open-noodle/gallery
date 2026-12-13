let schema7 = """
  -- Whether the last complete stream brought the people of spaces in full: only then a space's list is built here.
  ALTER TABLE sync_state ADD COLUMN space_people INTEGER NOT NULL DEFAULT 0 CHECK (space_people IN (0, 1));

  -- The people of spaces, as the server syncs them to the native apps (specs/2026-12-04-space-people-sync-design.md): enough to
  -- build a space's list of people here, as `GET /shared-spaces/{id}/people` has it. Their faces go into asset_face like the
  -- viewer's own. The same tables as Android's schema 7.

  -- `asset_count` is the server's stored count, which its list orders by and holds against the minimum of faces.
  CREATE TABLE shared_space_person (
    id BLOB NOT NULL PRIMARY KEY,
    space_id BLOB NOT NULL,
    name TEXT NOT NULL,
    birth_date INTEGER,
    is_hidden INTEGER NOT NULL,
    type TEXT NOT NULL,
    identity_id BLOB,
    representative_face_id BLOB,
    face_count INTEGER NOT NULL,
    asset_count INTEGER NOT NULL,
    created_at INTEGER NOT NULL,
    updated_at INTEGER NOT NULL,
    mark INTEGER NOT NULL
  ) STRICT, WITHOUT ROWID;
  CREATE INDEX shared_space_person_space ON shared_space_person (space_id);

  -- Which faces are whose in a space. A face moved to another person arrives as a delete of the old link and the new one.
  CREATE TABLE shared_space_person_face (
    person_id BLOB NOT NULL,
    asset_face_id BLOB NOT NULL,
    space_id BLOB NOT NULL,
    mark INTEGER NOT NULL,
    PRIMARY KEY (person_id, asset_face_id)
  ) STRICT, WITHOUT ROWID;
  CREATE INDEX shared_space_person_face_face ON shared_space_person_face (asset_face_id);
  CREATE INDEX shared_space_person_face_space ON shared_space_person_face (space_id);

  -- The viewer's own name for somebody of a space, which they alone see.
  CREATE TABLE shared_space_person_alias (
    person_id BLOB NOT NULL PRIMARY KEY,
    user_id BLOB NOT NULL,
    alias TEXT NOT NULL,
    mark INTEGER NOT NULL
  ) STRICT, WITHOUT ROWID;

  -- The two homes of the viewer's favorite on a face identity: their own person linked to it, else a row here.
  CREATE TABLE face_identity_favorite (
    identity_id BLOB NOT NULL PRIMARY KEY,
    mark INTEGER NOT NULL
  ) STRICT, WITHOUT ROWID;

  CREATE TABLE person_identity (
    person_id BLOB NOT NULL,
    identity_id BLOB NOT NULL,
    mark INTEGER NOT NULL,
    PRIMARY KEY (person_id, identity_id)
  ) STRICT, WITHOUT ROWID;
  CREATE INDEX person_identity_identity ON person_identity (identity_id);
  """
