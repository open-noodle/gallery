import FaceNamePanel from '#lib/gallery/asset-viewer/FaceNamePanel.svelte';
import { faceNaming, type NamingTarget } from '#lib/gallery/asset-viewer/face-naming.svelte.ts';
import { renderInViewerSpace } from '#lib/gallery/viewer-space.test-helpers.ts';
import { assetViewerManager } from '#lib/managers/asset-viewer-manager.svelte.ts';
import { factory } from '#test/unit/factories.ts';
import { AssetTypeEnum, type AssetFaceResponseDto, type PersonResponseDto } from '@immich/sdk';
import { modalManager } from '@immich/ui';
import { tick } from 'svelte';
import { page, userEvent } from 'vitest/browser';

const { sdk, refreshAssetPeople, offerVideoFaceCombine, handleError } = vi.hoisted(() => ({
  sdk: {
    getAllPeople: vi.fn(),
    searchPerson: vi.fn(),
    createPerson: vi.fn(),
    deletePerson: vi.fn(),
    mergePersonLegacy: vi.fn(),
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
const answerQuestion = (button: 'yes' | 'no') =>
  userEvent.click(page.getByRole('button', { name: button, exact: true }));
const question = page.getByText('are_these_the_same_person');
/** Every write the panel can make, so a backed-out question is known to have saved nothing. */
const expectNothingSaved = () => {
  for (const name of [
    'createPerson',
    'updatePerson',
    'reassignFacesById',
    'mergePersonLegacy',
    'createSpacePerson',
    'updateSpacePerson',
    'attachSpacePersonFace',
    'mergeSpacePeople',
  ] as const) {
    expect(sdk[name], name).not.toHaveBeenCalled();
  }
};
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
    sdk.createSpacePerson.mockImplementation(({ sharedSpacePersonCreateDto: { name } }) =>
      Promise.resolve(person('sp-new', name)),
    );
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

    it('gives the face to the person who already has the typed name, after asking', async () => {
      sdk.searchPerson.mockResolvedValue([person('ann', 'Ann')]);
      await open('owner', faceTarget);
      await typeName('ann', 'create_person');
      await expect.element(question).toBeInTheDocument();
      expectNothingSaved();
      await answerQuestion('yes');
      await saved();

      expect(sdk.createPerson).not.toHaveBeenCalled();
      expect(sdk.reassignFacesById).toHaveBeenCalledExactlyOnceWith({ id: 'ann', faceDto: { id: 'face-1' } });
    });

    it('creates a second person with the same name only when told they are not the same', async () => {
      sdk.searchPerson.mockResolvedValue([person('ann', 'Ann')]);
      await open('owner', faceTarget);
      await typeName('Ann', 'create_person');
      await answerQuestion('no');
      await saved();

      expect(sdk.createPerson).toHaveBeenCalledExactlyOnceWith({ personCreateDto: { name: 'Ann' } });
      expect(sdk.reassignFacesById).toHaveBeenCalledExactlyOnceWith({ id: 'new', faceDto: { id: 'face-1' } });
    });

    it('does not ask about somebody whose name only contains the typed one', async () => {
      sdk.searchPerson.mockResolvedValue([person('anna', 'Anna')]);
      await open('owner', faceTarget);
      await typeName('Ann', 'create_person');
      await saved();
      expect(sdk.createPerson).toHaveBeenCalledTimes(1);
    });

    it('merges an unnamed person into the one who has the typed name, after asking', async () => {
      sdk.searchPerson.mockResolvedValue([person('ann', 'Ann')]);
      await open('owner', personTarget);
      await typeName('ann', 'save');
      await answerQuestion('yes');
      await saved();

      expect(sdk.mergePersonLegacy).toHaveBeenCalledExactlyOnceWith({
        id: 'ann',
        mergePersonDto: { ids: ['person-1'] },
      });
      // Back can still open a photo of the person who is gone.
      expect(JSON.parse(sessionStorage.getItem('gallery-merged-people')!)).toMatchObject({ 'person-1': 'ann' });
      expect(sdk.updatePerson).not.toHaveBeenCalled();
    });

    it('renames an unnamed person who is not the one with the typed name', async () => {
      sdk.searchPerson.mockResolvedValue([person('ann', 'Ann')]);
      await open('owner', personTarget);
      await typeName('ann', 'save');
      await answerQuestion('no');
      await saved();

      expect(sdk.mergePersonLegacy).not.toHaveBeenCalled();
      expect(sdk.updatePerson).toHaveBeenCalledExactlyOnceWith({ id: 'person-1', personUpdateDto: { name: 'ann' } });
    });

    describe('when the face cannot be given to the person just created', () => {
      const failOnce = async () => {
        sdk.reassignFacesById.mockRejectedValueOnce(new Error('refused'));
        await open('owner', faceTarget);
        await typeName('Zoe', 'create_person');
        await vi.waitFor(() => expect(handleError).toHaveBeenCalledTimes(1));
        await expect.element(page.getByRole('button', { name: 'create_person' })).toBeEnabled();
      };
      const retry = async (name: string) => {
        await typeName(name, 'create_person');
        await saved();
      };

      it('deletes that person, and a retry creates one again', async () => {
        await failOnce();
        expect(sdk.deletePerson).toHaveBeenCalledExactlyOnceWith({ id: 'new', personDeleteDto: {} });
        expect(faceNaming.target).toBeDefined();

        sdk.createPerson.mockResolvedValue(person('new-2', 'Zoe'));
        await retry('Zoe');
        expect(sdk.deletePerson).toHaveBeenCalledTimes(1);
        expect(sdk.reassignFacesById).toHaveBeenLastCalledWith({ id: 'new-2', faceDto: { id: 'face-1' } });
      });

      it('uses that person for the retry when they could not be deleted either', async () => {
        sdk.deletePerson.mockRejectedValueOnce(new Error('offline'));
        await failOnce();

        await retry('Zoe');
        expect(sdk.createPerson).toHaveBeenCalledTimes(1);
        expect(sdk.reassignFacesById).toHaveBeenLastCalledWith({ id: 'new', faceDto: { id: 'face-1' } });
      });

      it('deletes them before a retry with another name', async () => {
        sdk.deletePerson.mockRejectedValueOnce(new Error('offline'));
        await failOnce();

        sdk.createPerson.mockResolvedValue(person('new-2', 'Yan'));
        await retry('Yan');
        expect(sdk.deletePerson.mock.calls).toEqual([
          [{ id: 'new', personDeleteDto: {} }],
          [{ id: 'new', personDeleteDto: {} }],
        ]);
        expect(sdk.reassignFacesById).toHaveBeenLastCalledWith({ id: 'new-2', faceDto: { id: 'face-1' } });
      });
    });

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

    it.each([
      { answer: 'yes', target: faceTarget, button: 'create_person', writes: 'attachSpacePersonFace' },
      { answer: 'no', target: faceTarget, button: 'create_person', writes: 'createSpacePerson' },
      { answer: 'yes', target: personTarget, button: 'save', writes: 'mergeSpacePeople' },
      { answer: 'no', target: personTarget, button: 'save', writes: 'updateSpacePerson' },
    ] as const)(
      'asks when the space has the name typed for a $target.kind, and on "$answer" calls only $writes',
      async ({ answer, target, button, writes }) => {
        await open('editor', target);
        await typeName('ann', button);
        await expect.element(question).toBeInTheDocument();
        expectNothingSaved();
        await answerQuestion(answer);
        await saved();

        for (const name of [
          'attachSpacePersonFace',
          'createSpacePerson',
          'mergeSpacePeople',
          'updateSpacePerson',
        ] as const) {
          expect(sdk[name], name).toHaveBeenCalledTimes(name === writes ? 1 : 0);
        }
      },
    );
  });

  describe.each([
    { as: 'owner', target: faceTarget, button: 'create_person' },
    { as: 'owner', target: personTarget, button: 'save' },
    { as: 'editor', target: faceTarget, button: 'create_person' },
    { as: 'editor', target: personTarget, button: 'save' },
  ] as const)('a name somebody has, typed by the $as for a $target.kind', ({ as, target, button }) => {
    it.each(['Escape', 'close button'])(
      'saves nothing and keeps the picker when %s closes the question',
      async (how) => {
        sdk.searchPerson.mockResolvedValue([person('ann', 'Ann')]);
        await open(as, target);
        await typeName('Ann', button);
        await expect.element(question).toBeInTheDocument();
        await (how === 'Escape'
          ? userEvent.keyboard('{Escape}')
          : userEvent.click(page.getByRole('dialog').getByRole('button', { name: 'close', exact: false })));
        await vi.waitFor(() => expect(question.query()).toBeNull());
        await settle();

        expectNothingSaved();
        expect(faceNaming.target).toBeDefined();
        expect(handleError).not.toHaveBeenCalled();
        await expect.element(page.getByRole('button', { name: button })).toBeEnabled();
      },
    );
  });

  it('ignores Escape while a save is running', async () => {
    const creating = Promise.withResolvers<PersonResponseDto>();
    sdk.createPerson.mockReturnValue(creating.promise);
    await open('owner', faceTarget);
    await typeName('Zoe', 'create_person');
    await vi.waitFor(() => expect(sdk.createPerson).toHaveBeenCalled());
    await userEvent.keyboard('{Escape}');
    await tick();
    expect(faceNaming.target).toBeDefined();

    creating.resolve(person('new', 'Zoe'));
    await saved();
    expect(refreshAssetPeople).toHaveBeenCalledTimes(1);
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
