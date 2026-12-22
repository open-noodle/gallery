import {
  getSupporterState,
  redeemSupporterKey,
  supporterNotNow,
  supporterOpened,
  type SupporterStateResponseDto,
} from '@immich/sdk';

// The supporter corner's state for the signed-in member (specs/2026-12-21-supporter-program-design.md, "API").
// A server without the programme, or with it switched off, answers 404: the corner then shows nothing.
class SupporterManager {
  state = $state<SupporterStateResponseDto | null>(null);
  #loading: Promise<void> | null = null;

  load(force = false) {
    if (!this.#loading || force) {
      this.#loading = getSupporterState()
        .then((state) => {
          this.state = state;
        })
        .catch(() => {
          this.state = null;
        });
    }
    return this.#loading;
  }

  /** Returns the new state, or null when the key is not valid. */
  async redeem(key: string) {
    try {
      this.state = await redeemSupporterKey({ supporterKeyDto: { key } });
      return this.state;
    } catch {
      return null;
    }
  }

  async notNow() {
    await supporterNotNow().catch(() => {});
    await this.load(true);
  }

  async opened() {
    await supporterOpened().catch(() => {});
    await this.load(true);
  }

  reset() {
    this.state = null;
    this.#loading = null;
  }
}

export const supporterManager = new SupporterManager();
