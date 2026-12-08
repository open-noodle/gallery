import TestWrapper from '#lib/components/TestWrapper.svelte';
import { sdkMock } from '#lib/gallery/__mocks__/sdk.mock.ts';
import { SharedSpaceRole, type SharedSpaceMemberResponseDto, type SharedSpaceResponseDto } from '@immich/sdk';
import type { Component } from 'svelte';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { render } from 'vitest-browser-svelte';
import { page, userEvent } from 'vitest/browser';
import SettingsPage from './+page.svelte';

const { mockAuthManager, invalidateAllMock } = vi.hoisted(() => ({
  mockAuthManager: { user: { id: 'u1', isAdmin: false } },
  invalidateAllMock: vi.fn().mockResolvedValue(undefined),
}));
vi.mock('#lib/managers/auth-manager.svelte.js', () => ({ authManager: mockAuthManager }));
vi.mock('$app/navigation', async () => ({
  ...(await import('#test/unit/mocks/app-navigation.ts')),
  invalidateAll: invalidateAllMock,
}));
// The permission rows use @immich/ui's <Select>, whose real listbox is portalled and opened through
// pointer gestures: the Members tab's stub stands in for it (see space-members-page.spec.ts).
vi.mock('@immich/ui', async (importOriginal) => {
  const original = await importOriginal<typeof import('@immich/ui')>();
  const { default: MockSelect } = await import('../members/mock-select.test-wrapper.svelte');
  return { ...original, Select: MockSelect, modalManager: { show: vi.fn(), showDialog: vi.fn() } };
});

const management = (o: Partial<NonNullable<SharedSpaceResponseDto['memberManagement']>> = {}) => ({
  editorsCanAddMembers: null,
  editorsCanChangeRoles: null,
  serverEditorsCanAddMembers: false,
  serverEditorsCanChangeRoles: false,
  canAddMembers: true,
  canChangeRoles: true,
  ...o,
});
const space = (o: Partial<SharedSpaceResponseDto> = {}): SharedSpaceResponseDto =>
  ({ id: 's1', name: 'Trip', color: 'primary', memberManagement: management(), ...o }) as never;
const member = (role: SharedSpaceRole): SharedSpaceMemberResponseDto =>
  ({
    userId: 'u1',
    role,
    name: 'Me',
    email: 'me@x.io',
    showInTimeline: true,
    sharePersonMetadata: true,
    shareFavorites: false,
  }) as never;

type PageProps = {
  data: { space: SharedSpaceResponseDto; members: SharedSpaceMemberResponseDto[]; linkedAlbums: never[] };
};

function renderPage(role: SharedSpaceRole, spaceOverrides: Partial<SharedSpaceResponseDto> = {}) {
  const props: PageProps = { data: { space: space(spaceOverrides), members: [member(role)], linkedAlbums: [] } };
  return render(TestWrapper as Component<{ component: typeof SettingsPage; componentProps: PageProps }>, {
    component: SettingsPage,
    componentProps: props,
  });
}

const sections = () =>
  page
    .getByTestId(/^space-settings-/)
    .elements()
    .map((element) => element.dataset.testid);
const withPets = { faceRecognitionEnabled: true, hasPets: true, petsEnabled: false };

describe('Space Settings tab', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    sdkMock.updateSpace.mockResolvedValue(undefined as never);
  });

  it('gives a viewer only their own preferences', async () => {
    await renderPage(SharedSpaceRole.Viewer, withPets);

    await expect.element(page.getByTestId('space-settings-preferences')).toBeInTheDocument();
    expect(sections()).toEqual(['space-settings-preferences']);
  });

  it("gives an editor the Space's details, then their preferences", async () => {
    await renderPage(SharedSpaceRole.Editor, withPets);

    await expect.element(page.getByTestId('space-settings-details')).toBeInTheDocument();
    expect(sections()).toEqual(['space-settings-details', 'space-settings-preferences']);
  });

  it('gives the owner every section, preferences last', async () => {
    await renderPage(SharedSpaceRole.Owner, withPets);

    await expect.element(page.getByTestId('space-settings-details')).toBeInTheDocument();
    expect(sections()).toEqual([
      'space-settings-details',
      'space-settings-people',
      'space-settings-permissions',
      'space-settings-preferences',
    ]);
  });

  describe('pets', () => {
    it('offers Show pets only when face recognition is on and the space has pets', async () => {
      await renderPage(SharedSpaceRole.Owner, { faceRecognitionEnabled: true, hasPets: false });
      await expect.element(page.getByTestId('space-settings-details')).toBeInTheDocument();
      await expect.element(page.getByTestId('space-settings-people')).not.toBeInTheDocument();
    });

    it('shows the pets and revalidates', async () => {
      await renderPage(SharedSpaceRole.Owner, withPets);

      await userEvent.click(page.getByRole('switch', { name: 'spaces_show_pets' }));

      await vi.waitFor(() =>
        expect(sdkMock.updateSpace).toHaveBeenCalledWith({ id: 's1', sharedSpaceUpdateDto: { petsEnabled: true } }),
      );
      await vi.waitFor(() => expect(invalidateAllMock).toHaveBeenCalled());
    });

    it('turns the switch back when the change fails', async () => {
      sdkMock.updateSpace.mockRejectedValue(new Error('offline'));
      await renderPage(SharedSpaceRole.Owner, withPets);

      await userEvent.click(page.getByRole('switch', { name: 'spaces_show_pets' }));

      await vi.waitFor(() => expect(sdkMock.updateSpace).toHaveBeenCalled());
      await expect.element(page.getByRole('switch', { name: 'spaces_show_pets' })).not.toBeChecked();
    });
  });

  describe('permissions', () => {
    it('labels each rule with the server default', async () => {
      await renderPage(SharedSpaceRole.Owner);

      const selects = page.getByTestId('member-permission-settings').getByTestId('role-select').all();
      expect(selects).toHaveLength(2);
      for (const select of selects) {
        await expect
          .element(select.getByRole('button').first())
          .toHaveTextContent('spaces_member_permission_server_default_off');
      }
    });

    it('has no Permissions section on an older server that sends no memberManagement', async () => {
      await renderPage(SharedSpaceRole.Owner, { memberManagement: undefined });

      await expect.element(page.getByTestId('space-settings-details')).toBeInTheDocument();
      await expect.element(page.getByTestId('space-settings-permissions')).not.toBeInTheDocument();
    });

    it('saves a changed rule through updateSpace and revalidates', async () => {
      await renderPage(SharedSpaceRole.Owner);

      const settings = page.getByTestId('member-permission-settings');
      await userEvent.click(settings.getByTestId('role-option-on').elements()[0]);

      await vi.waitFor(() =>
        expect(sdkMock.updateSpace).toHaveBeenCalledWith({
          id: 's1',
          sharedSpaceUpdateDto: { editorsCanAddMembers: true },
        }),
      );
      await vi.waitFor(() => expect(invalidateAllMock).toHaveBeenCalled());
    });
  });
});
