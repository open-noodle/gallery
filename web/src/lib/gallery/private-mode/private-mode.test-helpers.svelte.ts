import type { PrivateModeResponseDto } from '@immich/sdk';
import { SvelteMap } from 'svelte/reactivity';

export const privateModeState = (overrides: Partial<PrivateModeResponseDto> = {}): PrivateModeResponseDto => ({
  enabled: true,
  hasPinCode: true,
  maxUnlockMinutes: null,
  privateCount: 0,
  unlockMinutes: 15,
  unlocked: false,
  unlockedUntil: null,
  ...overrides,
});

/** A stand-in for the `privateMode` manager, for components that only read it and call its actions. */
export class FakePrivateMode {
  state = $state<PrivateModeResponseDto | undefined>();
  unlocked = $state(false);
  showControls = $state(true);
  remainingMinutes = $state<number | undefined>();
  fraction = $state(1);
  readonly overrides = new SvelteMap<string, boolean>();

  load = vi.fn(() => Promise.resolve());
  lock = vi.fn(() => Promise.resolve());
  unlock = vi.fn<(pinCode: string) => Promise<void>>(() => Promise.resolve());
  update = vi.fn<(dto: unknown) => Promise<void>>(() => Promise.resolve());
  release = vi.fn<(to: unknown) => Promise<void>>(() => Promise.resolve());
  refresh = vi.fn(() => Promise.resolve());
  reloadViews = vi.fn();
  onViewChange = vi.fn<(listener: () => void) => () => void>(() => () => {});

  get enabled() {
    return this.state?.enabled === true;
  }

  get available() {
    return this.state !== undefined;
  }

  isPrivate(asset: { id: string; isPrivate?: boolean }) {
    return this.overrides.get(asset.id) ?? asset.isPrivate === true;
  }

  reset(state?: PrivateModeResponseDto) {
    this.state = state;
    this.unlocked = state?.unlocked ?? false;
    this.showControls = state?.enabled ?? false;
    this.remainingMinutes = undefined;
    this.fraction = 1;
    this.overrides.clear();
    for (const fn of [this.load, this.lock, this.unlock, this.update, this.release, this.refresh, this.reloadViews]) {
      fn.mockClear();
    }
  }
}
