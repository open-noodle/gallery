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
Keeps only the latest search alive. Each call waits for the pause (unless `immediate`), aborts the call before it, and
owns its own controller, so a slow earlier request can neither overwrite a newer result nor clear the newer request's
state when it settles.
*/
export class LatestPeopleSearch {
  private controller: AbortController | null = null;

  constructor(private readonly delayMs = peopleSearchDebounceMs) {}

  cancel() {
    this.controller?.abort();
    this.controller = null;
  }

  /** Resolves `{ value }` for the latest call, `undefined` for a call a newer one replaced. */
  async run<T>(
    fetch: (signal: AbortSignal) => Promise<T>,
    options: { immediate?: boolean } = {},
  ): Promise<{ value: T } | undefined> {
    this.cancel();
    const controller = new AbortController();
    this.controller = controller;

    try {
      if (!options.immediate && this.delayMs > 0) {
        await new Promise<void>((resolve) => {
          const timer = setTimeout(resolve, this.delayMs);
          controller.signal.addEventListener('abort', () => {
            clearTimeout(timer);
            resolve();
          });
        });
      }
      if (controller.signal.aborted) {
        return undefined;
      }

      const value = await fetch(controller.signal);
      return controller.signal.aborted ? undefined : { value };
    } catch (error) {
      if (controller.signal.aborted) {
        return undefined;
      }
      throw error;
    } finally {
      if (this.controller === controller) {
        this.controller = null;
      }
    }
  }
}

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
