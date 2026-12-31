import type { Platform } from '#lib/utils/open-in-app.ts';

declare global {
  // Set by the analytics script in app.html, unless it is blocked or still loading.
  var umami: { track: (name: string, data?: Record<string, string>) => Promise<unknown> } | undefined;
}

export const STORES: Record<Platform, { name: string; url: string }> = {
  ios: { name: 'App Store', url: 'https://apps.apple.com/us/app/noodle-gallery/id6761776289' },
  android: { name: 'Google Play', url: 'https://play.google.com/store/apps/details?id=de.opennoodle.gallery' },
};

const GIVE_UP_MS = 1500;
const POLL_MS = 50;

const send = async (name: string, data: Record<string, string>) => {
  const giveUpAt = Date.now() + GIVE_UP_MS;
  while (!globalThis.umami && Date.now() < giveUpAt) {
    await new Promise((resolve) => setTimeout(resolve, POLL_MS));
  }
  await globalThis.umami?.track(name, data);
};

/** Resolves once the event is received, or after 1.5 seconds: a blocked or slow tracker must not hold a visitor up. */
export const trackAppEvent = async (name: string, data: Record<string, string>): Promise<void> => {
  const timeout = new Promise<void>((resolve) => setTimeout(resolve, GIVE_UP_MS));
  await Promise.race([send(name, data).catch(() => {}), timeout]);
};

export const trackStoreOpened = (platform: Platform, from: 'popup' | 'qr' | 'link') =>
  trackAppEvent(`${STORES[platform].name} opened`, { from });
