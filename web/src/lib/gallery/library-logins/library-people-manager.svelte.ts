import { authManager } from '#lib/managers/auth-manager.svelte.ts';
import { eventManager } from '#lib/managers/event-manager.svelte.ts';
import { getLibraryPeople, type LibraryPeopleResponseDto } from '@immich/sdk';

/**
Who works in the library this account works in (specs/2026-12-27-library-logins-design.md). `people` is empty when only
its owner does, and against an older server, so everything built on it stays hidden.
*/
class LibraryPeopleManager {
  #response = $state.raw<LibraryPeopleResponseDto>();

  people = $derived(this.#response?.people ?? []);
  loginId = $derived(this.#response?.loginId);
  /** This account works in the library of someone else, whose locked folder and partners stay out of reach. */
  isLogin = $derived(!!this.#response && this.#response.loginId !== this.#response.ownerId);

  constructor() {
    eventManager.on({
      AuthUserLoaded: () => void this.load(),
      AuthLogout: () => (this.#response = undefined),
    });
    if (authManager.authenticated) {
      void this.load();
    }
  }

  async load() {
    try {
      this.#response = await getLibraryPeople();
    } catch {
      this.#response = undefined;
    }
  }

  getName(id: string) {
    return this.people.find((user) => user.id === id)?.name;
  }
}

export const libraryPeopleManager = new LibraryPeopleManager();
