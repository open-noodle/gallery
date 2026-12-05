import { sdkMock } from '#lib/gallery/__mocks__/sdk.mock.ts';
import { SharedSpaceRole, type SharedSpaceMemberResponseDto, type SharedSpaceResponseDto } from '@immich/sdk';
import { modalManager } from '@immich/ui';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { render } from 'vitest-browser-svelte';
import { page, userEvent } from 'vitest/browser';
import SpaceMemberSettings from './space-member-settings.svelte';

const { invalidateAllMock, invalidateSpacesMock } = vi.hoisted(() => ({
  invalidateAllMock: vi.fn().mockResolvedValue(undefined),
  invalidateSpacesMock: vi.fn().mockResolvedValue(undefined),
}));

vi.mock('$app/navigation', async () => ({
  ...(await import('#test/unit/mocks/app-navigation.ts')),
  invalidateAll: invalidateAllMock,
}));
vi.mock('#lib/gallery/spaces/space.query.ts', () => ({ invalidateSpaces: invalidateSpacesMock }));
vi.mock('@immich/ui', async (importOriginal) => {
  const original = await importOriginal<typeof import('@immich/ui')>();
  return { ...original, modalManager: { show: vi.fn(), showDialog: vi.fn() } };
});

const space = { id: 's1', name: 'Trip' } as SharedSpaceResponseDto;
const member = (o: Partial<SharedSpaceMemberResponseDto> = {}) =>
  ({
    userId: 'u1',
    role: SharedSpaceRole.Viewer,
    showInTimeline: true,
    sharePersonMetadata: true,
    shareFavorites: false,
    ...o,
  }) as SharedSpaceMemberResponseDto;

// svelte-i18n returns raw keys in unit tests: each switch is found by its title key.
const toggle = (title: string) => page.getByRole('switch', { name: title });

describe('SpaceMemberSettings', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    sdkMock.updateMemberTimeline.mockResolvedValue(undefined as never);
    sdkMock.updateMemberPreferences.mockResolvedValue(undefined as never);
  });

  it("shows the member's three switches with their current state", async () => {
    await render(SpaceMemberSettings, { space, member: member({ shareFavorites: true, sharePersonMetadata: false }) });

    await expect.element(toggle('spaces_show_on_timeline')).toBeChecked();
    await expect.element(toggle('spaces_share_person_metadata')).not.toBeChecked();
    await expect.element(toggle('spaces_share_favorites')).toBeChecked();
  });

  // #1041 regression guard: the space-level switch must not reuse the album kebab's "my timeline" keys.
  it('uses its own key, not the album "my timeline" one', async () => {
    await render(SpaceMemberSettings, { space, member: member() });

    await expect.element(page.getByText('spaces_show_on_timeline', { exact: true })).toBeInTheDocument();
    await expect.element(page.getByText('space_albums_hide_from_my_timeline')).not.toBeInTheDocument();
  });

  describe('timeline', () => {
    it('hides the space after the confirmation, with the counts, and revalidates', async () => {
      sdkMock.getTimelineHidePreview.mockResolvedValue({ hiddenAssetCount: 3, retainedAssetCount: 56_417 });
      vi.mocked(modalManager.show).mockResolvedValue(true as never);
      await render(SpaceMemberSettings, { space, member: member() });

      await userEvent.click(toggle('spaces_show_on_timeline'));

      await vi.waitFor(() => expect(sdkMock.getTimelineHidePreview).toHaveBeenCalledWith({ id: 's1' }));
      expect(modalManager.show).toHaveBeenCalledWith(
        expect.anything(),
        expect.objectContaining({ spaceName: 'Trip', count: 3, retainedCount: 56_417 }),
      );
      await vi.waitFor(() =>
        expect(sdkMock.updateMemberTimeline).toHaveBeenCalledWith({
          id: 's1',
          sharedSpaceMemberTimelineDto: { showInTimeline: false },
        }),
      );
      await vi.waitFor(() => expect(invalidateAllMock).toHaveBeenCalled());
      expect(invalidateSpacesMock).toHaveBeenCalled();
    });

    it('writes nothing and turns the switch back on when the confirmation is dismissed', async () => {
      sdkMock.getTimelineHidePreview.mockResolvedValue({ hiddenAssetCount: 12, retainedAssetCount: 0 });
      vi.mocked(modalManager.show).mockResolvedValue(false as never);
      await render(SpaceMemberSettings, { space, member: member() });

      await userEvent.click(toggle('spaces_show_on_timeline'));

      await vi.waitFor(() => expect(modalManager.show).toHaveBeenCalled());
      await expect.element(toggle('spaces_show_on_timeline')).toBeChecked();
      expect(sdkMock.updateMemberTimeline).not.toHaveBeenCalled();
    });

    it('shows the space again without a confirmation', async () => {
      await render(SpaceMemberSettings, { space, member: member({ showInTimeline: false }) });

      await userEvent.click(toggle('spaces_show_on_timeline'));

      await vi.waitFor(() =>
        expect(sdkMock.updateMemberTimeline).toHaveBeenCalledWith({
          id: 's1',
          sharedSpaceMemberTimelineDto: { showInTimeline: true },
        }),
      );
      expect(modalManager.show).not.toHaveBeenCalled();
    });
  });

  describe('sharing', () => {
    it('stops sharing person names', async () => {
      await render(SpaceMemberSettings, { space, member: member() });

      await userEvent.click(toggle('spaces_share_person_metadata'));

      await vi.waitFor(() =>
        expect(sdkMock.updateMemberPreferences).toHaveBeenCalledWith({
          id: 's1',
          sharedSpaceMemberPreferencesDto: { sharePersonMetadata: false },
        }),
      );
      await vi.waitFor(() => expect(invalidateAllMock).toHaveBeenCalled());
    });

    it('shares my favorites (off by default)', async () => {
      await render(SpaceMemberSettings, { space, member: member({ shareFavorites: undefined }) });
      await expect.element(toggle('spaces_share_favorites')).not.toBeChecked();

      await userEvent.click(toggle('spaces_share_favorites'));

      await vi.waitFor(() =>
        expect(sdkMock.updateMemberPreferences).toHaveBeenCalledWith({
          id: 's1',
          sharedSpaceMemberPreferencesDto: { shareFavorites: true },
        }),
      );
    });

    it('turns the switch back when the change fails', async () => {
      sdkMock.updateMemberPreferences.mockRejectedValue(new Error('offline'));
      await render(SpaceMemberSettings, { space, member: member() });

      await userEvent.click(toggle('spaces_share_favorites'));

      await vi.waitFor(() => expect(sdkMock.updateMemberPreferences).toHaveBeenCalled());
      await expect.element(toggle('spaces_share_favorites')).not.toBeChecked();
    });
  });
});
