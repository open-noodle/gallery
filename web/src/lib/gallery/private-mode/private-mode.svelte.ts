import { getPrivateModeQuery, privateModeQueryKey } from '#lib/gallery/private-mode/private-mode.query.ts';
import { assetMultiSelectManager } from '#lib/managers/asset-multi-select-manager.svelte.ts';
import { authManager } from '#lib/managers/auth-manager.svelte.ts';
import { queryClient } from '#lib/queries/client.ts';
import { QueryKeys } from '#lib/queries/query-keys.ts';
import {
  getAssetInfo,
  lockPrivateMode,
  releasePrivatePhotos,
  unlockPrivateMode,
  updatePrivateMode,
  type AuthStatusResponseDto,
  type PrivateModeReleaseTarget,
  type PrivateModeResponseDto,
  type PrivateModeUpdateDto,
} from '@immich/sdk';
import { QueryObserver, hashKey } from '@tanstack/svelte-query';
import { noop } from 'lodash-es';
import { SvelteMap } from 'svelte/reactivity';
import { invalidateAll } from '$app/navigation';

/** The unlock lengths the settings offer, in minutes; null is "until I lock". */
export const PRIVATE_MODE_UNLOCK_CHOICES = [5, 15, 60, null] as const;

/** Whether an unlock length is allowed under the admin's cap (null cap: every choice). */
export const isUnlockChoiceAllowed = (minutes: number | null, maxUnlockMinutes: number | null) =>
  maxUnlockMinutes === null || (minutes !== null && minutes <= maxUnlockMinutes);

/** How long an unlock lasts, as the server grants it: the user's choice, no longer than the admin's cap. */
export const effectiveUnlockMinutes = (minutes: number | null, maxUnlockMinutes: number | null) => {
  if (maxUnlockMinutes === null) {
    return minutes;
  }
  return minutes === null ? maxUnlockMinutes : Math.min(minutes, maxUnlockMinutes);
};

type PrivateAsset = { id: string; isPrivate?: boolean };

const privateModeHash = hashKey(privateModeQueryKey);
const authStatusHash = hashKey(QueryKeys.authStatus());

/**
The web's view of private mode: the user's setting, this session's unlock and its countdown. It reads
`GET /private-mode` through the query cache, so a mutation, a refetch after a resource event from another tab, or an
auth status that disagrees all land here. A server without private mode answers 404: `available` stays false and
every control stays hidden (rule 6).

When what the session may see changes (unlock, lock, or the countdown running out, which the server does not announce),
the timelines reload through `onViewChange`, every other query is refetched, the page's route data is loaded again
(`invalidateAll`), and an open private photo is closed.
*/
class PrivateModeManager {
  #state = $state.raw<PrivateModeResponseDto | undefined>();
  #now = $state(Date.now());
  #timer: ReturnType<typeof setInterval> | undefined;
  #expiredFor: string | null = null;
  #lastUnlocked: boolean | undefined;
  #totalFor: string | null = null;
  #totalMs = 0;
  #unsubscribe: (() => void) | undefined;
  #listeners = new Set<() => void>();
  #viewVersion = $state(0);

  /** Marks made in this tab since the views last loaded; the loaded assets carry the rest. */
  readonly overrides = new SvelteMap<string, boolean>();

  constructor() {
    queryClient.getQueryCache().subscribe((event) => {
      const { queryHash } = event.query;
      if (queryHash === privateModeHash) {
        if (event.type === 'removed') {
          // Signed out: start again on the next load.
          this.#unsubscribe?.();
          this.#unsubscribe = undefined;
          this.overrides.clear();
          this.#setState(undefined);
        } else if (event.type === 'updated' && event.action.type === 'success') {
          this.#setState(event.query.state.data as PrivateModeResponseDto | undefined);
        }
        return;
      }
      if (queryHash === authStatusHash && event.type === 'updated' && event.action.type === 'success') {
        this.#onAuthStatus(event.query.state.data as AuthStatusResponseDto | undefined);
      }
    });
  }

  get state() {
    return this.#state;
  }

  /** The server offers private mode (the field set is there). */
  get available() {
    return this.#state !== undefined;
  }

  get enabled() {
    return this.#state?.enabled === true;
  }

