import DetailPanelPeople from '#lib/components/asset-viewer/DetailPanelPeople.svelte';
import { faceNaming } from '#lib/gallery/asset-viewer/face-naming.svelte.ts';
import { queryClient } from '#lib/queries/client.ts';
import { factory } from '#test/unit/factories.ts';
import { renderWithTooltips } from '#test/unit/helpers.ts';
import {
  AssetTypeEnum,
  type AssetFaceResponseDto,
  type PersonResponseDto,
  type SpaceAssetFaceResponseDto,
} from '@immich/sdk';
import { page, userEvent } from 'vitest/browser';

const { authManager, getSpaceAssetFaces } = vi.hoisted(() => ({
  authManager: {
    authenticated: true,
    user: { id: 'owner-1' },
    isSharedLink: false,
    params: {},
    preferences: { tags: { enabled: true } },
  },
  getSpaceAssetFaces: vi.fn(),
}));

vi.mock('#lib/managers/auth-manager.svelte.ts', () => ({ authManager }));
vi.mock('#lib/utils/people-utils.ts', async (importOriginal) => ({
  ...(await importOriginal<typeof import('#lib/utils/people-utils.ts')>()),
  zoomImageToBase64: vi.fn().mockResolvedValue(null),
}));
vi.mock('@immich/sdk', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@immich/sdk')>()),
  getSpaceAssetFaces,
}));

const person = (id: string, name = '', extra: Partial<PersonResponseDto> & { spacePersonId?: string } = {}) =>
  ({ id, name, birthDate: null, thumbnailPath: '', isHidden: false, ...extra }) as PersonResponseDto;

const face = (id: string, of: PersonResponseDto | null = null, size = 10) =>
  ({
    id,
    person: of,
    imageWidth: 1000,
    imageHeight: 1000,
    boundingBoxX1: 0,
    boundingBoxY1: 0,
    boundingBoxX2: size,
    boundingBoxY2: size,
  }) as AssetFaceResponseDto;

const spaceFace = (id: string, spacePersonId: string | null = null) =>
  ({ id, spacePersonId }) as SpaceAssetFaceResponseDto;

type Viewer = { isOwner?: boolean; canEditSpacePeople?: boolean; spaceId?: string };

const renderPeople = (assetFaces: AssetFaceResponseDto[], viewer: Viewer, people: PersonResponseDto[] = []) =>
  renderWithTooltips(DetailPanelPeople, {
    asset: factory.asset({ id: 'asset-1', ownerId: 'owner-1', type: AssetTypeEnum.Image, people }),
    assetFaces,
    isOwner: false,
    previousRoute: '/photos',
    ...viewer,
  });

const ungrouped = page.getByTestId('ungrouped-face');
const addPersonName = page.getByTestId('add-person-name');
const settle = () => new Promise((resolve) => setTimeout(resolve, 50));

