import { buildFilterContext, type FilterState } from '#lib/components/filter-panel/filter-panel.ts';
import { applyAiStar } from '#lib/gallery/filter-panel/ai-star.ts';
import { applyAspectClasses } from '#lib/gallery/filter-panel/aspect-class.ts';
import { applyUnidentifiedPeople } from '#lib/gallery/filter-panel/unidentified-people.ts';
import { isSharedFavoritesFilter } from '#lib/gallery/shared-favorites.ts';
import type { SearchTerms } from '#lib/services/search.service.ts';
import { AssetTypeEnum } from '@immich/sdk';

/**
Maps the shared filter-panel state to metadata-search terms, so the exact filters that drive a
timeline view can be replayed against `POST /search/metadata` to collect every matching asset id
(see `collectSearchResultAssets`). Only the filter fields are mapped here — surface-specific
scoping (visibility, withPartners / withSharedSpaces, spaceId, albumIds, personId) is added by the
caller, mirroring how each `build*TimelineOptions` helper scopes its own timeline query.
*/
export function filterStateToSearchTerms(filters: FilterState): SearchTerms {
  const terms: SearchTerms = {};

  if (filters.personIds.length > 0) {
    terms.personIds = filters.personIds;
  }
  if (filters.tagIds.length > 0) {
    terms.tagIds = filters.tagIds;
  }
  if (filters.city) {
    terms.city = filters.city;
  }
  if (filters.country) {
    terms.country = filters.country;
  }
  if (filters.make) {
    terms.make = filters.make;
  }
  if (filters.model) {
    terms.model = filters.model;
  }
  if (filters.lensModel) {
    terms.lensModel = filters.lensModel;
  }
  if (filters.state) {
    terms.state = filters.state;
  }
  if (filters.ownerId) {
    terms.ownerId = filters.ownerId;
  }
  if (filters.albumId) {
    // MetadataSearchDto's albumIds field is plural/array; wrap the single contextual filter value.
    // The album ROUTE overrides this downstream with albumIds: [album.id], so the album page's own
    // "add all" stays correct regardless.
    terms.albumIds = [filters.albumId];
  }
  if (filters.description?.trim()) {
    terms.description = filters.description.trim();
  }
  if (filters.originalFileName?.trim()) {
    terms.originalFileName = filters.originalFileName.trim();
  }
  if (filters.ocr?.trim()) {
    terms.ocr = filters.ocr.trim();
  }
  if (filters.rating !== undefined) {
    terms.rating = filters.rating;
  }
  if (filters.isFavorite !== undefined) {
    terms.isFavorite = filters.isFavorite;
  }
  if (isSharedFavoritesFilter(filters)) {
    terms.withSharedFavorites = true;
  }
  if (filters.isNotInAlbum === true) {
    terms.isNotInAlbum = true;
  }
  if (filters.isInAlbum === true) {
    terms.isInAlbum = true;
  }
  applyAspectClasses(terms, filters.aspectClasses);
  applyAiStar(terms, filters.isAiStarred);
  applyUnidentifiedPeople(terms, filters.hasUnidentifiedPeople);
  if (filters.mediaType !== 'all') {
    terms.type = filters.mediaType === 'image' ? AssetTypeEnum.Image : AssetTypeEnum.Video;
  }

  const context = buildFilterContext(filters);
  if (context?.takenAfter) {
    terms.takenAfter = context.takenAfter;
  }
  if (context?.takenBefore) {
    terms.takenBefore = context.takenBefore;
  }

  return terms;
}
