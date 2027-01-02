import TestWrapper from '#lib/components/TestWrapper.svelte';
import { sdkMock } from '#lib/gallery/__mocks__/sdk.mock.ts';
import { privateMode } from '#lib/gallery/private-mode/private-mode.svelte.ts';
import { privateModeState, type FakePrivateMode } from '#lib/gallery/private-mode/private-mode.test-helpers.svelte.ts';
import { assetMultiSelectManager } from '#lib/managers/asset-multi-select-manager.svelte.ts';
import { authManager } from '#lib/managers/auth-manager.svelte.ts';
import { queryClient } from '#lib/queries/client.ts';
import { Route } from '#lib/route.ts';
import { factory } from '#test/unit/factories.ts';
import { resetAuth } from '#test/unit/gallery-auth.ts';
import { modalManager } from '@immich/ui';
import type { Component } from 'svelte';
import type { Mock } from 'vitest';
import { render } from 'vitest-browser-svelte';
import { page } from 'vitest/browser';

// The settings page's "Show", the page it opens, the share notices and the menu items' `onMarked`
// (specs/2026-12-27-private-mode-design.md, "Web").

vi.mock('#lib/gallery/private-mode/private-mode.svelte.ts', async (importOriginal) => {
  const { FakePrivateMode } = await import('#lib/gallery/private-mode/private-mode.test-helpers.svelte.ts');
  return {
    ...(await importOriginal<typeof import('#lib/gallery/private-mode/private-mode.svelte.ts')>()),
    privateMode: new FakePrivateMode(),
  };
});

vi.mock('@immich/ui', async (importOriginal: () => Promise<typeof import('@immich/ui')>) => {
  const actual = await importOriginal();
  return { ...actual, modalManager: { ...actual.modalManager, show: vi.fn() } };
});

vi.mock('#lib/managers/accordion-manager.svelte.js', () => ({
  accordionManager: { isOpen: (key: string) => key === 'private-mode', open: vi.fn(), close: vi.fn() },
}));

vi.mock('#lib/components/layouts/UserPageLayout.svelte', async () => {
  const { default: MockComponent } = await import('#lib/components/spaces/mock-user-page-layout.test-wrapper.svelte');
  return { default: MockComponent };
});

vi.mock('#lib/components/timeline/Timeline.svelte', async () => {
  const { default: MockComponent } = await import('#lib/gallery/__mocks__/bindable-timeline.stub.svelte');
  return { default: MockComponent };
});

const setPrivate = vi.hoisted(() => vi.fn());
vi.mock('#lib/gallery/private-mode/mark-private.ts', () => ({ setPrivate, setAssetPrivate: vi.fn() }));

// Static imports would load the real modules before the mocks above register (see SharedLinkCreateModal.gallery.spec.ts).
const { default: PrivateModeSettings } = await import('./PrivateModeSettings.svelte');
const { default: PrivatePhotosPage } = await import('./PrivatePhotosPage.svelte');
const { default: PrivateShareNotice } = await import('./PrivateShareNotice.svelte');
const { default: PrivateMarkMenuItems } = await import('./PrivateMarkMenuItems.svelte');
const { default: PrivateModeUnlockModal } = await import('./PrivateModeUnlockModal.svelte');

const fake = privateMode as unknown as FakePrivateMode;
const show = vi.mocked(modalManager.show) as unknown as Mock<(...args: unknown[]) => Promise<unknown>>;
const mine = (overrides = {}) => factory.timelineAsset({ ownerId: 'me', ...overrides });

// The selection bar sits outside the page layout, so it needs the tooltip provider the app's root layout gives.
const renderUnlockedPage = () =>
  render(TestWrapper as Component<{ component: typeof PrivatePhotosPage; componentProps: { title: string } }>, {
    component: PrivatePhotosPage,
    componentProps: { title: 'private_photos' },
  });

beforeEach(() => {
  queryClient.clear();
  show.mockReset();
  setPrivate.mockReset();
  sdkMock.getAlbumPrivateCount.mockReset();
  sdkMock.getAuthStatus.mockResolvedValue({ ...factory.authStatus(), pinCode: true });
  authManager.setUser(factory.user({ id: 'me' }));
  authManager.setPreferences(factory.preferences());
});

