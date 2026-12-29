import { redirectToSurvivor } from '#lib/gallery/people/merged-people.ts';
import { Route } from '#lib/route.ts';
import { getPerson, getSpacePerson, getSpacePersonStatistics, isHttpError, type PersonResponseDto } from '@immich/sdk';
import { error } from '@sveltejs/kit';

/**
A person merged away in this tab leads to who they became. Otherwise, the server answers the same for a person who is hidden, unpublished or does not exist, so the page does too (#1317).
Any other failure stays a real error.
*/
const orUnavailable = async <T>(id: string, url: URL, load: () => Promise<T>): Promise<T> => {
  try {
    return await load();
  } catch (error_) {
    if (isHttpError(error_) && (error_.status === 400 || error_.status === 404)) {
      redirectToSurvivor(id, url);
      error(404, 'Person unavailable');
    }
    throw error_;
  }
};

export const getPersonOrUnavailable = (id: string, url: URL) => orUnavailable(id, url, () => getPerson({ id }));

/** `space` is what else the page loads: when that fails, the space is the problem and not the person. */
export const getSpacePersonOrUnavailable = async <T>(
  { spaceId, personId }: { spaceId: string; personId: string },
  url: URL,
  space: Promise<T>,
) => {
  const person = orUnavailable(personId, url, async () => {
    try {
      return await Promise.all([
        getSpacePerson({ id: spaceId, personId }),
        getSpacePersonStatistics({ id: spaceId, personId }),
      ]);
    } catch (error_) {
      await space;
      throw error_;
    }
  });
  return Promise.all([space, person]);
};

/**
Another account's person, opened by their own id, belongs on the space's page for them. It shows the space's photos
even for a member who keeps that space off their timeline (#1317).
*/
export const spacePersonRouteFor = (person: PersonResponseDto, url: URL, assetId?: string) => {
  const profile = person.primaryProfile;
  if (profile?.type !== 'space-person' || !profile.spaceId || profile.id === person.id) {
    return;
  }
  const photo = assetId ? `/photos/${assetId}` : '';
  return `${Route.viewSpacePerson(profile.spaceId, profile.id)}${photo}${url.search}`;
};
