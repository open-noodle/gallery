import { sql, type Kysely } from 'kysely';

export async function up<Database>(db: Kysely<Database>): Promise<void> {
  await sql`
    ALTER TABLE space_person_outbox DROP CONSTRAINT space_person_outbox_kind_check,
      ADD CONSTRAINT space_person_outbox_kind_check CHECK (
        (kind IN ('evaluate', 'backfill') AND revision IS NOT NULL AND "faceId" IS NOT NULL AND "faceUpdateId" IS NOT NULL) OR
        (kind = 'matchSpace' AND "createId" IS NOT NULL)
      );
    CREATE INDEX space_person_outbox_revision_idx ON space_person_outbox (revision);
  `.execute(db);
}

export async function down<Database>(db: Kysely<Database>): Promise<void> {
  await sql`
    LOCK TABLE space_person_outbox IN ACCESS EXCLUSIVE MODE;
    DO $$
    BEGIN
      IF EXISTS (SELECT 1 FROM space_person_outbox WHERE kind = 'backfill') THEN
        RAISE EXCEPTION 'Finish or pause existing photo imports before downgrading';
      END IF;
    END $$;
    DROP INDEX space_person_outbox_revision_idx;
    ALTER TABLE space_person_outbox DROP CONSTRAINT space_person_outbox_kind_check,
      ADD CONSTRAINT space_person_outbox_kind_check CHECK (
        (kind = 'evaluate' AND revision IS NOT NULL AND "faceId" IS NOT NULL AND "faceUpdateId" IS NOT NULL) OR
        (kind = 'matchSpace' AND "createId" IS NOT NULL)
      );
  `.execute(db);
}
