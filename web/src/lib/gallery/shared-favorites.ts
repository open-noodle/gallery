import type { FilterState } from '#lib/components/filter-panel/filter-panel.ts';

// Shared favorites (specs/2026-12-05-shared-favorites-design.md). A leaf module, types only from the filter panel:
// `filter-url.ts` reaches it through `route.ts`, which runs outside SvelteKit too (no `$app/*`).

/** The Favorites filter's third value: my favorites plus the ones members share with a space (`withSharedFavorites`). */
export const isSharedFavoritesFilter = (filters: Pick<FilterState, 'isFavorite' | 'sharedFavorites'>) =>
  filters.isFavorite === true && filters.sharedFavorites === true;
