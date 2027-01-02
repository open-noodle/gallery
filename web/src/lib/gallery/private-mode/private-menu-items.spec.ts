import { privateMode } from '#lib/gallery/private-mode/private-mode.svelte.ts';
import { privateModeState, type FakePrivateMode } from '#lib/gallery/private-mode/private-mode.test-helpers.svelte.ts';
import { assetMultiSelectManager } from '#lib/managers/asset-multi-select-manager.svelte.ts';
import { authManager } from '#lib/managers/auth-manager.svelte.ts';
import { factory } from '#test/unit/factories.ts';
import { resetAuth } from '#test/unit/gallery-auth.ts';
import { AssetVisibility } from '@immich/sdk';
import { render } from 'vitest-browser-svelte';
import { page } from 'vitest/browser';
import PrivateBadge from './PrivateBadge.svelte';
import PrivateDetailRow from './PrivateDetailRow.svelte';
import PrivateMarkMenuItems from './PrivateMarkMenuItems.svelte';
import PrivateViewerMenuItems from './PrivateViewerMenuItems.svelte';

vi.mock('#lib/gallery/private-mode/private-mode.svelte.ts', async (importOriginal) => {
  const { FakePrivateMode } = await import('#lib/gallery/private-mode/private-mode.test-helpers.svelte.ts');
  return {
    ...(await importOriginal<typeof import('#lib/gallery/private-mode/private-mode.svelte.ts')>()),
    privateMode: new FakePrivateMode(),
  };
});

const setPrivate = vi.hoisted(() => vi.fn());
const setAssetPrivate = vi.hoisted(() => vi.fn());
vi.mock('#lib/gallery/private-mode/mark-private.ts', () => ({ setPrivate, setAssetPrivate }));

const fake = privateMode as unknown as FakePrivateMode;
const items = () =>
  page
    .getByRole('menuitem')
    .elements()
    .map((element) => element.textContent?.trim());
const mine = (overrides = {}) => factory.timelineAsset({ ownerId: 'me', ...overrides });

