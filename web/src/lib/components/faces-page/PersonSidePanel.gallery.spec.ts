import QueryTestWrapper from '#lib/gallery/components/query-test-wrapper.svelte';
import { eventManager } from '#lib/managers/event-manager.svelte.ts';
import { queryClient } from '#lib/queries/client.ts';
import { AssetTypeEnum, type AssetFaceResponseDto } from '@immich/sdk';
import type { Component, ComponentProps } from 'svelte';
import { expect } from 'vitest';
import { render } from 'vitest-browser-svelte';
import { page, userEvent } from 'vitest/browser';
import PersonSidePanel from './PersonSidePanel.svelte';

const {
  getFacesMock,
  deleteFaceMock,
  showDialogMock,
  setAssetIdMock,
  zoomImageToBase64Mock,
  createPersonMock,
  reassignFacesByIdMock,
  loadOwnedPickerPeopleMock,
  searchOwnedPickerPeopleMock,
} = vi.hoisted(() => ({
  createPersonMock: vi.fn(),
  reassignFacesByIdMock: vi.fn(),
  loadOwnedPickerPeopleMock: vi.fn(),
  searchOwnedPickerPeopleMock: vi.fn(),
  getFacesMock: vi.fn(),
  deleteFaceMock: vi.fn(),
  showDialogMock: vi.fn(),
  setAssetIdMock: vi.fn(),
  zoomImageToBase64Mock: vi.fn(),
}));

vi.mock('@immich/sdk', async (importOriginal) => {
  const actual = (await importOriginal()) as Record<string, unknown>;
  return {
    ...actual,
    getFaces: (...args: unknown[]) => getFacesMock(...args),
    deleteFace: (...args: unknown[]) => deleteFaceMock(...args),
    createPerson: (...args: unknown[]) => createPersonMock(...args),
    reassignFacesById: (...args: unknown[]) => reassignFacesByIdMock(...args),
  };
});

vi.mock('#lib/gallery/people/owned-picker-people.js', async (importOriginal) => {
  const actual = (await importOriginal()) as Record<string, unknown>;
  return {
    ...actual,
    loadOwnedPickerPeople: loadOwnedPickerPeopleMock,
    searchOwnedPickerPeople: searchOwnedPickerPeopleMock,
  };
});

vi.mock('@immich/ui', async (importOriginal) => {
  const actual = (await importOriginal()) as Record<string, unknown>;
  return {
    ...actual,
    modalManager: { ...(actual.modalManager as object), showDialog: showDialogMock },
  };
});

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
    setAssetId: setAssetIdMock,
  },
}));

const face = (overrides: Partial<AssetFaceResponseDto> = {}): AssetFaceResponseDto =>
  ({
    id: 'face-1',
    boundingBoxX1: 10,
    boundingBoxY1: 10,
    boundingBoxX2: 50,
    boundingBoxY2: 50,
    imageWidth: 1000,
    imageHeight: 1000,
    person: null,
    ...overrides,
  }) as AssetFaceResponseDto;

// The panel reads its faces through a query, so it renders inside the app's query client.
const renderPanel = () =>
  render(
    QueryTestWrapper as Component<{
      component: typeof PersonSidePanel;
      componentProps: ComponentProps<typeof PersonSidePanel>;
    }>,
    {
      component: PersonSidePanel,
      componentProps: {
        assetId: 'asset-1',
        assetType: AssetTypeEnum.Image,
        onClose: vi.fn(),
        onRefresh: vi.fn(),
      },
    },
  );

