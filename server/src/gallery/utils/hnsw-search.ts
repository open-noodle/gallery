import { Transaction, sql } from 'kysely';
import { DB } from 'src/schema/index.js';

/** pgvector's own default for `hnsw.ef_search`, and the highest value it accepts. */
const DEFAULT_EF_SEARCH = 40;
const MAX_EF_SEARCH = 1000;

/**
On pgvector an HNSW index scan returns at most `hnsw.ef_search` rows, whatever the query's limit, so a search for more
than the default has to raise it for its transaction. Smaller searches, which is all upstream runs for faces, keep the
default and send nothing extra. VectorChord doesn't use the setting.
*/
export const widenHnswSearch = async (trx: Transaction<DB>, numResults: number) => {
  if (numResults > DEFAULT_EF_SEARCH) {
    await sql`set local hnsw.ef_search = ${sql.lit(Math.min(numResults, MAX_EF_SEARCH))}`.execute(trx);
  }
};
