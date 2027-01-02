import type { ExpressionBuilder } from 'kysely';
import { trim } from 'lodash-es';
import { DB } from 'src/schema/index.js';

const escapeLikePattern = (value: string) => value.replaceAll(/[\\%_]/g, String.raw`\$&`);

const folderPrefixes = (partialPath: string) => {
  const directory = trim(partialPath, '/');
  return (directory ? [`/${directory}/`, `${directory}/`] : ['/']).map((prefix) => escapeLikePattern(prefix));
};

/**
Assets directly inside a folder of the folder view. Upstream (immich-32612) anchors the match at
an absolute path (`/dir/`); Gallery also stores S3 originals under relative keys (`upload/...`,
see `isDiskPath`), which the web tree sends back as the same slash-less path, so the relative
form (`dir/`) is anchored too. Each arm only matches its own kind of path.
*/
export const folderPathMatch = (eb: ExpressionBuilder<DB, 'asset'>, partialPath: string) =>
  eb.or(
    folderPrefixes(partialPath).map((prefix) =>
      eb.and([eb('asset.originalPath', 'like', `${prefix}%`), eb('asset.originalPath', 'not like', `${prefix}%/%`)]),
    ),
  );

/** Assets inside a folder of the folder view or any folder below it, with the prefixes {@link folderPathMatch} uses. */
export const folderTreeMatch = (eb: ExpressionBuilder<DB, 'asset'>, partialPath: string) =>
  eb.or(folderPrefixes(partialPath).map((prefix) => eb('asset.originalPath', 'like', `${prefix}%`)));