describe('PersonSidePanel', () => {
  beforeEach(() => {
    queryClient.clear();
    getFacesMock.mockReset();
    deleteFaceMock.mockReset();
    showDialogMock.mockReset();
    setAssetIdMock.mockReset();
    zoomImageToBase64Mock.mockReset();
    zoomImageToBase64Mock.mockResolvedValue(null);
    setAssetIdMock.mockResolvedValue(undefined);
    deleteFaceMock.mockResolvedValue(undefined);
  });

  it('offers the delete control on an unassigned face', async () => {
    getFacesMock.mockResolvedValue([face({ id: 'face-1', person: null })]);

    await renderPanel();

    await expect.element(page.getByRole('button', { name: 'delete_face' })).toBeInTheDocument();
  });

  it('deletes an unassigned face after confirmation, without emitting a person event', async () => {
    getFacesMock.mockResolvedValue([face({ id: 'face-1', person: null })]);
    showDialogMock.mockResolvedValue(true);
    const emitSpy = vi.spyOn(eventManager, 'emit');

    await renderPanel();

    await userEvent.click(page.getByRole('button', { name: 'delete_face' }));

    await vi.waitFor(() =>
      expect(deleteFaceMock).toHaveBeenCalledWith({ id: 'face-1', assetFaceDeleteDto: { force: false } }),
    );
    expect(showDialogMock).toHaveBeenCalledWith(expect.objectContaining({ prompt: 'confirm_delete_unassigned_face' }));
    expect(emitSpy).not.toHaveBeenCalledWith('PersonAssetDelete', expect.anything());
    expect(setAssetIdMock).toHaveBeenCalledWith('asset-1');
    await expect.element(page.getByRole('button', { name: 'delete_face' })).not.toBeInTheDocument();
    emitSpy.mockRestore();
  });

  it('deletes an assigned face after confirmation and emits the person event', async () => {
    const person = { id: 'person-1', name: 'Bob', isHidden: false, updatedAt: '2026-01-01T00:00:00.000Z' };
    getFacesMock.mockResolvedValue([face({ id: 'face-1', person: person as AssetFaceResponseDto['person'] })]);
    showDialogMock.mockResolvedValue(true);
    const emitSpy = vi.spyOn(eventManager, 'emit');

    await renderPanel();

    await userEvent.click(page.getByRole('button', { name: 'delete_face' }));

    await vi.waitFor(() =>
      expect(deleteFaceMock).toHaveBeenCalledWith({ id: 'face-1', assetFaceDeleteDto: { force: false } }),
    );
    expect(emitSpy).toHaveBeenCalledWith('PersonAssetDelete', { id: 'person-1', assetId: 'asset-1' });
    emitSpy.mockRestore();
  });

  it('does not delete when the confirmation is cancelled', async () => {
    getFacesMock.mockResolvedValue([face({ id: 'face-1', person: null })]);
    showDialogMock.mockResolvedValue(false);

    await renderPanel();

    await userEvent.click(page.getByRole('button', { name: 'delete_face' }));

    await vi.waitFor(() => expect(showDialogMock).toHaveBeenCalled());
    expect(deleteFaceMock).not.toHaveBeenCalled();
  });

  describe('creating a named person from the face picker (#1367)', () => {
    beforeEach(() => {
      createPersonMock.mockReset();
      reassignFacesByIdMock.mockReset();
      loadOwnedPickerPeopleMock.mockReset();
      searchOwnedPickerPeopleMock.mockReset();
      loadOwnedPickerPeopleMock.mockResolvedValue([]);
      searchOwnedPickerPeopleMock.mockResolvedValue({ people: [], isComplete: true });
      zoomImageToBase64Mock.mockResolvedValue('data:image/png;base64,AAAA');
      createPersonMock.mockResolvedValue({ id: 'person-new', name: 'Grandma' });
      reassignFacesByIdMock.mockResolvedValue([]);
    });

    const openPicker = async () => {
      getFacesMock.mockResolvedValue([face({ id: 'face-1', person: null })]);
      await renderPanel();
      await userEvent.click(page.getByRole('button', { name: 'select_new_face' }));
    };

    it('keeps "Create person" disabled until a name is typed', async () => {
      await openPicker();

      await expect.element(page.getByTestId('create-named-person')).toBeDisabled();
      await userEvent.fill(page.getByPlaceholder('search_people'), ' '.repeat(3));
      await expect.element(page.getByTestId('create-named-person')).toBeDisabled();
    });

    it('stages the typed name and creates the person with it on Done', async () => {
      await openPicker();

      await userEvent.fill(page.getByPlaceholder('search_people'), '  Grandma ');
      await userEvent.click(page.getByTestId('create-named-person'));

      await expect.element(page.getByTestId('staged-person-name')).toHaveTextContent('Grandma');
      expect(createPersonMock).not.toHaveBeenCalled();

      await userEvent.click(page.getByRole('button', { name: 'done' }));

      await vi.waitFor(() => expect(createPersonMock).toHaveBeenCalledWith({ personCreateDto: { name: 'Grandma' } }));
      await vi.waitFor(() =>
        expect(reassignFacesByIdMock).toHaveBeenCalledWith({ id: 'person-new', faceDto: { id: 'face-1' } }),
      );
    });

    it('still creates an unnamed person from the header "+", as upstream does', async () => {
      await openPicker();

      await userEvent.click(page.getByRole('button', { name: 'create_new_person' }));
      await expect.element(page.getByTestId('staged-person-name')).not.toBeInTheDocument();
      await userEvent.click(page.getByRole('button', { name: 'done' }));

      await vi.waitFor(() => expect(createPersonMock).toHaveBeenCalledWith({ personCreateDto: {} }));
    });

    it('drops the staged name on reset', async () => {
      await openPicker();

      await userEvent.fill(page.getByPlaceholder('search_people'), 'Grandma');
      await userEvent.click(page.getByTestId('create-named-person'));
      await expect.element(page.getByTestId('staged-person-name')).toBeInTheDocument();

      await userEvent.click(page.getByRole('button', { name: 'reset' }));
      await expect.element(page.getByTestId('staged-person-name')).not.toBeInTheDocument();
    });
  });
});
