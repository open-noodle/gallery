import { Transaction, sql } from 'kysely';
import { DB } from 'src/schema/index.js';

/** pgvector's own default for `hnsw.ef_search`, and the highest value it accepts. */
const DEFAULT_EF_SEARCH = 40;
const MAX_EF_SEARCH = 1000;
/**
For a search that leaves out small faces. In a region where 97% of the faces were small, 40 left 86% of the searches for
three faces short and 400 none, at about 3 ms per search instead of 0.4 (40,000 test embeddings).
*/
const FILTERED_EF_SEARCH = 400;

/**
On pgvector an HNSW index scan returns at most `hnsw.ef_search` rows, whatever the query's limit, so a search for more
than the default has to raise it for its transaction. Smaller searches, which is all upstream runs for faces, keep the
default and send nothing extra. VectorChord doesn't use the setting.

The query's own conditions only apply to the rows the scan returned. With `leavesOutSmallFaces` those can be mostly faces
that are then dropped, and a normal face would miss its neighbours a little further away, so that search always looks wider.
*/
export const widenHnswSearch = async (trx: Transaction<DB>, numResults: number, leavesOutSmallFaces: boolean) => {
  const efSearch = Math.max(numResults, leavesOutSmallFaces ? FILTERED_EF_SEARCH : DEFAULT_EF_SEARCH);
  if (efSearch > DEFAULT_EF_SEARCH) {
    await sql`set local hnsw.ef_search = ${sql.lit(Math.min(efSearch, MAX_EF_SEARCH))}`.execute(trx);
  }
};
