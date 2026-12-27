import FaceNamePanel from '#lib/gallery/asset-viewer/FaceNamePanel.svelte';
import { faceNaming, type NamingTarget } from '#lib/gallery/asset-viewer/face-naming.svelte.ts';
import { renderInViewerSpace } from '#lib/gallery/viewer-space.test-helpers.ts';
import { assetViewerManager } from '#lib/managers/asset-viewer-manager.svelte.ts';
import { factory } from '#test/unit/factories.ts';
import { AssetTypeEnum, type AssetFaceResponseDto, type PersonResponseDto } from '@immich/sdk';
import { modalManager } from '@immich/ui';
import { page, userEvent } from 'vitest/browser';

const { sdk, refreshAssetPeople, offerVideoFaceCombine, handleError } = vi.hoisted(() => ({
  sdk: {
    getAllPeople: vi.fn(),
    searchPerson: vi.fn(),
    createPerson: vi.fn(),
    updatePerson: vi.fn(),
    reassignFacesById: vi.fn(),
    getSpacePeople: vi.fn(),
    createSpacePerson: vi.fn(),
    updateSpacePerson: vi.fn(),
    attachSpacePersonFace: vi.fn(),
    mergeSpacePeople: vi.fn(),
  },
  refreshAssetPeople: vi.fn(),
  offerVideoFaceCombine: vi.fn(),
  handleError: vi.fn(),
}));

vi.mock('#lib/managers/auth-manager.svelte.ts', () => ({
  authManager: { authenticated: true, user: { id: 'me' }, isSharedLink: false, params: {} },
}));
vi.mock('@immich/sdk', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@immich/sdk')>()),
  ...sdk,
}));
vi.mock('#lib/utils/refresh-asset-people.ts', () => ({ refreshAssetPeople }));
vi.mock('#lib/utils/handle-error.ts', () => ({ handleError }));
vi.mock('#lib/gallery/asset-viewer/video-face-combine-offer.ts', () => ({ offerVideoFaceCombine }));
vi.mock('#lib/gallery/asset-viewer/VideoFaceSightings.svelte', async () => {
  const { default: MockComponent } = await import('#lib/gallery/__mocks__/noop-component.svelte');
  return { default: MockComponent };
});
vi.mock('#lib/utils/people-utils.ts', async (importOriginal) => ({
  ...(await importOriginal<typeof import('#lib/utils/people-utils.ts')>()),
  zoomImageToBase64: vi.fn().mockResolvedValue(null),
}));

const person = (id: string, name = '', extra = {}) =>
  ({ id, name, birthDate: null, thumbnailPath: '', isHidden: false, ...extra }) as PersonResponseDto;
const face = { id: 'face-1', person: null } as unknown as AssetFaceResponseDto;
const faceTarget: NamingTarget = { kind: 'face', assetId: 'asset-1', face };
const personTarget: NamingTarget = {
  kind: 'person',
  assetId: 'asset-1',
  person: person('person-1', '', { spacePersonId: 'sp-1' }),
  face,
};

const open = async (as: 'owner' | 'editor', target: NamingTarget, type = AssetTypeEnum.Image) => {
  faceNaming.open(target);
  const asset = factory.asset({ id: 'asset-1', ownerId: as === 'owner' ? 'me' : 'someone', canEdit: true, type });
  return await renderInViewerSpace(
    FaceNamePanel,
    { asset, target: faceNaming.target! },
    as === 'editor' ? { spaceId: 'space-1' } : {},
  );
};

const typeName = async (name: string, button: 'create_person' | 'save') => {
  await userEvent.fill(page.getByPlaceholder('search_people'), name);
  await userEvent.click(page.getByRole('button', { name: button }));
};
const pickAnn = () => userEvent.click(page.getByTestId('person-picker-grid').getByText('Ann'));
const saved = () => vi.waitFor(() => expect(faceNaming.target).toBeUndefined());
const settle = () => new Promise((resolve) => setTimeout(resolve, 50));

