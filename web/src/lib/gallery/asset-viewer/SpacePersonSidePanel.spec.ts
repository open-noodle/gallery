import { renderWithTooltips } from '#test/unit/helpers.ts';
import { AssetTypeEnum, type SharedSpacePersonResponseDto, type SpaceAssetFaceResponseDto } from '@immich/sdk';
import { expect } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import SpacePersonSidePanel from './SpacePersonSidePanel.svelte';

const {
  getSpaceAssetFacesMock,
  getSpacePeopleMock,
  attachSpacePersonFaceMock,
  createSpacePersonMock,
  detachSpacePersonFaceMock,
  deleteSpaceAssetFaceMock,
  deleteSpacePersonMock,
  zoomImageToBase64Mock,
} = vi.hoisted(() => ({
  getSpaceAssetFacesMock: vi.fn(),
  getSpacePeopleMock: vi.fn(),
  attachSpacePersonFaceMock: vi.fn(),
  createSpacePersonMock: vi.fn(),
  detachSpacePersonFaceMock: vi.fn(),
  deleteSpaceAssetFaceMock: vi.fn(),
  deleteSpacePersonMock: vi.fn(),
  zoomImageToBase64Mock: vi.fn(),
}));

vi.mock('@immich/sdk', async (importOriginal) => {
  const actual = (await importOriginal()) as Record<string, unknown>;
  return {
    ...actual,
    getSpaceAssetFaces: (...args: unknown[]) => getSpaceAssetFacesMock(...args),
    getSpacePeople: (...args: unknown[]) => getSpacePeopleMock(...args),
    attachSpacePersonFace: (...args: unknown[]) => attachSpacePersonFaceMock(...args),
    createSpacePerson: (...args: unknown[]) => createSpacePersonMock(...args),
    detachSpacePersonFace: (...args: unknown[]) => detachSpacePersonFaceMock(...args),
    deleteSpaceAssetFace: (...args: unknown[]) => deleteSpaceAssetFaceMock(...args),
    deleteSpacePerson: (...args: unknown[]) => deleteSpacePersonMock(...args),
    isHttpError: (error: unknown) => typeof (error as { status?: unknown }).status === 'number',
  };
});

// The crop render is not under test here (DetailPanelPeople.spec.ts already pins that behaviour);
// stubbed so every row resolves to a deterministic fallback without needing a real <img>.
vi.mock('#lib/utils/people-utils.js', async (importOriginal) => {
  const actual = (await importOriginal()) as Record<string, unknown>;
  return { ...actual, zoomImageToBase64: zoomImageToBase64Mock };
});

vi.mock('#lib/managers/asset-viewer-manager.svelte.js', () => ({
  assetViewerManager: {
    imgRef: undefined,
    highlightedFaces: [],
    setHighlightedFaces: vi.fn(),
    clearHighlightedFaces: vi.fn(),
  },
}));

const face = (overrides: Partial<SpaceAssetFaceResponseDto> = {}): SpaceAssetFaceResponseDto => ({
  id: 'face-1',
  boundingBoxX1: 10,
  boundingBoxY1: 10,
  boundingBoxX2: 50,
  boundingBoxY2: 50,
  imageWidth: 1000,
  imageHeight: 1000,
  spacePersonId: null,
  spacePersonName: null,
  isEditorDrawn: false,
  ...overrides,
});

const httpError = (status: number) => Object.assign(new Error(`HTTP ${status}`), { status });

const spacePerson = (overrides: Partial<SharedSpacePersonResponseDto> = {}): SharedSpacePersonResponseDto =>
  ({
    id: 'sp-1',
    spaceId: 'space-1',
    name: 'Bob',
    thumbnailPath: '',
    isHidden: false,
    representativeFaceSource: 'auto',
    faceCount: 1,
    assetCount: 1,
    createdAt: '2026-01-01T00:00:00.000Z',
    updatedAt: '2026-01-01T00:00:00.000Z',
    ...overrides,
  }) as SharedSpacePersonResponseDto;

