import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { render } from 'vitest-browser-svelte';
import { page } from 'vitest/browser';
import GetAppPage from './GetAppPage.svelte';

const DESKTOP = 'Mozilla/5.0 (X11; Linux x86_64) Chrome/140';
const IPHONE = 'Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X)';
const ANDROID = 'Mozilla/5.0 (Linux; Android 16; Pixel 10) Chrome/140 Mobile';
const APP_STORE = 'https://apps.apple.com/us/app/noodle-gallery/id6761776289';
const GOOGLE_PLAY = 'https://play.google.com/store/apps/details?id=de.opennoodle.gallery';

const appStore = () => page.getByRole('link', { name: 'App Store' });
const googlePlay = () => page.getByRole('link', { name: 'Google Play' });

const track = vi.fn();
const redirect = vi.fn();
const visit = (userAgent: string, fromQr = true) => {
  vi.spyOn(navigator, 'userAgent', 'get').mockReturnValue(userAgent);
  return render(GetAppPage, { fromQr, redirect });
};

describe('GetAppPage', () => {
  beforeEach(() => {
    sessionStorage.clear();
    track.mockReset().mockResolvedValue(undefined);
    redirect.mockReset();
    vi.stubGlobal('umami', { track });
  });
  afterEach(() => {
    vi.restoreAllMocks();
    vi.unstubAllGlobals();
  });

  it.each([
    ['an iPhone', IPHONE, 'ios', APP_STORE, 'App Store opened'],
    ['an Android phone', ANDROID, 'android', GOOGLE_PLAY, 'Google Play opened'],
  ])('sends %s straight to its store, after both events', async (_, userAgent, device, url, opened) => {
    redirect.mockImplementation(() => expect(track).toHaveBeenCalledTimes(2));
    await visit(userAgent);
    await expect.poll(() => redirect.mock.calls).toEqual([[url]]);
    expect(track.mock.calls).toEqual([
      ['App QR scanned', { device }],
      [opened, { from: 'qr' }],
    ]);
  });

  it('shows both stores on any other device, without redirecting', async () => {
    await visit(DESKTOP);
    await expect.element(appStore()).toHaveAttribute('href', APP_STORE);
    await expect.element(googlePlay()).toHaveAttribute('href', GOOGLE_PLAY);
    await expect.poll(() => track.mock.calls).toEqual([['App QR scanned', { device: 'other' }]]);
    expect(redirect).not.toHaveBeenCalled();
  });

  it('keeps the store link on the page for whoever comes back, and does not send them away again', async () => {
    const first = await visit(IPHONE);
    await expect.poll(() => redirect.mock.calls.length).toBe(1);
    await first.unmount();
    await visit(IPHONE);
    await expect.element(appStore()).toBeVisible();
    await new Promise((resolve) => setTimeout(resolve, 100));
    expect(redirect).toHaveBeenCalledOnce();
    expect(track).toHaveBeenCalledTimes(2);
  });

  it('counts no scan when the page was not opened from the code', async () => {
    await visit(IPHONE, false);
    await expect.poll(() => redirect.mock.calls.length).toBe(1);
    expect(track.mock.calls).toEqual([['App Store opened', { from: 'link' }]]);
  });

  it('counts a click on a store', async () => {
    await visit(DESKTOP);
    document.addEventListener('click', (event) => event.preventDefault(), { once: true });
    await googlePlay().click();
    await expect.poll(() => track.mock.calls.at(-1)).toEqual(['Google Play opened', { from: 'qr' }]);
  });
});
