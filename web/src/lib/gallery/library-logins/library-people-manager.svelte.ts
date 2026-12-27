import { authManager } from '#lib/managers/auth-manager.svelte.ts';
import { eventManager } from '#lib/managers/event-manager.svelte.ts';
import { getLibraryPeople, type LibraryPeopleResponseDto, type UserAdminResponseDto } from '@immich/sdk';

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

  #login = $derived(this.isLogin ? this.people.find(({ id }) => id === this.loginId) : undefined);

  /**
  The account to show the own picture of. The server gives a login the id of the library, whose picture is the owner's,
  and leaves the path of its own picture out.
  */
  get me(): UserAdminResponseDto {
    const { user } = authManager;
    if (!this.#login) {
      return user;
    }
    const { id, profileImagePath, profileChangedAt } = this.#login;
    return { ...user, id, profileImagePath, profileChangedAt };
  }

  /** Settled once the answer for the signed-in account is in, for pages that depend on it when they open. */
  loaded = Promise.resolve();

  constructor() {
    const changedAt = $derived(authManager.authenticated ? authManager.user.profileChangedAt : undefined);
    const knownAt = $derived(this.#login?.profileChangedAt);
    $effect.root(() => {
      $effect(() => {
        if (changedAt && knownAt && changedAt !== knownAt) {
          void this.load();
        }
      });
    });
    eventManager.on({
      AuthUserLoaded: () => void this.load(),
      AuthLogout: () => (this.#response = undefined),
    });
    if (authManager.authenticated) {
      void this.load();
    }
  }

  load() {
    this.loaded = this.#load();
    return this.loaded;
  }

  async #load() {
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