afterEach(() => {
  assetMultiSelectManager.clear();
  resetAuth();
});

describe('settings: Show', () => {
  it('links the count of marked photos to the private photos page', async () => {
    fake.reset(privateModeState({ privateCount: 3 }));
    await render(PrivateModeSettings);

    const link = page.getByTestId('private-mode-show-marked');
    await expect.element(link).toHaveTextContent('private_mode_show_marked');
    expect(link.element().getAttribute('href')).toBe(Route.privatePhotos());
  });

  it('offers no Show when no photo is marked', async () => {
    fake.reset(privateModeState({ privateCount: 0 }));
    await render(PrivateModeSettings);

    await expect.element(page.getByTestId('private-mode-count')).toBeInTheDocument();
    expect(page.getByTestId('private-mode-show-marked').query()).not.toBeInTheDocument();
  });
});

describe('the private photos page', () => {
  it('while unlocked, shows the private photos and drops the ones unmarked there', async () => {
    fake.reset(privateModeState({ unlocked: true }));
    const secret = mine({ isPrivate: true });
    assetMultiSelectManager.selectAssets([secret]);
    setPrivate.mockResolvedValue([secret.id]);
    await renderUnlockedPage();

    await expect.element(page.getByTestId('timeline-options')).toMatchTextContent('"isPrivate":true');
    await page.getByRole('button', { name: 'menu' }).click();
    await page.getByRole('menuitem', { name: 'mark_as_not_private' }).click();

    await expect.element(page.getByTestId('timeline-removed-ids')).toHaveTextContent(secret.id);
  });

  it('keeps the photos marked private there', async () => {
    fake.reset(privateModeState({ unlocked: true }));
    const open = mine();
    assetMultiSelectManager.selectAssets([open]);
    setPrivate.mockResolvedValue([open.id]);
    await renderUnlockedPage();

    await page.getByRole('button', { name: 'menu' }).click();
    await page.getByRole('menuitem', { name: 'mark_as_private' }).click();

    await expect.poll(() => assetMultiSelectManager.selectionActive).toBe(false);
    expect(page.getByTestId('timeline-removed-ids').element().textContent).toBe('');
  });

  it('while locked, shows the count and offers the unlock instead of the photos', async () => {
    fake.reset(privateModeState({ privateCount: 3 }));
    await render(PrivatePhotosPage, { props: { title: 'private_photos' } });

    await expect.element(page.getByText('private_mode_marked_count', { exact: true })).toBeVisible();
    await page.getByTestId('private-photos-unlock').click();
    expect(show).toHaveBeenCalledWith(PrivateModeUnlockModal, {});
  });

  it('offers no unlock while private mode is off', async () => {
    fake.reset(privateModeState({ enabled: false }));
    await render(PrivatePhotosPage, { props: { title: 'private_photos' } });

    await expect.element(page.getByTestId('private-photos-locked')).toBeInTheDocument();
    expect(page.getByTestId('private-photos-unlock').query()).not.toBeInTheDocument();
  });
});

