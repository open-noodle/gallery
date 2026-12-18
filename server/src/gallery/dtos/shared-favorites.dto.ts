import z from 'zod';
import { stringToBool } from 'src/validation.js';

// The withSharedFavorites request field (specs/2026-12-05-shared-favorites-design.md). Leaf module, so the time bucket
// and search DTOs can all import it: query form for GET requests, body form for search.
const description =
  'With isFavorite=true: also the photos favorited by members who share their favorites with a space the caller belongs to (that space only, with spaceId)';

export const withSharedFavoritesQuery = stringToBool.optional().describe(description);
export const withSharedFavoritesBody = z.boolean().optional().describe(description);
