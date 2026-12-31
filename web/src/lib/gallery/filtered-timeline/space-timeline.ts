import type { FilterState } from '#lib/components/filter-panel/filter-panel.ts';
import type { TimelineManager } from '#lib/managers/timeline-manager/timeline-manager.svelte.ts';
import type { SearchTerms } from '#lib/services/search.service.ts';
import { filterStateToSearchTerms } from '#lib/utils/filter-search-terms.ts';
import { buildMapFilterConfig } from '#lib/utils/map-filter-config.ts';
import { buildSpaceTimelineOptions, handleSpaceRemoveFilter } from '#lib/utils/space-filter-options.ts';
import type { SharedSpaceMemberResponseDto, SharedSpaceResponseDto } from '@immich/sdk';
import { FilteredTimelineController } from './filtered-timeline-controller.svelte';

/** Space timelines scope people via `spacePersonIds`, not `personIds` (see `buildSpaceTimelineOptions`). */
export const spaceSearchTerms = (spaceId: string, filters: FilterState): SearchTerms => {
  const { personIds, ...terms } = filterStateToSearchTerms(filters);
  return { ...terms, spaceId, ...(personIds && { spacePersonIds: personIds }) };
};

type SpaceTimelineOptions = {
  getSpace: () => SharedSpaceResponseDto;
  getMembers: () => SharedSpaceMemberResponseDto[];
  getTimelineManager: () => TimelineManager | undefined;
  canZoom: () => boolean;
  onQueryChange: () => void;
};

/** `/spaces/<id>`: the space's own timeline; people are the space's, keyed by their own id. */
export const createSpaceTimeline = ({
  getSpace,
  getMembers,
  getTimelineManager,
  canZoom,
  onQueryChange,
}: SpaceTimelineOptions) => {
  const scope = () => ({ spaceId: getSpace().id });
  return new FilteredTimelineController({
    name: 'spaces',
    storageKey: 'gallery-filter-visible-sections',
    entityKey: () => getSpace().id,
    getTimelineManager,
    canZoom,
    scope,
    timelineOptions: (filters) => buildSpaceTimelineOptions(getSpace().id, filters),
    // Same scoped suggestions as the map inside a space; people keyed by their space id.
    browseConfig: () => buildMapFilterConfig(getSpace().id, { sharedFavorites: true }),
    removeFilter: handleSpaceRemoveFilter,
    // An owner chip inside a space is always a member, already in scope: no lookup needed.
    ownerNameSeed: () => getMembers().map(({ userId, name }) => ({ id: userId, name })),
    collectTerms: (filters, query) => ({ ...spaceSearchTerms(getSpace().id, filters), ...(query && { query }) }),
    onQueryChange,
  });
};
