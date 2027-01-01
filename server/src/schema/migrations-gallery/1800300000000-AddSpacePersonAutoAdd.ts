import { sql, type Kysely } from 'kysely';

export async function up<Database>(db: Kysely<Database>): Promise<void> {
  await sql`
    CREATE TABLE "space_person_rule" (
      "spaceId" uuid NOT NULL,
      "userId" uuid NOT NULL,
      "memberCreateId" uuid NOT NULL,
      "personGroupId" uuid,
      mode text NOT NULL,
      state text NOT NULL,
      revision uuid NOT NULL,
      "enabledAt" timestamptz,
      "createdAt" timestamptz NOT NULL DEFAULT now(),
      "updatedAt" timestamptz NOT NULL DEFAULT now(),
      PRIMARY KEY ("spaceId", "userId"),
      FOREIGN KEY ("spaceId", "userId") REFERENCES shared_space_member ("spaceId", "userId") ON DELETE CASCADE,
      CONSTRAINT space_person_rule_mode_check CHECK (mode IN ('review', 'automatic')),
      CONSTRAINT space_person_rule_state_check CHECK (
        (state = 'needsSelection' AND "personGroupId" IS NULL) OR
        (state = 'paused' AND "personGroupId" IS NOT NULL) OR
        (state = 'active' AND "personGroupId" IS NOT NULL AND "enabledAt" IS NOT NULL)
      )
    );
    CREATE INDEX "space_person_rule_person_idx" ON space_person_rule ("personGroupId");

    CREATE TABLE "space_person_decision" (
      "spaceId" uuid NOT NULL REFERENCES shared_space(id) ON UPDATE CASCADE ON DELETE CASCADE,
      "userId" uuid NOT NULL REFERENCES "user"(id) ON UPDATE CASCADE ON DELETE CASCADE,
      "assetId" uuid NOT NULL REFERENCES asset(id) ON UPDATE CASCADE ON DELETE CASCADE,
      status text NOT NULL,
      revision uuid NOT NULL,
      "faceId" uuid,
      "faceUpdateId" uuid,
      "createId" uuid,
      "createdAt" timestamptz NOT NULL DEFAULT now(),
      "updatedAt" timestamptz NOT NULL DEFAULT now(),
      PRIMARY KEY ("spaceId", "userId", "assetId"),
      CONSTRAINT space_person_decision_status_check CHECK (
        status IN ('published', 'rejected', 'covered') OR
        (status = 'pending' AND "faceId" IS NOT NULL AND "faceUpdateId" IS NOT NULL)
      )
    );
    CREATE INDEX "space_person_decision_userId_idx" ON space_person_decision ("userId");
    CREATE INDEX "space_person_decision_assetId_idx" ON space_person_decision ("assetId");

    CREATE TABLE "space_person_outbox" (
      id uuid PRIMARY KEY DEFAULT uuid_generate_v4(),
      kind text NOT NULL,
      "spaceId" uuid NOT NULL,
      "userId" uuid NOT NULL,
      "assetId" uuid NOT NULL,
      revision uuid,
      "faceId" uuid,
      "faceUpdateId" uuid,
      "createId" uuid,
      "nextAttemptAt" timestamptz NOT NULL DEFAULT now(),
      attempts integer NOT NULL DEFAULT 0,
      "createdAt" timestamptz NOT NULL DEFAULT now(),
      CONSTRAINT space_person_outbox_kind_check CHECK (
        (kind = 'evaluate' AND revision IS NOT NULL AND "faceId" IS NOT NULL AND "faceUpdateId" IS NOT NULL) OR
        (kind = 'matchSpace' AND "createId" IS NOT NULL)
      )
    );
    CREATE INDEX "space_person_outbox_ready_idx" ON space_person_outbox ("nextAttemptAt", id);
  `.execute(db);

  const overrides = [
    {
      type: 'index',
      name: 'space_person_rule_active_idx',
      sql: `CREATE INDEX "space_person_rule_active_idx" ON "space_person_rule" ("userId", "personGroupId") WHERE (state = 'active');`,
    },
    {
      type: 'index',
      name: 'space_person_decision_pending_idx',
      sql: `CREATE INDEX "space_person_decision_pending_idx" ON "space_person_decision" ("userId", "spaceId", "revision", "assetId") WHERE (status = 'pending');`,
    },
    {
      type: 'index',
      name: 'space_person_outbox_evaluate_idx',
      sql: `CREATE UNIQUE INDEX "space_person_outbox_evaluate_idx" ON "space_person_outbox" ("revision", "faceId", "faceUpdateId") WHERE (kind = 'evaluate');`,
    },
    {
      type: 'index',
      name: 'space_person_outbox_match_idx',
      sql: `CREATE UNIQUE INDEX "space_person_outbox_match_idx" ON "space_person_outbox" ("createId") WHERE (kind = 'matchSpace');`,
    },
    {
      type: 'function',
      name: 'space_person_profile_invalidated',
      sql: `CREATE OR REPLACE FUNCTION space_person_profile_invalidated()
  RETURNS TRIGGER
  LANGUAGE PLPGSQL
  AS $$
    BEGIN
      IF TG_OP = 'DELETE' OR NEW."isHidden" OR OLD."ownerId" IS DISTINCT FROM NEW."ownerId"
          OR OLD."personGroupId" IS DISTINCT FROM NEW."personGroupId" THEN
        UPDATE space_person_rule
           SET state = 'needsSelection', "personGroupId" = NULL, revision = uuid_generate_v4(), "updatedAt" = clock_timestamp()
         WHERE "userId" = OLD."ownerId" AND "personGroupId" = OLD."personGroupId";
      END IF;
      RETURN NULL;
    END
  $$;`,
    },
    {
      type: 'trigger',
      name: 'space_person_profile_invalidated',
      sql: `CREATE OR REPLACE TRIGGER "space_person_profile_invalidated"
  AFTER UPDATE OR DELETE ON "person"
  FOR EACH ROW
  EXECUTE FUNCTION space_person_profile_invalidated();`,
    },
    {
      type: 'function',
      name: 'space_person_pet_invalidated',
      sql: `CREATE OR REPLACE FUNCTION space_person_pet_invalidated()
  RETURNS TRIGGER
  LANGUAGE PLPGSQL
  AS $$
    BEGIN
      UPDATE space_person_rule
         SET state = 'needsSelection', "personGroupId" = NULL, revision = uuid_generate_v4(), "updatedAt" = clock_timestamp()
       WHERE "personGroupId" = NEW."personGroupId";
      RETURN NULL;
    END
  $$;`,
    },
    {
      type: 'trigger',
      name: 'space_person_pet_invalidated',
      sql: `CREATE OR REPLACE TRIGGER "space_person_pet_invalidated"
  AFTER INSERT OR UPDATE ON "person_pet"
  FOR EACH ROW
  EXECUTE FUNCTION space_person_pet_invalidated();`,
    },
    {
      type: 'function',
      name: 'space_person_role_revoked',
      sql: `CREATE OR REPLACE FUNCTION space_person_role_revoked()
  RETURNS TRIGGER
  LANGUAGE PLPGSQL
  AS $$
    BEGIN
      UPDATE space_person_rule
         SET state = 'paused', revision = uuid_generate_v4(), "updatedAt" = clock_timestamp()
       WHERE "spaceId" = NEW."spaceId" AND "userId" = NEW."userId" AND state = 'active';
      RETURN NULL;
    END
  $$;`,
    },
    {
      type: 'trigger',
      name: 'space_person_role_revoked',
      sql: `CREATE OR REPLACE TRIGGER "space_person_role_revoked"
  AFTER UPDATE ON "shared_space_member"
  FOR EACH ROW
  WHEN (OLD.role IS DISTINCT FROM NEW.role AND NEW.role NOT IN ('owner', 'editor', 'contributor'))
  EXECUTE FUNCTION space_person_role_revoked();`,
    },
  ] as const;
  for (const override of overrides) {
    await sql.raw(override.sql).execute(db);
    await sql`INSERT INTO "migration_overrides" ("name", "value")
              VALUES (${`${override.type}_${override.name}`}, ${JSON.stringify(override)}::text::jsonb)`.execute(db);
  }

  await sql`
    DO $$
    DECLARE
      manifest record;
      skipped_rules bigint;
      skipped_decisions bigint;
    BEGIN
      IF to_regnamespace('gallery_person_auto_add_archive_v1') IS NULL THEN
        RETURN;
      END IF;
      SELECT * INTO STRICT manifest FROM gallery_person_auto_add_archive_v1.manifest;
      IF manifest.version IS DISTINCT FROM 1 OR
         manifest.rules IS DISTINCT FROM (SELECT count(*) FROM gallery_person_auto_add_archive_v1.rules) OR
         manifest.decisions IS DISTINCT FROM (SELECT count(*) FROM gallery_person_auto_add_archive_v1.decisions) THEN
        RAISE EXCEPTION 'Invalid Space person auto-add archive';
      END IF;

      INSERT INTO space_person_rule
        ("spaceId", "userId", "memberCreateId", "personGroupId", mode, state, revision, "enabledAt", "createdAt")
      SELECT r."spaceId", r."userId", r."memberCreateId", p."personGroupId", r.mode,
             CASE WHEN p."personGroupId" IS NULL THEN 'needsSelection' ELSE 'paused' END,
             uuid_generate_v4(), r."enabledAt", r."createdAt"
        FROM gallery_person_auto_add_archive_v1.rules r
        JOIN shared_space_member m ON m."spaceId" = r."spaceId" AND m."userId" = r."userId" AND m."createId" = r."memberCreateId"
        LEFT JOIN person p ON p."ownerId" = r."userId" AND p."personGroupId" = r."personGroupId" AND NOT p."isHidden"
          AND NOT EXISTS (SELECT 1 FROM person_pet pet WHERE pet."personGroupId" = p."personGroupId");

      INSERT INTO space_person_decision
      SELECT d.*
        FROM gallery_person_auto_add_archive_v1.decisions d
        JOIN shared_space s ON s.id = d."spaceId"
        JOIN asset a ON a.id = d."assetId" AND a."ownerId" = d."userId";

      SELECT count(*) INTO skipped_rules FROM gallery_person_auto_add_archive_v1.rules r
        WHERE NOT EXISTS (SELECT 1 FROM shared_space_member m WHERE m."spaceId" = r."spaceId"
          AND m."userId" = r."userId" AND m."createId" = r."memberCreateId");
      SELECT count(*) INTO skipped_decisions FROM gallery_person_auto_add_archive_v1.decisions d
        WHERE NOT EXISTS (SELECT 1 FROM shared_space s WHERE s.id = d."spaceId")
           OR NOT EXISTS (SELECT 1 FROM asset a WHERE a.id = d."assetId" AND a."ownerId" = d."userId");
      IF manifest.rules <> skipped_rules + (SELECT count(*) FROM space_person_rule) OR
         manifest.decisions <> skipped_decisions + (SELECT count(*) FROM space_person_decision) THEN
        RAISE EXCEPTION 'Incomplete Space person auto-add restore';
      END IF;
      RAISE NOTICE 'Space auto-add restore skipped % changed memberships and % missing spaces or assets', skipped_rules, skipped_decisions;
      DROP TABLE gallery_person_auto_add_archive_v1.rules, gallery_person_auto_add_archive_v1.decisions,
                 gallery_person_auto_add_archive_v1.manifest;
      DROP SCHEMA gallery_person_auto_add_archive_v1;
    END $$;
  `.execute(db);
}

