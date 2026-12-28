import { Kysely, sql } from 'kysely';

// Who had Share person names off when they left a space (#917): their membership row, and the choice in it, is deleted
// while their photos can stay. Members who left before this migration left no trace of the choice, so none is made up.
export async function up(db: Kysely<any>): Promise<void> {
  await sql`CREATE TABLE "shared_space_withheld_names" (
  "spaceId" uuid NOT NULL,
  "userId" uuid NOT NULL,
  "createdAt" timestamp with time zone NOT NULL DEFAULT now(),
  CONSTRAINT "shared_space_withheld_names_spaceId_fkey" FOREIGN KEY ("spaceId") REFERENCES "shared_space" ("id") ON UPDATE NO ACTION ON DELETE CASCADE,
  CONSTRAINT "shared_space_withheld_names_userId_fkey" FOREIGN KEY ("userId") REFERENCES "user" ("id") ON UPDATE NO ACTION ON DELETE CASCADE,
  CONSTRAINT "shared_space_withheld_names_pkey" PRIMARY KEY ("spaceId", "userId")
);`.execute(db);
  await sql`CREATE INDEX "shared_space_withheld_names_userId_idx" ON "shared_space_withheld_names" ("userId");`.execute(
    db,
  );
}

// An older Gallery forgets the choice when a member leaves, so the rows have nothing to move back to.
export async function down(db: Kysely<any>): Promise<void> {
  await sql`DROP TABLE "shared_space_withheld_names";`.execute(db);
}