const renderPanel = (props: { onClose?: () => void; onRefresh?: () => void } = {}) =>
  renderWithTooltips(SpacePersonSidePanel, {
    spaceId: 'space-1',
    assetId: 'asset-1',
    assetType: AssetTypeEnum.Image,
    onClose: props.onClose ?? vi.fn(),
    onRefresh: props.onRefresh ?? vi.fn(),
  });

describe('SpacePersonSidePanel', () => {
  beforeEach(() => {
    getSpaceAssetFacesMock.mockReset();
    getSpacePeopleMock.mockReset();
    attachSpacePersonFaceMock.mockReset();
    createSpacePersonMock.mockReset();
    detachSpacePersonFaceMock.mockReset();
    deleteSpaceAssetFaceMock.mockReset();
    deleteSpacePersonMock.mockReset();
    zoomImageToBase64Mock.mockReset();
    zoomImageToBase64Mock.mockResolvedValue(null);

    getSpaceAssetFacesMock.mockResolvedValue([]);
    getSpacePeopleMock.mockResolvedValue([]);
  });

  it('lists the faces on the asset from the space-scoped read', async () => {
    getSpaceAssetFacesMock.mockResolvedValue([
      face({ id: 'face-1', spacePersonId: 'sp-1', spacePersonName: 'Bob' }),
      face({ id: 'face-2' }),
    ]);

    await renderPanel();

    await vi.waitFor(() => expect(getSpaceAssetFacesMock).toHaveBeenCalledWith({ id: 'space-1', assetId: 'asset-1' }));
    await expect.element(page.getByText('Bob')).toBeInTheDocument();
    await expect.element(page.getByText('face_unassigned')).toBeInTheDocument();
  });

  // Field report on #992: an editor opening this panel got a spinner that never resolved. The
  // space-scoped read had returned the same face twice (it was named in a second space too), and a
  // keyed `{#each}` throws `each_key_duplicate` on the repeat — Svelte then abandons the branch
  // swap, leaving the spinner mounted with no error and no way back. The read no longer repeats a
  // face, and this pins that the panel does not go back to depending on that to render at all.
  it('renders one row per face, and no spinner, when the read repeats a face id', async () => {
    getSpaceAssetFacesMock.mockResolvedValue([
      face({ id: 'face-1', spacePersonId: 'sp-1', spacePersonName: 'Bob' }),
      face({ id: 'face-1', spacePersonId: 'sp-2', spacePersonName: 'Bob' }),
      face({ id: 'face-2' }),
    ]);

    await renderPanel();

    await expect.element(page.getByText('Bob')).toBeInTheDocument();
    expect(page.getByText('Bob').elements()).toHaveLength(1);
    await expect.element(page.getByText('face_unassigned')).toBeInTheDocument();
    expect(page.getByTestId('loading-spinner').query()).toBeNull();
  });

  it('F-31: shows an error state and no affordances when the faces request rejects', async () => {
    getSpaceAssetFacesMock.mockRejectedValue(new Error('boom'));

    await renderPanel();

    await expect.element(page.getByTestId('space-person-panel-error')).toBeInTheDocument();
    expect(page.getByRole('button', { name: /select_new_face|unassign_face/ }).elements()).toHaveLength(0);
  });

  it('attaches an existing space person to an unassigned face', async () => {
    getSpaceAssetFacesMock.mockResolvedValue([face({ id: 'face-1' })]);
    getSpacePeopleMock.mockResolvedValue([spacePerson({ id: 'sp-1', name: 'Bob' })]);
    attachSpacePersonFaceMock.mockResolvedValue({ acted: true });
    const onRefresh = vi.fn();

    await renderPanel({ onRefresh });
    await vi.waitFor(() => expect(getSpaceAssetFacesMock).toHaveBeenCalled());

    await page.getByRole('button', { name: 'select_new_face' }).click();
    await vi.waitFor(() => expect(getSpacePeopleMock).toHaveBeenCalledWith({ id: 'space-1', withHidden: false }));

    await page.getByRole('button', { name: /Bob/ }).click();

    await vi.waitFor(() =>
      expect(attachSpacePersonFaceMock).toHaveBeenCalledWith({
        id: 'space-1',
        personId: 'sp-1',
        assetFaceId: 'face-1',
      }),
    );
    expect(onRefresh).toHaveBeenCalled();
    // The row updates in place to reflect the new attachment.
    await expect.element(page.getByText('Bob')).toBeInTheDocument();
  });

  // The picker focuses its search field on open, and this panel's document-level Escape skips keys
  // typed into a text field. So Escape is caught in the field: it backs out of the picker only,
  // and a second Escape (focus no longer in a field) closes the side panel as before.
  it('backs out of the picker on Escape, then closes the panel on a second Escape', async () => {
    getSpaceAssetFacesMock.mockResolvedValue([face({ id: 'face-1' })]);
    getSpacePeopleMock.mockResolvedValue([spacePerson({ id: 'sp-1', name: 'Bob' })]);
    const onClose = vi.fn();

    await renderPanel({ onClose });
    await vi.waitFor(() => expect(getSpaceAssetFacesMock).toHaveBeenCalled());
    await page.getByRole('button', { name: 'select_new_face' }).click();
    await expect.element(page.getByRole('textbox')).toHaveFocus();

    await userEvent.keyboard('{Escape}');

    await expect.element(page.getByTestId('person-picker-panel')).not.toBeInTheDocument();
    await expect.element(page.getByRole('button', { name: 'select_new_face' })).toBeInTheDocument();
    expect(onClose).not.toHaveBeenCalled();

    await userEvent.keyboard('{Escape}');

    expect(onClose).toHaveBeenCalledOnce();
  });

  // Field report on #992 (pr-992-rc.3): the picker's only text field was the CREATE-person name
  // box, so typing a name filtered nothing and scrolling was the only way to reach anyone in a
  // space with hundreds of people -- which read as "assigning to an existing person is broken".
  // Both siblings of this picker search too: the owner's AssignFaceSidePanel (against the server)
  // and the space-mode FaceEditor (normalizeSearchString over its loaded candidates).
  // The one field now does both, so the name you type either finds the person or creates them.
  it('narrows the candidate list to the typed name', async () => {
    getSpaceAssetFacesMock.mockResolvedValue([face({ id: 'face-1' })]);
    getSpacePeopleMock.mockResolvedValue([
      spacePerson({ id: 'sp-1', name: 'Alejandra' }),
      spacePerson({ id: 'sp-2', name: 'Alexandra' }),
      spacePerson({ id: 'sp-3', name: 'Bob' }),
    ]);

    await renderPanel();
    await vi.waitFor(() => expect(getSpaceAssetFacesMock).toHaveBeenCalled());
    await page.getByRole('button', { name: 'select_new_face' }).click();
    await expect.element(page.getByRole('button', { name: /Alejandra/ })).toBeInTheDocument();

    await userEvent.fill(page.getByRole('textbox'), 'alej');

    await expect.element(page.getByRole('button', { name: /Alejandra/ })).toBeInTheDocument();
    expect(page.getByRole('button', { name: /Alexandra/ }).query()).toBeNull();
    expect(page.getByRole('button', { name: /Bob/ }).query()).toBeNull();
  });

  it('matches candidate names regardless of case and accents', async () => {
    getSpaceAssetFacesMock.mockResolvedValue([face({ id: 'face-1' })]);
    getSpacePeopleMock.mockResolvedValue([
      spacePerson({ id: 'sp-1', name: 'Ángela Groß' }),
      spacePerson({ id: 'sp-2', name: 'Bob' }),
    ]);

    await renderPanel();
    await vi.waitFor(() => expect(getSpaceAssetFacesMock).toHaveBeenCalled());
    await page.getByRole('button', { name: 'select_new_face' }).click();
    await expect.element(page.getByRole('button', { name: /Ángela/ })).toBeInTheDocument();

    await userEvent.fill(page.getByRole('textbox'), 'angela');

    await expect.element(page.getByRole('button', { name: /Ángela/ })).toBeInTheDocument();
    expect(page.getByRole('button', { name: /Bob/ }).query()).toBeNull();
  });

  it('restores the full candidate list when the search is cleared', async () => {
    getSpaceAssetFacesMock.mockResolvedValue([face({ id: 'face-1' })]);
    getSpacePeopleMock.mockResolvedValue([
      spacePerson({ id: 'sp-1', name: 'Alejandra' }),
      spacePerson({ id: 'sp-3', name: 'Bob' }),
    ]);

    await renderPanel();
    await vi.waitFor(() => expect(getSpaceAssetFacesMock).toHaveBeenCalled());
    await page.getByRole('button', { name: 'select_new_face' }).click();
    await expect.element(page.getByRole('button', { name: /Bob/ })).toBeInTheDocument();

    await userEvent.fill(page.getByRole('textbox'), 'alej');
    expect(page.getByRole('button', { name: /Bob/ }).query()).toBeNull();

    await userEvent.clear(page.getByRole('textbox'));

    await expect.element(page.getByRole('button', { name: /Bob/ })).toBeInTheDocument();
    await expect.element(page.getByRole('button', { name: /Alejandra/ })).toBeInTheDocument();
  });

  it('attaches the person picked out of a filtered list', async () => {
    getSpaceAssetFacesMock.mockResolvedValue([face({ id: 'face-1' })]);
    getSpacePeopleMock.mockResolvedValue([
      spacePerson({ id: 'sp-1', name: 'Alejandra' }),
      spacePerson({ id: 'sp-3', name: 'Bob' }),
    ]);
    attachSpacePersonFaceMock.mockResolvedValue({ acted: true });

    await renderPanel();
    await vi.waitFor(() => expect(getSpaceAssetFacesMock).toHaveBeenCalled());
    await page.getByRole('button', { name: 'select_new_face' }).click();
    await expect.element(page.getByRole('button', { name: /Alejandra/ })).toBeInTheDocument();

    await userEvent.fill(page.getByRole('textbox'), 'alej');
    await page.getByRole('button', { name: /Alejandra/ }).click();

    await vi.waitFor(() =>
      expect(attachSpacePersonFaceMock).toHaveBeenCalledWith({
        id: 'space-1',
        personId: 'sp-1',
        assetFaceId: 'face-1',
      }),
    );
  });

  // The attach had no in-flight state at all: a slow PUT left the card sitting there unchanged,
  // which is indistinguishable from a tap that never registered -- and that is exactly how it was
  // reported on #992.
  it('shows the picker as busy while the attach is in flight', async () => {
    getSpaceAssetFacesMock.mockResolvedValue([face({ id: 'face-1' })]);
    getSpacePeopleMock.mockResolvedValue([spacePerson({ id: 'sp-1', name: 'Bob' })]);
    let settleAttach: (value: unknown) => void = () => {};
    attachSpacePersonFaceMock.mockReturnValue(new Promise((resolve) => (settleAttach = resolve)));

    await renderPanel();
    await vi.waitFor(() => expect(getSpaceAssetFacesMock).toHaveBeenCalled());
    await page.getByRole('button', { name: 'select_new_face' }).click();
    await page.getByRole('button', { name: /Bob/ }).click();

    await expect.element(page.getByTestId('loading-spinner')).toBeInTheDocument();
    // And the card is gone with it, so a second impatient tap cannot fire a second attach.
    expect(page.getByRole('button', { name: /Bob/ }).query()).toBeNull();

    settleAttach({ acted: true });

    await vi.waitFor(() => expect(page.getByTestId('loading-spinner').query()).toBeNull());
  });

  it('says so when the typed name matches nobody, rather than showing an empty grid', async () => {
    getSpaceAssetFacesMock.mockResolvedValue([face({ id: 'face-1' })]);
    getSpacePeopleMock.mockResolvedValue([spacePerson({ id: 'sp-1', name: 'Alejandra' })]);

    await renderPanel();
    await vi.waitFor(() => expect(getSpaceAssetFacesMock).toHaveBeenCalled());
    await page.getByRole('button', { name: 'select_new_face' }).click();
    await expect.element(page.getByRole('button', { name: /Alejandra/ })).toBeInTheDocument();

    await userEvent.fill(page.getByRole('textbox'), 'zzz');

    await expect.element(page.getByText('no_people_found')).toBeInTheDocument();
  });

  it('creates a new space person from a face and attaches it in one call', async () => {
    getSpaceAssetFacesMock.mockResolvedValue([face({ id: 'face-1' })]);
    getSpacePeopleMock.mockResolvedValue([]);
    createSpacePersonMock.mockResolvedValue(spacePerson({ id: 'sp-new', name: 'Carol' }));
    const onRefresh = vi.fn();

    await renderPanel({ onRefresh });
    await vi.waitFor(() => expect(getSpaceAssetFacesMock).toHaveBeenCalled());

    await page.getByRole('button', { name: 'select_new_face' }).click();
    await vi.waitFor(() => expect(getSpacePeopleMock).toHaveBeenCalled());

    await userEvent.fill(page.getByRole('textbox'), 'Carol');
    await page.getByRole('button', { name: 'create_person' }).click();

    await vi.waitFor(() =>
      expect(createSpacePersonMock).toHaveBeenCalledWith({
        id: 'space-1',
        sharedSpacePersonCreateDto: { name: 'Carol', assetFaceId: 'face-1' },
      }),
    );
    expect(onRefresh).toHaveBeenCalled();
    await expect.element(page.getByText('Carol')).toBeInTheDocument();
  });

  // From a face of somebody with a name, the server answers with that somebody.
  describe('a new person for a face that belongs to somebody with a name', () => {
    const bob = { id: 'sp-1', name: 'Bob' };

    beforeEach(() => {
      getSpaceAssetFacesMock.mockResolvedValue([face({ id: 'face-1', spacePersonId: 'sp-1', spacePersonName: 'Bob' })]);
      createSpacePersonMock.mockImplementation(({ sharedSpacePersonCreateDto: { name, assetFaceId } }) =>
        Promise.resolve(spacePerson(assetFaceId ? bob : { id: 'sp-new', name })),
      );
      deleteSpacePersonMock.mockResolvedValue(undefined);
    });

    const create = async (name: string) => {
      const onRefresh = vi.fn();
      await renderPanel({ onRefresh });
      await page.getByRole('button', { name: 'select_new_face' }).click();
      await userEvent.fill(page.getByRole('textbox'), name);
      await page.getByRole('button', { name: 'create_person' }).click();
      return onRefresh;
    };

    it('creates the person without the face, then gives it to them', async () => {
      attachSpacePersonFaceMock.mockResolvedValue({ acted: true });

      const onRefresh = await create('Carol');

      await vi.waitFor(() => expect(onRefresh).toHaveBeenCalled());
      expect(createSpacePersonMock).toHaveBeenLastCalledWith({
        id: 'space-1',
        sharedSpacePersonCreateDto: { name: 'Carol' },
      });
      expect(attachSpacePersonFaceMock).toHaveBeenCalledWith({
        id: 'space-1',
        personId: 'sp-new',
        assetFaceId: 'face-1',
      });
      await expect.element(page.getByText('Carol')).toBeInTheDocument();
    });

    it('does not make a second person with the name of the first', async () => {
      const onRefresh = await create('bob');

      await vi.waitFor(() => expect(onRefresh).toHaveBeenCalled());
      expect(createSpacePersonMock).toHaveBeenCalledTimes(1);
      expect(attachSpacePersonFaceMock).not.toHaveBeenCalled();
    });

    it('leaves a pet as it is, as a person created without the face would be a human', async () => {
      createSpacePersonMock.mockResolvedValue(spacePerson({ ...bob, type: 'pet' }));

      const onRefresh = await create('Carol');

      await vi.waitFor(() => expect(onRefresh).toHaveBeenCalled());
      expect(createSpacePersonMock).toHaveBeenCalledTimes(1);
      expect(attachSpacePersonFaceMock).not.toHaveBeenCalled();
    });

    it('takes the new person away again when the server refuses to give them the face', async () => {
      attachSpacePersonFaceMock.mockRejectedValue(httpError(400));

      const onRefresh = await create('Carol');

      await vi.waitFor(() => expect(deleteSpacePersonMock).toHaveBeenCalledWith({ id: 'space-1', personId: 'sp-new' }));
      expect(onRefresh).not.toHaveBeenCalled();
      await expect.element(page.getByText('Bob')).toBeInTheDocument();
    });

    it.each([
      { name: 'the answer is lost', error: new TypeError('Failed to fetch') },
      { name: 'the server breaks', error: httpError(502) },
    ])('keeps the new person when $name, as they may have the face', async ({ error }) => {
      attachSpacePersonFaceMock.mockRejectedValue(error);

      await create('Carol');

      await vi.waitFor(() => expect(attachSpacePersonFaceMock).toHaveBeenCalled());
      await expect.element(page.getByRole('button', { name: 'create_person' })).toBeInTheDocument();
      expect(deleteSpacePersonMock).not.toHaveBeenCalled();
    });
  });

  it('detaches a face from its space person', async () => {
    getSpaceAssetFacesMock.mockResolvedValue([face({ id: 'face-1', spacePersonId: 'sp-1', spacePersonName: 'Bob' })]);
    detachSpacePersonFaceMock.mockResolvedValue(undefined);
    const onRefresh = vi.fn();

    await renderPanel({ onRefresh });
    await expect.element(page.getByText('Bob')).toBeInTheDocument();

    await page.getByRole('button', { name: 'unassign_face' }).click();

    await vi.waitFor(() =>
      expect(detachSpacePersonFaceMock).toHaveBeenCalledWith({
        id: 'space-1',
        personId: 'sp-1',
        assetFaceId: 'face-1',
      }),
    );
    expect(onRefresh).toHaveBeenCalled();
    await expect.element(page.getByText('face_unassigned')).toBeInTheDocument();
  });

  it('never offers the unassign control on a face with no space person', async () => {
    getSpaceAssetFacesMock.mockResolvedValue([face({ id: 'face-1' })]);

    await renderPanel();

    await expect.element(page.getByText('face_unassigned')).toBeInTheDocument();
    expect(page.getByRole('button', { name: 'unassign_face' }).query()).toBeNull();
  });

  // Slice 9, Task 1 (spec §6.6): the delete-box control is the client's only use of
  // `isEditorDrawn` -- it gates deleting the box outright (destroying it for every space that
  // holds it), which is a different, more destructive action than "unassign" (detach from this
  // space's person, box survives).
  it('offers the delete control for a face the editor drew, and deletes it on click', async () => {
    getSpaceAssetFacesMock.mockResolvedValue([
      face({ id: 'face-1', spacePersonId: 'sp-1', spacePersonName: 'Bob', isEditorDrawn: true }),
    ]);
    deleteSpaceAssetFaceMock.mockResolvedValue(undefined);
    const onRefresh = vi.fn();

    await renderPanel({ onRefresh });
    await expect.element(page.getByText('Bob')).toBeInTheDocument();

    await page.getByRole('button', { name: 'delete_face' }).click();

    await vi.waitFor(() =>
      expect(deleteSpaceAssetFaceMock).toHaveBeenCalledWith({ id: 'space-1', assetFaceId: 'face-1' }),
    );
    expect(onRefresh).toHaveBeenCalled();
    // The box is destroyed outright, unlike unassign -- the whole row disappears.
    await expect.element(page.getByText('Bob')).not.toBeInTheDocument();
  });

  it('never offers the delete control on a face the editor did not draw', async () => {
    getSpaceAssetFacesMock.mockResolvedValue([
      face({ id: 'face-1', spacePersonId: 'sp-1', spacePersonName: 'Bob', isEditorDrawn: false }),
    ]);

    await renderPanel();

    await expect.element(page.getByText('Bob')).toBeInTheDocument();
    expect(page.getByRole('button', { name: 'delete_face' }).query()).toBeNull();
  });
});
