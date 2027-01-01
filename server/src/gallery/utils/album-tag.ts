import type { ExpressionBuilder } from 'kysely';
import { DB } from 'src/schema/index.js';

/** Neither the tag nor one below it is on an album: what the empty-tag cleanup needs besides Immich's photo check. */
export const isOnNoAlbum = (eb: ExpressionBuilder<DB, 'tag'>) =>
  eb.not(
    eb.exists(
      eb
        .selectFrom('tag_closure')
        .innerJoin('album_tag', 'album_tag.tagId', 'tag_closure.id_descendant')
        .whereRef('tag_closure.id_ancestor', '=', 'tag.id'),
    ),
  );