export async function down<Database>(db: Kysely<Database>): Promise<void> {
  await sql`
    LOCK TABLE space_person_rule, space_person_decision, space_person_outbox IN ACCESS EXCLUSIVE MODE;
    DO $$
    BEGIN
      IF EXISTS (SELECT 1 FROM space_person_outbox WHERE kind = 'matchSpace') THEN
        RAISE EXCEPTION 'Drain pending Space face-matching deliveries before downgrading';
      END IF;
    END $$;

    CREATE SCHEMA gallery_person_auto_add_archive_v1;
    REVOKE ALL ON SCHEMA gallery_person_auto_add_archive_v1 FROM PUBLIC;
    CREATE TABLE gallery_person_auto_add_archive_v1.rules AS SELECT * FROM space_person_rule;
    CREATE TABLE gallery_person_auto_add_archive_v1.decisions AS SELECT * FROM space_person_decision;
    CREATE TABLE gallery_person_auto_add_archive_v1.manifest AS
      SELECT 1 AS version, (SELECT count(*) FROM space_person_rule) AS rules,
             (SELECT count(*) FROM space_person_decision) AS decisions;
    REVOKE ALL ON ALL TABLES IN SCHEMA gallery_person_auto_add_archive_v1 FROM PUBLIC;
    DO $$
    BEGIN
      IF EXISTS (SELECT * FROM space_person_rule EXCEPT ALL SELECT * FROM gallery_person_auto_add_archive_v1.rules)
        OR EXISTS (SELECT * FROM space_person_decision EXCEPT ALL SELECT * FROM gallery_person_auto_add_archive_v1.decisions)
        OR (SELECT count(*) FROM space_person_rule) <> (SELECT count(*) FROM gallery_person_auto_add_archive_v1.rules)
        OR (SELECT count(*) FROM space_person_decision) <> (SELECT count(*) FROM gallery_person_auto_add_archive_v1.decisions) THEN
        RAISE EXCEPTION 'Incomplete Space person auto-add archive';
      END IF;
    END $$;

    DROP TRIGGER "space_person_profile_invalidated" ON "person";
    DROP FUNCTION space_person_profile_invalidated();
    DROP TRIGGER "space_person_pet_invalidated" ON "person_pet";
    DROP FUNCTION space_person_pet_invalidated();
    DROP TRIGGER "space_person_role_revoked" ON "shared_space_member";
    DROP FUNCTION space_person_role_revoked();
    DELETE FROM migration_overrides WHERE name IN (
      'index_space_person_rule_active_idx',
      'index_space_person_decision_pending_idx',
      'index_space_person_outbox_evaluate_idx',
      'index_space_person_outbox_match_idx',
      'function_space_person_profile_invalidated',
      'trigger_space_person_profile_invalidated',
      'function_space_person_pet_invalidated',
      'trigger_space_person_pet_invalidated',
      'function_space_person_role_revoked',
      'trigger_space_person_role_revoked'
    );
    DROP TABLE space_person_outbox, space_person_decision, space_person_rule;
  `.execute(db);
}
