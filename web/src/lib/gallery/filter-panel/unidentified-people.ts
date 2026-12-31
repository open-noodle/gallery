import { Route } from '#lib/route.ts';

/**
"Unidentified people": the photos and videos with at least one face the viewer has no name for
(specs/2026-12-26-unidentified-people-filter-design.md). The server decides which those are; the web app only offers
the choice and forwards it. Only `true` is ever sent: the opposite is not offered.
*/
export const UNIDENTIFIED_PEOPLE_URL_PARAM = 'unidentified';

/** The request value: `true` when selected, or `undefined`. */
export const unidentifiedPeopleParam = (selected: boolean | undefined): true | undefined =>
  selected === true || undefined;

/** Set `hasUnidentifiedPeople` on a request payload when it is selected. */
export function applyUnidentifiedPeople(base: Record<string, unknown>, selected: boolean | undefined): void {
  if (selected === true) {
    base.hasUnidentifiedPeople = true;
  }
}

export function encodeUnidentifiedPeopleParam(params: URLSearchParams, selected: boolean | undefined): void {
  if (selected === true) {
    params.set(UNIDENTIFIED_PEOPLE_URL_PARAM, 'true');
  }
}

export const decodeUnidentifiedPeopleParam = (url: URL): true | undefined =>
  unidentifiedPeopleParam(url.searchParams.get(UNIDENTIFIED_PEOPLE_URL_PARAM) === 'true');

/** The Photos page with the filter on, for a link from elsewhere. */
export const unidentifiedPeoplePhotosHref = () => `${Route.photos()}?${UNIDENTIFIED_PEOPLE_URL_PARAM}=true`;