  /** When the unlock ends; undefined while locked or unlocked until locked. */
  get until() {
    const until = this.#state?.unlockedUntil;
    return until ? new Date(until) : undefined;
  }

  get unlocked() {
    if (!this.#state?.unlocked) {
      return false;
    }
    const until = this.until;
    return until === undefined || this.#now < until.getTime();
  }

  /** Milliseconds left of the unlock; undefined while locked or unlocked until locked. */
  get remainingMs() {
    const until = this.until;
    if (!this.unlocked || until === undefined) {
      return undefined;
    }
    return Math.max(0, until.getTime() - this.#now);
  }

  /** Whole minutes left, rounded up; undefined while locked or unlocked until locked. */
  get remainingMinutes() {
    const remaining = this.remainingMs;
    return remaining === undefined ? undefined : Math.max(1, Math.ceil(remaining / 60_000));
  }

  /** How much of the unlock is left, 1 (full) to 0; 1 while unlocked until locked. */
  get fraction() {
    const remaining = this.remainingMs;
    if (remaining === undefined) {
      return this.unlocked ? 1 : 0;
    }
    return this.#totalMs > 0 ? Math.min(1, remaining / this.#totalMs) : 1;
  }

  /** The private-mode controls are shown: the server offers it, the user turned it on, and this is their own session. */
  get showControls() {
    return this.enabled && authManager.authenticated && !authManager.isSharedLink;
  }

  isPrivate(asset: PrivateAsset) {
    return this.overrides.get(asset.id) ?? asset.isPrivate === true;
  }

  /**
  Starts following the state, once: an observer keeps the query active, so the resource events of the other tabs and
  `refresh` refetch it. Every piece that shows private mode calls it, since pages without the top bar (an album, a
  person) have no lock ring to start it; later calls do nothing. Quiet on an older server (404) or a shared link, and
  a failed refetch keeps the state it had.
  */
  load() {
    if (this.#unsubscribe || !authManager.authenticated || authManager.isSharedLink) {
      return;
    }
    this.#unsubscribe = new QueryObserver(queryClient, getPrivateModeQuery()).subscribe(noop);
  }

  /** Goes up whenever what this session may see changes: a `{#key}` on it mounts a view again. */
  get viewVersion() {
    return this.#viewVersion;
  }

  /** Runs `listener` whenever what this session may see changes. Returns the unsubscribe. */
  onViewChange(listener: () => void) {
    this.#listeners.add(listener);
    return () => void this.#listeners.delete(listener);
  }

  async unlock(pinCode: string) {
    await this.#store(await unlockPrivateMode({ privateModeUnlockDto: { pinCode } }));
  }

  async lock() {
    await this.#store(await lockPrivateMode());
  }

  async update(privateModeUpdateDto: PrivateModeUpdateDto) {
    await this.#store(await updatePrivateMode({ privateModeUpdateDto }));
  }

  async release(to: PrivateModeReleaseTarget) {
    await this.#store(await releasePrivatePhotos({ privateModeReleaseDto: { to } }));
    this.reloadViews();
  }

  /** Refetches the state, e.g. after marking changed the count. */
  refresh() {
    return queryClient.invalidateQueries({ queryKey: privateModeQueryKey });
  }

  /** Reloads every view without a change of lock, e.g. after an undo brought photos back. */
  reloadViews() {
    this.overrides.clear();
    this.#viewVersion++;
    for (const listener of this.#listeners) {
      listener();
    }
    void queryClient.invalidateQueries({
      predicate: ({ queryHash }) => queryHash !== privateModeHash && queryHash !== authStatusHash,
    });
    // Pages built from their route's `load` (the People page, an album, a person) read again too.
    void invalidateAll();
  }

  async #store(state: PrivateModeResponseDto) {
    // A refetch started before this answer would otherwise land after it, with the state from before.
    await queryClient.cancelQueries({ queryKey: privateModeQueryKey });
    queryClient.setQueryData(privateModeQueryKey, state);
  }

