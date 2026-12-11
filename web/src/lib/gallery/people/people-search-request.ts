import { queryClient } from '#lib/queries/client.ts';
import { searchPersonQuery } from '#lib/queries/search.query.ts';
import { searchPerson, type PersonResponseDto } from '@immich/sdk';

/**
Request handling for the people name search (`PeopleSearch`) and the rename lookup on the person page (#1366).
Design: specs/2026-12-01-people-search-web-design.md.
*/

/** Pause after the last keystroke before the search goes to the server. */
export const peopleSearchDebounceMs = 250;

/**
The most rows `GET /search/person` returns: `searchAccessiblePeople` (with shared spaces) pages 50, the owner-only
`PersonRepository.getByName` 100.
*/
export const peopleSearchServerLimit = (withSharedSpaces: boolean) => (withSharedSpaces ? 50 : 100);

/**
A response is the complete match set only when it is shorter than the server's page. A full page may have more
matches behind it, so the caller must not narrow a growing query locally then.
*/
export const isPeopleSearchComplete = (rowCount: number, withSharedSpaces: boolean) =>
  rowCount < peopleSearchServerLimit(withSharedSpaces);

/**
Upstream's `searchPersonQuery` for a search field. It waits `peopleSearchDebounceMs` (unless `immediate`), then asks
the server. A caller replacing the request aborts `signal` and cancels the query (`PeopleSearch.cancelPreviousRequest`).

Once `signal` aborts, the returned promise never settles: a call that a newer keystroke replaced writes no stale
result and runs none of the caller's `catch` or `finally`, which by then belong to the newer call. A caller that aborts
without starting a new call clears its own spinner (`PeopleSearch.cancelPreviousRequest`).
*/
export const searchPersonAfterPause = (
  dto: { name: string; withSharedSpaces?: boolean },
  options: { signal?: AbortSignal; immediate?: boolean },
): Promise<PersonResponseDto[]> =>
  new Promise((resolve, reject) => {
    const { signal } = options;
    const send = async () => {
      if (signal?.aborted) {
        return;
      }
      try {
        const people = await queryClient.query(
          searchPersonQuery({ name: dto.name, ...(dto.withSharedSpaces && { withSharedSpaces: true }) }),
        );
        if (!signal?.aborted) {
          resolve(people);
        }
      } catch (error) {
        if (!signal?.aborted) {
          reject(error);
        }
      }
    };

    if (options.immediate) {
      void send();
      return;
    }
    const timer = setTimeout(() => void send(), peopleSearchDebounceMs);
    signal?.addEventListener('abort', () => clearTimeout(timer), { once: true });
  });

/**
The people a rename may merge with. The lookup only offers a merge: when it fails, the rename must still be saved, so
the error is logged and the caller continues with no candidates instead of dropping the name.
*/
export const findPeopleNamed = async (name: string): Promise<PersonResponseDto[]> => {
  try {
    return await searchPerson({ name, withHidden: true, withSharedSpaces: true });
  } catch (error) {
    console.error('People lookup for the rename failed, saving the name without a merge check:', error);
    return [];
  }
};