describe('share notices', () => {
  it('tells how many private photos an album link leaves out, from the server', async () => {
    fake.reset(privateModeState());
    sdkMock.getAlbumPrivateCount.mockResolvedValue({ privateCount: 2 });
    await render(PrivateShareNotice, { props: { albumId: 'album-1', kind: 'link' } });

    await expect.element(page.getByTestId('private-share-notice')).toHaveTextContent('shared_link_excludes_private');
    expect(sdkMock.getAlbumPrivateCount).toHaveBeenCalledWith({ id: 'album-1' });
  });

  it('uses the share-with-users wording for an album shared with users', async () => {
    fake.reset(privateModeState());
    sdkMock.getAlbumPrivateCount.mockResolvedValue({ privateCount: 1 });
    await render(PrivateShareNotice, { props: { albumId: 'album-1', kind: 'users' } });

    await expect.element(page.getByTestId('private-share-notice')).toHaveTextContent('album_share_excludes_private');
  });

  it('shows nothing when the album holds no private photo', async () => {
    fake.reset(privateModeState());
    sdkMock.getAlbumPrivateCount.mockResolvedValue({ privateCount: 0 });
    await render(PrivateShareNotice, { props: { albumId: 'album-1', kind: 'link' } });

    await expect.poll(() => sdkMock.getAlbumPrivateCount.mock.calls.length).toBe(1);
    expect(page.getByTestId('private-share-notice').query()).not.toBeInTheDocument();
  });

  it('does not ask the server while private mode is off', async () => {
    fake.reset(privateModeState({ enabled: false }));
    await render(PrivateShareNotice, { props: { albumId: 'album-1', kind: 'link' } });

    // The request would go out in the same turn as the load.
    await expect.poll(() => fake.load.mock.calls.length).toBeGreaterThan(0);
    expect(sdkMock.getAlbumPrivateCount).not.toHaveBeenCalled();
  });

  it('counts again once the private-mode state has loaded', async () => {
    fake.reset(undefined);
    sdkMock.getAlbumPrivateCount.mockResolvedValue({ privateCount: 2 });
    await render(PrivateShareNotice, { props: { albumId: 'album-1', kind: 'link' } });
    expect(sdkMock.getAlbumPrivateCount).not.toHaveBeenCalled();

    fake.state = privateModeState();
    fake.showControls = true;

    await expect.element(page.getByTestId('private-share-notice')).toBeInTheDocument();
  });

  it('counts the private photos of a selection on the client', async () => {
    fake.reset(privateModeState({ unlocked: true }));
    const [open, secret] = [mine(), mine({ isPrivate: true })];
    assetMultiSelectManager.selectAssets([open, secret]);
    await render(PrivateShareNotice, { props: { assetIds: [open.id, secret.id], kind: 'link' } });

    await expect
      .element(page.getByTestId('private-share-notice'))
      .toHaveTextContent('shared_link_excludes_private_selected');
    expect(sdkMock.getAlbumPrivateCount).not.toHaveBeenCalled();
  });

  it('shows nothing for a selection with no private photo', async () => {
    fake.reset(privateModeState({ unlocked: true }));
    const [open, secret] = [mine(), mine({ isPrivate: true })];
    assetMultiSelectManager.selectAssets([open, secret]);
    const { rerender } = await render(PrivateShareNotice, { props: { assetIds: [open.id, secret.id], kind: 'link' } });
    await expect.element(page.getByTestId('private-share-notice')).toBeInTheDocument();

    await rerender({ assetIds: [open.id] });

    await expect.element(page.getByTestId('private-share-notice')).not.toBeInTheDocument();
  });
});

describe('selection menu: onMarked', () => {
  it('reports the ids the server changed, so a page can drop unmarked photos', async () => {
    fake.reset(privateModeState({ unlocked: true }));
    const secret = mine({ isPrivate: true });
    assetMultiSelectManager.selectAssets([secret]);
    setPrivate.mockResolvedValue([secret.id]);
    const onMarked = vi.fn();
    await render(PrivateMarkMenuItems, { props: { onMarked } });

    await page.getByRole('menuitem', { name: 'mark_as_not_private' }).click();
    await expect.poll(() => onMarked.mock.calls).toEqual([[[secret.id], false]]);
  });

  it('reports nothing when the server changed nothing', async () => {
    fake.reset(privateModeState({ unlocked: true }));
    assetMultiSelectManager.selectAssets([mine({ isPrivate: true })]);
    setPrivate.mockResolvedValue([]);
    const onMarked = vi.fn();
    await render(PrivateMarkMenuItems, { props: { onMarked } });

    await page.getByRole('menuitem', { name: 'mark_as_not_private' }).click();
    await expect.poll(() => setPrivate.mock.calls.length).toBe(1);
    expect(onMarked).not.toHaveBeenCalled();
    // A failed mark keeps the selection, to try again.
    expect(assetMultiSelectManager.selectionActive).toBe(true);
  });
});