describe('"Add a name" in the People row', () => {
  beforeEach(() => {
    queryClient.clear();
    authManager.isSharedLink = false;
    getSpaceAssetFaces.mockReset().mockResolvedValue([spaceFace('free'), spaceFace('of-unnamed', 'sp-1')]);
    faceNaming.clear();
    faceNaming.expandedAssetId = undefined;
  });

  const unnamed = person('person-1', '', { spacePersonId: 'sp-1' });
  const faces = [face('free'), face('of-unnamed', unnamed)];
  const editorView: Viewer = { canEditSpacePeople: true, spaceId: 'space-1' };

  describe.each([
    { who: 'the owner', viewer: { isOwner: true }, sharedLink: false, offered: true },
    { who: 'the owner in a space', viewer: { isOwner: true, spaceId: 'space-1' }, sharedLink: false, offered: true },
    { who: 'a space editor', viewer: editorView, sharedLink: false, offered: true },
    { who: 'a space viewer', viewer: { spaceId: 'space-1' }, sharedLink: false, offered: false },
    { who: 'an album or partner viewer', viewer: {}, sharedLink: false, offered: false },
    { who: 'a shared link', viewer: {}, sharedLink: true, offered: false },
    { who: 'the owner on their own shared link', viewer: { isOwner: true }, sharedLink: true, offered: false },
  ])('$who', ({ viewer, sharedLink, offered }) => {
    it(offered ? 'can name an ungrouped face and an unnamed person' : 'sees neither', async () => {
      authManager.isSharedLink = sharedLink;
      await renderPeople(faces, viewer, [unnamed]);

      if (offered) {
        await expect.element(ungrouped).toBeInTheDocument();
        await expect.element(addPersonName).toBeInTheDocument();
      } else {
        await settle();
        expect(ungrouped.query()).toBeNull();
        expect(addPersonName.query()).toBeNull();
      }
      // The space's own list is for its editors; asking for it as anybody else would only be refused.
      expect(getSpaceAssetFaces).toHaveBeenCalledTimes(viewer === editorView ? 1 : 0);
    });
  });

  it('leaves out a face whose person the space hides, which reaches an editor without its person', async () => {
    getSpaceAssetFaces.mockResolvedValue([spaceFace('free')]);
    await renderPeople([face('free'), face('hidden-in-space')], editorView);

    await expect.element(ungrouped).toHaveLength(1);
    await userEvent.click(ungrouped);
    expect(faceNaming.target).toMatchObject({ kind: 'face', face: { id: 'free' } });
  });

  it('does not list a face as ungrouped when an album already names it for the editor', async () => {
    getSpaceAssetFaces.mockResolvedValue([spaceFace('free'), spaceFace('named-by-album')]);
    await renderPeople([face('free'), face('named-by-album', person('person-2', 'Ann'))], editorView);

    await expect.element(ungrouped).toHaveLength(1);
  });

  it('keeps hidden people hidden, and offers no name for them once shown', async () => {
    const { assetViewerManager } = await import('#lib/managers/asset-viewer-manager.svelte.ts');
    await renderPeople([face('of-hidden', person('person-3', '', { isHidden: true }))], { isOwner: true });
    expect(page.getByRole('link').query()).toBeNull();

    assetViewerManager.toggleHiddenPeople();
    await expect.element(page.getByRole('link').first()).toBeInTheDocument();
    expect(addPersonName.query()).toBeNull();
    expect(ungrouped.query()).toBeNull();
    assetViewerManager.hideHiddenPeople();
  });

  it('offers no name for a person who has one, or whom the space has no profile for', async () => {
    getSpaceAssetFaces.mockResolvedValue([]);
    await renderPeople([], editorView, [person('person-4', 'Ann', { spacePersonId: 'sp-4' }), person('person-5')]);
    await settle();

    expect(addPersonName.query()).toBeNull();
  });

  it('shows the six biggest faces of a crowd, and the rest on demand', async () => {
    const crowd = Array.from({ length: 20 }, (_, index) => face(`face-${index}`, null, 10 + index));
    await renderPeople(crowd, { isOwner: true });

    await expect.element(ungrouped).toHaveLength(6);
    await userEvent.click(ungrouped.first());
    expect(faceNaming.target).toMatchObject({ face: { id: 'face-19' } });

    await userEvent.click(page.getByRole('button', { name: 'filter_show_more' }));
    await expect.element(ungrouped).toHaveLength(20);
    await expect.element(page.getByRole('button', { name: 'show_less' })).toHaveAttribute('aria-expanded', 'true');

    await userEvent.click(page.getByRole('button', { name: 'show_less' }));
    await expect.element(ungrouped).toHaveLength(6);
  });

  it('opens the picker from the keyboard, and gives the focus back when it is cancelled', async () => {
    const { assetViewerManager } = await import('#lib/managers/asset-viewer-manager.svelte.ts');
    const view = await renderPeople([face('a', null, 20), face('b', null, 10)], { isOwner: true });
    (ungrouped.nth(1).element() as HTMLElement).focus();
    await userEvent.keyboard('{Enter}');

    expect(assetViewerManager.isEditFacesPanelOpen).toBe(true);
    expect(faceNaming.target).toMatchObject({ kind: 'face', assetId: 'asset-1', face: { id: 'b' } });

    await view.unmount();
    faceNaming.close('cancelled');
    expect(assetViewerManager.isEditFacesPanelOpen).toBe(false);

    await renderPeople([face('a', null, 20), face('b', null, 10)], { isOwner: true });
    await expect.element(ungrouped.nth(1)).toHaveFocus();
    expect(assetViewerManager.highlightedFaces).toEqual([]);
  });

  it('moves the focus to the next face once one is named, without lighting it up in the photo', async () => {
    const { assetViewerManager } = await import('#lib/managers/asset-viewer-manager.svelte.ts');
    const view = await renderPeople([face('a', null, 20), face('b', null, 10)], { isOwner: true });
    await userEvent.click(ungrouped.first());
    await view.unmount();
    faceNaming.close('saved');

    await renderPeople([face('a', person('ann', 'Ann'), 20), face('b', null, 10)], { isOwner: true });
    await expect.element(ungrouped).toHaveLength(1);
    await expect.element(ungrouped).toHaveFocus();
    expect(assetViewerManager.highlightedFaces).toEqual([]);
  });

  it('shrinks "Add a name" with the four-column grid of more than six people', async () => {
    const people = Array.from({ length: 7 }, (_, index) => person(`person-${index}`));
    const faces = [face('free'), ...people.map((of, index) => face(`face-${index}`, of))];
    await renderPeople(faces, { isOwner: true });

    await expect.element(ungrouped.getByText('add_a_name')).toHaveClass('text-xs');
    await expect.element(addPersonName.first()).toHaveClass('text-xs');
  });
});