describe('FaceNamePanel', () => {
  beforeEach(() => {
    vi.restoreAllMocks();
    for (const mock of [...Object.values(sdk), refreshAssetPeople, offerVideoFaceCombine, handleError]) {
      mock.mockReset().mockResolvedValue(undefined);
    }
    sdk.getAllPeople.mockResolvedValue({ people: [person('person-1'), person('ann', 'Ann')] });
    sdk.searchPerson.mockResolvedValue([]);
    sdk.createPerson.mockResolvedValue(person('new', 'Zoe'));
    sdk.updatePerson.mockResolvedValue(person('person-1', 'Zoe'));
    sdk.reassignFacesById.mockResolvedValue(person('ann', 'Ann'));
    sdk.getSpacePeople.mockResolvedValue([person('sp-1'), person('sp-ann', 'Ann')]);
    sdk.createSpacePerson.mockResolvedValue(person('sp-new', 'Zoe'));
  });

  afterEach(() => faceNaming.close('cancelled'));

  describe('for the owner', () => {
    it('creates one person for a typed name, gives them the face, and refreshes the panel', async () => {
      await open('owner', faceTarget);
      await typeName(' Zoe ', 'create_person');
      await saved();

      expect(sdk.createPerson.mock.calls).toEqual([[{ personCreateDto: { name: 'Zoe' } }]]);
      expect(sdk.reassignFacesById.mock.calls).toEqual([[{ id: 'new', faceDto: { id: 'face-1' } }]]);
      expect(refreshAssetPeople).toHaveBeenCalledExactlyOnceWith('asset-1', undefined);
      expect(assetViewerManager.isEditFacesPanelOpen).toBe(false);
    });

    it('gives the face to a person picked from the list', async () => {
      await open('owner', faceTarget, AssetTypeEnum.Video);
      await pickAnn();
      await saved();

      expect(sdk.createPerson).not.toHaveBeenCalled();
      expect(sdk.reassignFacesById).toHaveBeenCalledExactlyOnceWith({ id: 'ann', faceDto: { id: 'face-1' } });
      expect(offerVideoFaceCombine).toHaveBeenCalledExactlyOnceWith({
        assetId: 'asset-1',
        assetType: AssetTypeEnum.Video,
        personIds: ['ann'],
      });
    });

    it('offers no way to create a person without a name', async () => {
      await open('owner', faceTarget);
      await expect.element(page.getByRole('button', { name: 'create_person' })).toBeDisabled();
      expect(page.getByRole('button', { name: 'create_new_person' }).query()).toBeNull();
    });

    it('renames an unnamed person rather than moving one face', async () => {
      await open('owner', personTarget);
      await typeName('Zoe', 'save');
      await saved();

      expect(sdk.updatePerson).toHaveBeenCalledExactlyOnceWith({ id: 'person-1', personUpdateDto: { name: 'Zoe' } });
      expect(sdk.reassignFacesById).not.toHaveBeenCalled();
    });

    it('asks before merging an unnamed person into the one picked, and stays open when declined', async () => {
      const show = vi.spyOn(modalManager, 'show').mockResolvedValue(undefined as never);
      await open('owner', personTarget);
      await pickAnn();
      await vi.waitFor(() => expect(show).toHaveBeenCalledTimes(1));
      await settle();
      expect(faceNaming.target).toBeDefined();
      expect(sdk.updatePerson).not.toHaveBeenCalled();
      expect(refreshAssetPeople).not.toHaveBeenCalled();

      show.mockResolvedValue([person('person-1'), person('ann', 'Ann')] as never);
      await pickAnn();
      await saved();
      expect(refreshAssetPeople).toHaveBeenCalledTimes(1);
    });

    it.each([
      { answer: 'yes', merged: [person('person-1'), person('ann', 'Ann')], renames: 0 },
      { answer: 'no', merged: undefined, renames: 1 },
    ])(
      'offers a merge for a name somebody has, and on "$answer" renames $renames time(s)',
      async ({ merged, renames }) => {
        vi.spyOn(modalManager, 'show').mockResolvedValue(merged as never);
        sdk.searchPerson.mockResolvedValue([person('ann', 'Ann')]);
        await open('owner', personTarget);
        await typeName('ann', 'save');
        await saved();

        expect(modalManager.show).toHaveBeenCalledTimes(1);
        expect(sdk.updatePerson).toHaveBeenCalledTimes(renames);
      },
    );

    it('stays open and says so when saving fails', async () => {
      sdk.reassignFacesById.mockRejectedValue(new Error('refused'));
      await open('owner', faceTarget);
      await pickAnn();
      await vi.waitFor(() => expect(handleError).toHaveBeenCalledTimes(1));
      await settle();

      expect(faceNaming.target).toBeDefined();
      expect(refreshAssetPeople).not.toHaveBeenCalled();
    });
  });

  describe('for a space editor', () => {
    afterEach(() => {
      for (const ownerOnly of [sdk.createPerson, sdk.updatePerson, sdk.reassignFacesById, sdk.getAllPeople]) {
        expect(ownerOnly).not.toHaveBeenCalled();
      }
    });

    it('creates a person of the space on the face', async () => {
      await open('editor', faceTarget);
      await typeName('Zoe', 'create_person');
      await saved();

      expect(sdk.createSpacePerson).toHaveBeenCalledExactlyOnceWith({
        id: 'space-1',
        sharedSpacePersonCreateDto: { name: 'Zoe', assetFaceId: 'face-1' },
      });
      expect(refreshAssetPeople).toHaveBeenCalledExactlyOnceWith('asset-1', 'space-1');
    });

    it('gives the face to a person of the space', async () => {
      await open('editor', faceTarget);
      await pickAnn();
      await saved();

      expect(sdk.attachSpacePersonFace).toHaveBeenCalledExactlyOnceWith({
        id: 'space-1',
        personId: 'sp-ann',
        assetFaceId: 'face-1',
      });
    });

    it('renames an unnamed person in the space', async () => {
      await open('editor', personTarget);
      await typeName('Zoe', 'save');
      await saved();

      expect(sdk.updateSpacePerson).toHaveBeenCalledExactlyOnceWith({
        id: 'space-1',
        personId: 'sp-1',
        sharedSpacePersonUpdateDto: { name: 'Zoe' },
      });
    });

    it('asks before merging an unnamed person into the one picked', async () => {
      vi.spyOn(modalManager, 'showDialog').mockResolvedValue(true as never);
      await open('editor', personTarget);
      await pickAnn();
      await saved();

      expect(sdk.mergeSpacePeople).toHaveBeenCalledExactlyOnceWith({
        id: 'space-1',
        personId: 'sp-ann',
        sharedSpacePersonMergeDto: { ids: ['sp-1'] },
      });
    });
  });

  it('closes on Escape, inside the search field and outside it', async () => {
    const view = await open('owner', faceTarget);
    await expect.element(page.getByPlaceholder('search_people')).toHaveFocus();
    await userEvent.keyboard('{Escape}');
    await saved();
    await view.unmount();

    await open('owner', faceTarget);
    (page.getByRole('button', { name: 'back' }).element() as HTMLElement).focus();
    await userEvent.keyboard('{Escape}');
    await saved();
  });

  it('lights up the face in the photo while it is being named', async () => {
    const view = await open('owner', faceTarget);
    expect(assetViewerManager.highlightedFaces).toMatchObject([{ id: 'face-1' }]);
    await view.unmount();
    expect(assetViewerManager.highlightedFaces).toEqual([]);
  });

  it('closes when the viewer moves to another asset', async () => {
    const view = await open('owner', faceTarget);
    await view.rerender({
      componentProps: { asset: factory.asset({ id: 'asset-2', ownerId: 'me' }), target: faceNaming.target! },
    });
    await saved();
  });
});
