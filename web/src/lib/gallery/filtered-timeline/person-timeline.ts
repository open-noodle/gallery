import type { FilterState } from '#lib/components/filter-panel/filter-panel.ts';
import type { TimelineManager } from '#lib/managers/timeline-manager/timeline-manager.svelte.ts';
import { filterStateToSearchTerms } from '#lib/utils/filter-search-terms.ts';
import { buildPersonFilterConfig, isSamePerson, type PersonFilterScope } from '#lib/utils/person-filter-config.ts';
import { buildPhotosTimelineOptions } from '#lib/utils/photos-filter-options.ts';
import { buildSpaceTimelineOptions, handleSpaceRemoveFilter } from '#lib/utils/space-filter-options.ts';
import { AssetVisibility, type PersonResponseDto } from '@immich/sdk';
import { omit } from 'lodash-es';
import { hydrateAlbumFilters } from './album-timeline.ts';
import { FilteredTimelineController } from './filtered-timeline-controller.svelte';
import { spaceSearchTerms } from './space-timeline.ts';

const withPerson = (filters: FilterState, personId: string): FilterState => ({
  ...filters,
  personIds: [personId, ...filters.personIds],
});

/**
The page's person is its scope, not a filter: a `?people=` naming them is ignored, so they never count as an
active filter. An album filter is dropped as on the album page: the panel has no control to undo it.
*/
const hydratePersonFilters = (url: URL, personId: string): FilterState => {
  const filters = hydrateAlbumFilters(url);
  return { ...filters, personIds: filters.personIds.filter((id) => !isSamePerson(id, personId)) };
};

type PersonTimelineOptions = {
  getPerson: () => Pick<PersonResponseDto, 'id' | 'filterId'>;
  getTimelineManager: () => TimelineManager | undefined;
};

/** `/people/<id>`: one person's photos in my timeline, my partners' and the spaces I show on it. */
export const createPersonTimeline = ({ getPerson, getTimelineManager }: PersonTimelineOptions) => {
  const getFilterId = () => getPerson().filterId ?? getPerson().id;
  const scope = (): PersonFilterScope => ({ personId: getFilterId() });

  return new FilteredTimelineController({
    name: 'person',
    entityKey: getFilterId,
    getTimelineManager,
    urlMode: 'filter-state',
    hydrate: (url) => hydratePersonFilters(url, getFilterId()),
    scope: () => ({ withSharedSpaces: true }),
    // No `userId`: the server owns this page's scope, which also reaches photos shared through an album.
    // `isPersonPage`: the person's page also lists the photos hidden from the timeline (#1464).
    timelineOptions: (filters) => ({
      ...omit(buildPhotosTimelineOptions(withPerson(filters, getFilterId()), ''), ['userId', 'withStacked']),
      isPersonPage: true,
    }),
    browseConfig: () => buildPersonFilterConfig(scope()),
    collectTerms: (filters) => ({
      ...filterStateToSearchTerms(withPerson(filters, getFilterId())),
      visibility: AssetVisibility.Timeline,
      withSharedSpaces: true,
    }),
  });
};

type SpacePersonTimelineOptions = {
  getSpaceId: () => string;
  getPersonId: () => string;
  getTimelineManager: () => TimelineManager | undefined;
};

/** `/spaces/<sid>/people/<id>`: one of a space's people, in that space; people are keyed by their space id. */
export const createSpacePersonTimeline = ({
  getSpaceId,
  getPersonId,
  getTimelineManager,
}: SpacePersonTimelineOptions) =>
  new FilteredTimelineController({
    name: 'space-person',
    entityKey: () => `${getSpaceId()}:${getPersonId()}`,
    getTimelineManager,
    urlMode: 'filter-state',
    hydrate: (url) => hydratePersonFilters(url, getPersonId()),
    scope: () => ({ spaceId: getSpaceId() }),
    // `spacePersonIds` for everybody: the server ignores a lone `spacePersonId` once the list is set.
    timelineOptions: (filters) => buildSpaceTimelineOptions(getSpaceId(), withPerson(filters, getPersonId())),
    browseConfig: () => buildPersonFilterConfig({ personId: getPersonId(), spaceId: getSpaceId() }),
    collectTerms: (filters) => spaceSearchTerms(getSpaceId(), withPerson(filters, getPersonId())),
    removeFilter: handleSpaceRemoveFilter,
  });