describe('private-mode menu items', () => {
  beforeEach(() => {
    authManager.setUser(factory.user({ id: 'me' }));
    authManager.setPreferences(factory.preferences());
    setPrivate.mockReset();
    // setPrivate returns the ids it changed; the selection menu hands them to `onMarked`.
    setPrivate.mockResolvedValue([]);
    setAssetPrivate.mockReset();
  });

  afterEach(() => {
    assetMultiSelectManager.clear();
    resetAuth();
  });

  describe('selection menu', () => {
    it('offers "Mark as private" on my own photos while private mode is on and locked', async () => {
      fake.reset(privateModeState());
      assetMultiSelectManager.selectAssets([mine(), mine()]);
      await render(PrivateMarkMenuItems);

      expect(items()).toEqual(['mark_as_private']);
    });

    it('offers both directions while unlocked on a mixed selection', async () => {
      fake.reset(privateModeState({ unlocked: true }));
      assetMultiSelectManager.selectAssets([mine(), mine({ isPrivate: true })]);
      await render(PrivateMarkMenuItems);

      expect(items()).toEqual(['mark_as_private', 'mark_as_not_private']);
    });

    it('offers only "Mark as not private" on an all-private selection while unlocked', async () => {
      fake.reset(privateModeState({ unlocked: true }));
      assetMultiSelectManager.selectAssets([mine({ isPrivate: true })]);
      await render(PrivateMarkMenuItems);

      expect(items()).toEqual(['mark_as_not_private']);
    });

    it('hides everything when the selection holds someone else’s photo', async () => {
      fake.reset(privateModeState({ unlocked: true }));
      assetMultiSelectManager.selectAssets([mine(), factory.timelineAsset({ ownerId: 'partner' })]);
      await render(PrivateMarkMenuItems);

      expect(items()).toEqual([]);
    });

    it('hides everything while private mode is off or the server is older', async () => {
      for (const state of [privateModeState({ enabled: false }), undefined]) {
        fake.reset(state);
        assetMultiSelectManager.selectAssets([mine()]);
        const { unmount } = await render(PrivateMarkMenuItems);
        expect(items()).toEqual([]);
        await unmount();
      }
    });

    it('marks the selection and hands the undo callback on', async () => {
      fake.reset(privateModeState());
      const onUndo = vi.fn();
      const selected = [mine(), mine()];
      assetMultiSelectManager.selectAssets(selected);
      setPrivate.mockResolvedValue(selected.map(({ id }) => id));
      await render(PrivateMarkMenuItems, { onUndo });

      await page.getByRole('menuitem', { name: 'mark_as_private' }).click();

      expect(setPrivate).toHaveBeenCalledWith(expect.arrayContaining(selected), true, { onUndo });
      await expect.poll(() => assetMultiSelectManager.selectionActive).toBe(false);
    });
  });

  describe('photo menu', () => {
    it('offers "Mark as private" with its hint on my own photo', async () => {
      fake.reset(privateModeState());
      await render(PrivateViewerMenuItems, { asset: factory.asset({ ownerId: 'me' }) });

      expect(items()).toEqual([expect.stringContaining('mark_as_private')]);
      await expect.element(page.getByText('private_mode_hidden_while_locked')).toBeVisible();
    });

    it('offers "Mark as not private" on a private photo while unlocked', async () => {
      fake.reset(privateModeState({ unlocked: true }));
      await render(PrivateViewerMenuItems, { asset: { ...factory.asset({ ownerId: 'me' }), isPrivate: true } });

      expect(items()).toEqual(['mark_as_not_private']);
    });

    it('offers nothing on someone else’s photo, in the Locked Folder, or with private mode off', async () => {
      const cases = [
        { state: privateModeState(), asset: factory.asset({ ownerId: 'partner' }) },
        { state: privateModeState(), asset: factory.asset({ ownerId: 'me', visibility: AssetVisibility.Locked }) },
        { state: privateModeState({ enabled: false }), asset: factory.asset({ ownerId: 'me' }) },
        { state: undefined, asset: factory.asset({ ownerId: 'me' }) },
      ];
      for (const { state, asset } of cases) {
        fake.reset(state);
        const { unmount } = await render(PrivateViewerMenuItems, { asset });
        expect(items()).toEqual([]);
        await unmount();
      }
    });
  });

  // An album or person page opened by its URL has no top bar, so no lock ring starts the state: each of these must.
  it('starts loading the state itself, on a page with no lock ring', async () => {
    const asset = { ...factory.asset({ ownerId: 'me' }), isPrivate: true };
    const cases = [
      () => render(PrivateBadge, { asset: mine({ isPrivate: true }) }),
      () => render(PrivateDetailRow, { asset }),
      () => render(PrivateMarkMenuItems),
      () => render(PrivateViewerMenuItems, { asset }),
    ];
    for (const show of cases) {
      fake.reset();
      const { unmount } = await show();
      expect(fake.load).toHaveBeenCalled();
      await unmount();
    }
  });

  describe('badge and info panel', () => {
    it('shows the badge on a private photo only while unlocked', async () => {
      fake.reset(privateModeState({ unlocked: true }));
      const { unmount } = await render(PrivateBadge, { asset: mine({ isPrivate: true }) });
      await expect.element(page.getByTestId('private-badge')).toHaveTextContent('private_mode_badge');
      await unmount();

      fake.reset(privateModeState());
      const { container } = await render(PrivateBadge, { asset: mine({ isPrivate: true }) });
      expect(container.querySelector('[data-testid="private-badge"]')).toBeNull();
    });

    it("sits above the owner's name an album shows in the same corner", async () => {
      fake.reset(privateModeState({ unlocked: true }));
      const { unmount } = await render(PrivateBadge, { asset: mine({ isPrivate: true }) });
      await expect.element(page.getByTestId('private-badge')).toHaveClass('bottom-2');
      await unmount();

      await render(PrivateBadge, { asset: mine({ isPrivate: true }), aboveOwnerName: true });
      await expect.element(page.getByTestId('private-badge')).toHaveClass('bottom-8');
    });

    it('says "Marked private" on my private photo', async () => {
      fake.reset(privateModeState({ unlocked: true }));
      await render(PrivateDetailRow, { asset: { ...factory.asset({ ownerId: 'me' }), isPrivate: true } });
      await expect.element(page.getByTestId('private-detail-row')).toHaveTextContent('private_mode_marked_private');
    });
  });
});