  /**
  The countdown follows `privateUnlockedUntil`, re-read after each status fetch. Only `privateUnlocked: true` is an
  unlock; absent is locked (and is how a server without private mode reads, which has no state here anyway).
  */
  #onAuthStatus(status: AuthStatusResponseDto | undefined) {
    if (!this.#state || !status) {
      return;
    }
    const unlocked = status.privateUnlocked === true;
    const until = unlocked ? (status.privateUnlockedUntil ?? null) : null;
    if (unlocked !== this.#state.unlocked || (unlocked && until !== this.#state.unlockedUntil)) {
      void this.refresh();
    }
  }

  #setState(state: PrivateModeResponseDto | undefined) {
    if (state === this.#state) {
      return;
    }
    this.#state = state;
    this.#now = Date.now();
    this.#trackTotal();
    this.#syncTimer();
    this.#checkTransition();
  }

  /** The ring's full length: the setting at unlock time, or what was left when this tab first saw the unlock. */
  #trackTotal() {
    const until = this.#state?.unlocked ? this.#state.unlockedUntil : null;
    if (until === this.#totalFor) {
      return;
    }
    this.#totalFor = until;
    const remaining = until ? Math.max(0, new Date(until).getTime() - this.#now) : 0;
    const minutes = effectiveUnlockMinutes(this.#state?.unlockMinutes ?? null, this.#state?.maxUnlockMinutes ?? null);
    this.#totalMs = Math.max(remaining, minutes ? minutes * 60_000 : 0);
  }

  #syncTimer() {
    const counting = this.#state?.unlocked === true && !!this.#state.unlockedUntil;
    if (counting && !this.#timer) {
      this.#timer = setInterval(() => this.#tick(), 1000);
    } else if (!counting && this.#timer) {
      clearInterval(this.#timer);
      this.#timer = undefined;
    }
  }

  #tick() {
    this.#now = Date.now();
    const until = this.#state?.unlocked ? (this.#state.unlockedUntil ?? null) : null;
    if (until && !this.unlocked && this.#expiredFor !== until) {
      // Expired: the server sends nothing, so ask it, once per unlock.
      this.#expiredFor = until;
      clearInterval(this.#timer);
      this.#timer = undefined;
      void this.#expire(until);
    }
  }

  /**
  The countdown ran out on this browser's clock. A server that still counts the same unlock (this clock is ahead of
  the server's) is locked from here, so the photos leave the screen when the countdown said they would.
  */
  async #expire(until: string) {
    await this.refresh();
    if (this.#state?.unlocked && this.#state.unlockedUntil === until) {
      await this.lock();
    }
  }

  /**
  The views follow the server's answer, not the countdown: reloaded while the server still counts the unlock, they
  would bring the private photos back. A lock also ends the selection, which may hold private photos.
  */
  #checkTransition() {
    const previous = this.#lastUnlocked;
    const unlocked = this.#state?.unlocked;
    this.#lastUnlocked = unlocked;
    if (previous === undefined || unlocked === undefined || previous === unlocked) {
      return;
    }
    if (!unlocked) {
      assetMultiSelectManager.clear();
      void this.#closePrivateViewer(new Map(this.overrides));
    }
    this.reloadViews();
  }

  /** Closes the viewer on a photo the locked session may no longer see. */
  async #closePrivateViewer(overrides: ReadonlyMap<string, boolean>) {
    // Loaded here: TimelineManager imports this module, and the viewer's modules import TimelineManager.
    const { assetViewerManager } = await import('#lib/managers/asset-viewer-manager.svelte.ts');
    const asset = assetViewerManager.asset;
    if (!asset || !assetViewerManager.isViewing || !authManager.authenticated) {
      return;
    }
    if (asset.ownerId !== authManager.user.id) {
      return;
    }
    let hidden = overrides.get(asset.id) ?? asset.isPrivate === true;
    if (!hidden && asset.isPrivate === undefined) {
      // The response does not say (older payload): ask the server whether the photo is still there for us.
      hidden = await getAssetInfo({ id: asset.id })
        .then(() => false)
        .catch(() => true);
    }
    if (hidden && assetViewerManager.asset?.id === asset.id) {
      const { navigate } = await import('#lib/utils/navigation.ts');
      await navigate({ targetRoute: 'current', assetId: null });
    }
  }
}

export const privateMode = new PrivateModeManager();

/**
TimelineManager's hook: reload a loaded timeline when what the session may see changes. Returns the unsubscribe, which
the manager runs on destroy.
*/
export const reloadOnPrivateViewChange = (manager: { isInitialized: boolean }, reload: () => Promise<void>) =>
  privateMode.onViewChange(() => {
    if (manager.isInitialized) {
      void reload();
    }
  });
