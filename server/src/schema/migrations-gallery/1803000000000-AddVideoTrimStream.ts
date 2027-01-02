import type { Kysely } from 'kysely';
import type { DB } from 'src/schema/index.js';

export async function up(db: Kysely<DB>): Promise<void> {
  await db.schema.alterTable('asset_video_trim').addColumn('stream', 'jsonb').execute();
}

export async function down(db: Kysely<DB>): Promise<void> {
  await db.schema.alterTable('asset_video_trim').dropColumn('stream').execute();
}
