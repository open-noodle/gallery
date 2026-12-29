import {
  ALL_FILTER_SECTIONS,
  buildFilterContext,
  type FilterPanelConfig,
  type FilterState,
} from '#lib/components/filter-panel/filter-panel.ts';
import { aiStarParam } from '#lib/gallery/filter-panel/ai-star.ts';
import { aspectClassesParam } from '#lib/gallery/filter-panel/aspect-class.ts';
import { unidentifiedPeopleParam } from '#lib/gallery/filter-panel/unidentified-people.ts';
import { isSharedFavoritesFilter } from '#lib/gallery/shared-favorites.ts';
import { getPhotosPersonFilterId, getPhotosPersonFilterThumbnailUrl } from '#lib/utils/photos-filter-options.ts';
import {
  AssetTypeEnum,
  SearchSuggestionType,
  getFilterSuggestions,
  getSearchSuggestions,
  type FilterSuggestionsPersonDto,
} from '@immich/sdk';

function mapSuggestions(
  response: Awaited<ReturnType<typeof getFilterSuggestions>>,
  spaceId?: string,
  sharedFavorites = false,
) {
  return {
    countries: response.countries,
    cameraMakes: response.cameraMakes,
    tags: response.tags.map((t: { id: string; value: string }) => ({ id: t.id, name: t.value })),
    people: response.people.map((p: FilterSuggestionsPersonDto) => ({
      id: spaceId ? p.id : getPhotosPersonFilterId(p),
      name: p.name,
      thumbnailUrl: getPhotosPersonFilterThumbnailUrl(p, spaceId),
    })),
    ratings: response.ratings,
    mediaTypes: response.mediaTypes,
    hasUnnamedPeople: response.hasUnnamedPeople,
    hasFavorites: response.hasFavorites,
    // Only a surface that sends withSharedFavorites offers them (the map does not).
    hasSharedFavorites: sharedFavorites && response.hasSharedFavorites === true,
    hasAssetsInAlbum: response.hasAssetsInAlbum,
    hasAssetsNotInAlbum: response.hasAssetsNotInAlbum,
    aspectClasses: response.aspectClasses,
    hasAiStars: response.hasAiStars,
    hasUnidentifiedPeople: response.hasUnidentifiedPeople,
  };
}

/** `sharedFavorites`: the Photos and Space timelines, which offer the "Shared favorites" chip (not the map). */
export function buildMapFilterConfig(spaceId?: string, { sharedFavorites = false } = {}): FilterPanelConfig {
  const suggestionsProvider = async (filters: FilterState) => {
    const context = buildFilterContext(filters);
    const response = await getFilterSuggestions({
      personIds: filters.personIds.length > 0 ? filters.personIds : undefined,
      country: filters.country,
      state: filters.state,
      city: filters.city,
      make: filters.make,
      model: filters.model,
      lensModel: filters.lensModel,
      ownerId: filters.ownerId,
      tagIds: filters.tagIds.length > 0 ? filters.tagIds : undefined,
      rating: filters.rating,
      mediaType:
        filters.mediaType === 'all'
          ? undefined
          : filters.mediaType === 'image'
            ? AssetTypeEnum.Image
            : AssetTypeEnum.Video,
      isFavorite: filters.isFavorite,
      withSharedFavorites: (sharedFavorites && isSharedFavoritesFilter(filters)) || undefined,
      isNotInAlbum: filters.isNotInAlbum === true || undefined,
      isInAlbum: filters.isInAlbum === true || undefined,
      aspectClasses: aspectClassesParam(filters.aspectClasses),
      isAiStarred: aiStarParam(filters.isAiStarred),
      hasUnidentifiedPeople: unidentifiedPeopleParam(filters.hasUnidentifiedPeople),
      takenAfter: context?.takenAfter,
      takenBefore: context?.takenBefore,
      ...(spaceId ? { spaceId } : { withSharedSpaces: true }),
    });
    return mapSuggestions(response, spaceId, sharedFavorites);
  };

  return {
    sections: [...ALL_FILTER_SECTIONS],
    suggestionsProvider,
    // #910: the baseline is the same call with the filter arguments dropped, keeping only scope.
    baselineProvider: async () =>
      mapSuggestions(
        await getFilterSuggestions({ ...(spaceId ? { spaceId } : { withSharedSpaces: true }) }),
        spaceId,
        sharedFavorites,
      ),
    providers: {
      cities: (country: string, context) =>
        getSearchSuggestions({
          $type: SearchSuggestionType.City,
          country,
          ...(spaceId ? { spaceId } : { withSharedSpaces: true }),
          ...context,
        }),
      cameraModels: (make: string, context) =>
        getSearchSuggestions({
          $type: SearchSuggestionType.CameraModel,
          make,
          ...(spaceId ? { spaceId } : { withSharedSpaces: true }),
          ...context,
        }),
    },
  };
}
