/**
How long to wait before each new attempt. The first wait is over a second on purpose: a signed S3 address changes
once a second, so a later attempt gets a new one instead of whatever the browser kept for the old one.
*/
export const IMAGE_RETRY_DELAYS_MS = [1500, 4000];

/** Counts the automatic retries of one image, and drops a pending one when the image is no longer wanted. */
export class ImageRetry {
  attempt = $state(0);
  private timer: ReturnType<typeof setTimeout> | undefined;

  /** Runs `retry` after the next wait. Returns false when the retries are used up, so the caller shows the error. */
  schedule(retry?: () => void): boolean {
    if (this.attempt >= IMAGE_RETRY_DELAYS_MS.length) {
      return false;
    }
    clearTimeout(this.timer);
    this.timer = setTimeout(() => {
      this.attempt++;
      retry?.();
    }, IMAGE_RETRY_DELAYS_MS[this.attempt]);
    return true;
  }

  /** Forgets the attempts so far and any pending retry. */
  reset() {
    clearTimeout(this.timer);
    this.attempt = 0;
  }
}
