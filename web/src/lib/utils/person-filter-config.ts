import {
  createFilterState,
  type FilterContext,
  type FilterPanelConfig,
  type FilterState,
} from '#lib/components/filter-panel/filter-panel.ts';
import { filterStateToSearchTerms } from '#lib/utils/filter-search-terms.ts';
import { buildMapFilterConfig } from '#lib/utils/map-filter-config.ts';
import { getPhotosPersonFilterThumbnailUrl } from '#lib/utils/photos-filter-options.ts';
import { AssetVisibility, SearchOptionsDimension, getSearchOptions } from '@immich/sdk';

export type PersonFilterScope = {
  /** The page's person: their filter token, or their space id inside a space. */
  personId: string;
  spaceId?: string;
};

/** One of my people is a bare id on their own page and a `person:` token in a list that spans spaces. */
export const isSamePerson = (a: string, b: string) => a.replace(/^person:/, '') === b.replace(/^person:/, '');

/**
Filter panel for one person's photos, in my library or in one space. Every list is the shared (map) panel's,
asked with the page's person added.

People come from `POST /search/options` instead: the shared endpoint ignores the people filter when it lists
people, so it would offer everybody, most of whom are in no photo with this person. The page's person is left out,
being in every photo: they are the selected one that no filter names, whichever of their profiles the list shows.
*/
export function buildPersonFilterConfig({ personId, spaceId }: PersonFilterScope): FilterPanelConfig {
  const shared = buildMapFilterConfig(spaceId);
  const withPerson = (personIds: string[] = []) => [personId, ...personIds];
  const inContext = (context?: FilterContext): FilterContext => ({
    ...context,
    personIds: withPerson(context?.personIds),
  });

  const getPeople = async (filters: FilterState) => {
    const { personIds, ...terms } = filterStateToSearchTerms({ ...filters, personIds: withPerson(filters.personIds) });
    const { people = [] } = await getSearchOptions({
      searchOptionsRequestDto: {
        ...terms,
        ...(spaceId
          ? { spaceId, spacePersonIds: personIds, withStacked: true }
          : { personIds, withSharedSpaces: true, withPartners: true, visibility: AssetVisibility.Timeline }),
        dimensions: [SearchOptionsDimension.People],
      },
    });
    return people
      .filter(
        ({ name, filterId, isSelected }) =>
          name &&
          !isSamePerson(filterId, personId) &&
          (!isSelected || filters.personIds.some((id) => isSamePerson(id, filterId))),
      )
      .map((person) => ({
        id: person.filterId,
        name: person.name,
        thumbnailUrl: getPhotosPersonFilterThumbnailUrl({ ...person, id: person.filterId }, spaceId),
      }));
  };

  const suggestionsProvider = async (filters: FilterState) => {
    const [suggestions, people] = await Promise.all([
      shared.suggestionsProvider!({ ...filters, personIds: withPerson(filters.personIds) }),
      getPeople(filters),
    ]);
    // Unnamed people are counted over the whole scope there, not over this person's photos.
    return { ...suggestions, people, hasUnnamedPeople: false };
  };

  return {
    sections: shared.sections,
    suggestionsProvider,
    baselineProvider: () => suggestionsProvider(createFilterState()),
    providers: {
      cities: (country, context) => shared.providers!.cities!(country, inContext(context)),
      cameraModels: (make, context) => shared.providers!.cameraModels!(make, inContext(context)),
    },
  };
}
