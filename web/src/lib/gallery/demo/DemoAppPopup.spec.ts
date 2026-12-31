import { authManager } from '#lib/managers/auth-manager.svelte.ts';
import { factory } from '#test/unit/factories.ts';
import { resetAuth } from '#test/unit/gallery-auth.ts';
import QRCode from 'qrcode';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { render } from 'vitest-browser-svelte';
import { page } from 'vitest/browser';
import DemoAppPopup from './DemoAppPopup.svelte';

const DESKTOP = 'Mozilla/5.0 (X11; Linux x86_64) Chrome/140';
const IPHONE = 'Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X)';
const ANDROID = 'Mozilla/5.0 (Linux; Android 16; Pixel 10) Chrome/140 Mobile';

const { pageState } = vi.hoisted(() => ({
  pageState: { url: new URL('https://demo.example.com/photos'), params: {}, route: { id: '/(user)/photos' } },
}));
vi.mock('@immich/ui', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@immich/ui')>();
  return { ...actual, IconButton: actual.Button };
});
vi.mock('$app/state', async () => ({ ...(await import('#test/unit/mocks/app-state.svelte.ts')), page: pageState }));

const popup = () => page.getByRole('region', { name: 'demo_app_popup_title' });
const appStore = () => page.getByRole('link', { name: 'App Store' });
const googlePlay = () => page.getByRole('link', { name: 'Google Play' });
const qr = () => page.getByRole('img', { name: 'demo_app_popup_scan' });

const visit = (userAgent: string) => {
  vi.spyOn(navigator, 'userAgent', 'get').mockReturnValue(userAgent);
  return render(DemoAppPopup, { delay: 0 });
};

describe('DemoAppPopup', () => {
  beforeEach(() => {
    localStorage.clear();
    authManager.setUser(factory.user());
    authManager.setPreferences(factory.preferences());
    authManager.isDemo = true;
  });

  afterEach(() => {
    vi.restoreAllMocks();
    authManager.isDemo = false;
    resetAuth();
  });

  it('offers both stores and a QR code on a computer', async () => {
    await visit(DESKTOP);
    await expect.element(popup()).toBeVisible();
    await expect
      .element(appStore())
      .toHaveAttribute('href', 'https://apps.apple.com/us/app/noodle-gallery/id6761776289');
    await expect
      .element(googlePlay())
      .toHaveAttribute('href', 'https://play.google.com/store/apps/details?id=de.opennoodle.gallery');
    await expect.element(qr()).toBeVisible();
  });

  it('offers only the App Store on an iPhone', async () => {
    await visit(IPHONE);
    await expect.element(appStore()).toBeVisible();
    await expect.element(googlePlay()).not.toBeInTheDocument();
    await expect.element(qr()).not.toBeInTheDocument();
  });

  it('offers only Google Play on Android', async () => {
    await visit(ANDROID);
    await expect.element(googlePlay()).toBeVisible();
    await expect.element(appStore()).not.toBeInTheDocument();
    await expect.element(qr()).not.toBeInTheDocument();
  });

  it('stays away once dismissed', async () => {
    const first = await visit(DESKTOP);
    await page.getByRole('button', { name: 'demo_app_popup_dismiss' }).click();
    await expect.element(popup()).not.toBeInTheDocument();
    await first.unmount();

    await visit(DESKTOP);
    await new Promise((resolve) => setTimeout(resolve, 50));
    await expect.element(popup()).not.toBeInTheDocument();
  });

  it('never shows outside the demo', async () => {
    authManager.isDemo = false;
    await visit(DESKTOP);
    await new Promise((resolve) => setTimeout(resolve, 50));
    await expect.element(popup()).not.toBeInTheDocument();
  });

  it('counts which store was clicked', async () => {
    const track = vi.fn().mockResolvedValue(undefined);
    vi.stubGlobal('umami', { track });
    await visit(DESKTOP);
    for (const link of [appStore(), googlePlay()]) {
      document.addEventListener('click', (event) => event.preventDefault(), { once: true });
      await link.click();
    }
    await expect
      .poll(() => track.mock.calls)
      .toEqual([
        ['App Store opened', { from: 'popup' }],
        ['Google Play opened', { from: 'popup' }],
      ]);
    vi.unstubAllGlobals();
  });

  it('puts the public app page in the QR code', async () => {
    const toDataURL = vi.spyOn(QRCode, 'toDataURL');
    await visit(DESKTOP);
    await expect.element(qr()).toBeVisible();
    expect(toDataURL.mock.calls[0][0]).toBe('https://demo.example.com/get-app?from=qr');
  });

  it('waits before showing', async () => {
    vi.spyOn(navigator, 'userAgent', 'get').mockReturnValue(DESKTOP);
    await render(DemoAppPopup, { delay: 300 });
    await expect.element(popup()).not.toBeInTheDocument();
    await expect.element(popup()).toBeVisible();
  });
});
