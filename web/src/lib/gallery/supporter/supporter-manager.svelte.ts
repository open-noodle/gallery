import {
  getSupporterState,
  isHttpError,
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

  /** 'invalid' when the server rejects the key (400); 'failed' for any other error, when trying again may work. */
  async redeem(key: string): Promise<SupporterStateResponseDto | 'invalid' | 'failed'> {
    try {
      this.state = await redeemSupporterKey({ supporterKeyDto: { key } });
      return this.state;
    } catch (error) {
      return isHttpError(error) && error.status === 400 ? 'invalid' : 'failed';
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
