import { applyTextFilters, buildFilterContext, type FilterState } from '#lib/components/filter-panel/filter-panel.ts';
import { applyAiStar } from '#lib/gallery/filter-panel/ai-star.ts';
import { applyAspectClasses } from '#lib/gallery/filter-panel/aspect-class.ts';
import { applyUnidentifiedPeople } from '#lib/gallery/filter-panel/unidentified-people.ts';
import { isSharedFavoritesFilter } from '#lib/gallery/shared-favorites.ts';
import { handleRemoveFilter } from '#lib/utils/filter-remove.ts';
import { getGlobalPersonThumbnailUrl, getSpacePersonThumbnailUrl } from '#lib/utils/global-person-route.ts';
import { AssetOrder, AssetTypeEnum, AssetVisibility, type FilterSuggestionsPersonDto } from '@immich/sdk';

export type PhotosPersonFilterReference = {
  id: string;
  filterId?: string | null;
  primaryProfile?: {
    type?: string;
    id?: string;
    spaceId?: string;
  };
};

/**
The `/photos` timeline query.

`userId` is REQUIRED and always sent — it is the personal timeline's owner gate, and it is what
makes every other chip a NARROWING of my own timeline rather than a redefinition of its scope.

The server only defaults `userId` to the caller when neither `albumId` nor `spaceId` is present
(`timeline.service.ts` `timeBucketChecks`); under an `albumId` it deliberately leaves the owner
scope unset, because for the ALBUM page album ACCESS *is* the scope — a viewer of a shared album
must see the owner's assets (medium test E22). `/photos` is the opposite surface, so it has to
state its scope itself: without `userId`, an album chip would collapse the personal timeline to
"everything in that album", and `?albumId=A&ownerId=<co-member>` would list a co-member's assets
on MY timeline. The server query already ANDs the two gates; it just has to be told about both.

(#763: the Favorites chip is no longer part of that hazard — a favourite is a per-user overlay
row resolved for the CALLER, not the asset owner's flag, so it narrows to MY favourites whoever
owns the asset.)
*/
export function buildPhotosTimelineOptions(filters: FilterState, userId: string): Record<string, unknown> {
  const base: Record<string, unknown> = {
    userId,
    visibility: AssetVisibility.Timeline,
    withStacked: true,
    // #763 slice 4: favorites no longer suppress cross-user scopes — the server guard is gone
    // and the favorite predicate is per-user, so partner/space content stays in scope while
    // filtering by favorite.
    withPartners: true,
    withSharedSpaces: true,
  };

  if (filters.personIds.length > 0) {
    base.personIds = filters.personIds;
  }
  if (filters.city) {
    base.city = filters.city;
  }
  if (filters.country) {
    base.country = filters.country;
  }
  if (filters.make) {
    base.make = filters.make;
  }
  if (filters.model) {
    base.model = filters.model;
  }
  if (filters.lensModel) {
    base.lensModel = filters.lensModel;
  }
  if (filters.state) {
    base.state = filters.state;
  }
  if (filters.ownerId) {
    base.ownerId = filters.ownerId;
  }
  if (filters.albumId) {
    base.albumId = filters.albumId;
  }
  applyTextFilters(base, filters);
  if (filters.tagIds.length > 0) {
    base.tagIds = filters.tagIds;
  }
  if (filters.rating !== undefined) {
    base.rating = filters.rating;
  }
  if (filters.isFavorite !== undefined) {
    base.isFavorite = filters.isFavorite;
  }
  if (isSharedFavoritesFilter(filters)) {
    base.withSharedFavorites = true;
  }
  if (filters.isNotInAlbum === true) {
    base.isNotInAlbum = true;
  }
  if (filters.isInAlbum === true) {
    base.isInAlbum = true;
  }
  applyAspectClasses(base, filters.aspectClasses);
  applyAiStar(base, filters.isAiStarred);
  applyUnidentifiedPeople(base, filters.hasUnidentifiedPeople);
  if (filters.mediaType !== 'all') {
    base.$type = filters.mediaType === 'image' ? AssetTypeEnum.Image : AssetTypeEnum.Video;
  }
  base.order = filters.sortOrder === 'asc' ? AssetOrder.Asc : AssetOrder.Desc;

  const context = buildFilterContext(filters);
  if (context) {
    if (context.takenAfter) {
      base.takenAfter = context.takenAfter;
    }
    if (context.takenBefore) {
      base.takenBefore = context.takenBefore;
    }
  }

  return base;
}

export function getPhotosPersonFilterThumbnailUrl(
  person: Pick<FilterSuggestionsPersonDto, 'id' | 'primaryProfile'>,
  spaceId?: string,
): string {
  // Inside a space, suggestion rows are that space's people, keyed by their own id.
  if (spaceId) {
    return getSpacePersonThumbnailUrl({ spaceId, id: person.id });
  }

  return getGlobalPersonThumbnailUrl({ id: person.id.replace(/^person:/, ''), primaryProfile: person.primaryProfile });
}

export function getPhotosPersonFilterId(person: PhotosPersonFilterReference): string {
  if (person.filterId) {
    return person.filterId;
  }

  if (person.primaryProfile?.type === 'space-person' && person.primaryProfile.id) {
    return `space-person:${person.primaryProfile.id}`;
  }

  if (person.primaryProfile?.type === 'user-person' && person.primaryProfile.id) {
    return `person:${person.primaryProfile.id}`;
  }

  return person.id;
}

export function handlePhotosRemoveFilter(filters: FilterState, type: string, id?: string): FilterState {
  return handleRemoveFilter(filters, type, id);
}
