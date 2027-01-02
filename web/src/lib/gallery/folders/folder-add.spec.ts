import type { PickerCollection } from '#lib/components/shared-components/collection-selection/collection-selection-utils.ts';
import { FOLDER_ADD_BATCH_SIZE, addFolderToCollections } from './folder-add.ts';

const { mockAddToAlbum, mockAddToSpace } = vi.hoisted(() => ({ mockAddToAlbum: vi.fn(), mockAddToSpace: vi.fn() }));
vi.mock('#lib/gallery/album/album-add.js', () => ({ addAssetsToAlbumWithOutcome: mockAddToAlbum }));
vi.mock('#lib/services/space.service.js', () => ({ addAssetsToSpace: mockAddToSpace }));
vi.mock('#lib/managers/auth-manager.svelte.js', () => ({ authManager: { user: { id: 'me' } } }));

const album = { kind: 'album', id: 'a1', name: 'Trip' } as unknown as PickerCollection;
const space = {
  kind: 'space',
  id: 's1',
  name: 'Family',
  space: { id: 's1', members: [] },
} as unknown as PickerCollection;
const ids = (count: number) => Array.from({ length: count }, (_, index) => `id-${index}`);

describe('addFolderToCollections', () => {
  beforeEach(() => {
    vi.resetAllMocks();
  });

  it('counts what an album added, already had and refused', async () => {
    mockAddToAlbum.mockResolvedValue({ ok: true, addedIds: ['a', 'b'], deniedIds: ['c'] });

    await expect(addFolderToCollections([album], ['a', 'b', 'c', 'd'], [])).resolves.toEqual([
      { collection: album, added: 2, alreadyThere: 1, refused: 1, failed: 0 },
    ]);
    expect(mockAddToAlbum).toHaveBeenCalledWith('a1', ['a', 'b', 'c', 'd'], { notify: false });
  });

  it('sends a space only the shareable assets and reports the others as refused', async () => {
    mockAddToSpace.mockResolvedValue(true);

    await expect(addFolderToCollections([space], ['a', 'b', 'c'], ['a'])).resolves.toEqual([
      { collection: space, added: 1, alreadyThere: 0, refused: 2, failed: 0 },
    ]);
    expect(mockAddToSpace).toHaveBeenCalledExactlyOnceWith('s1', ['a'], expect.objectContaining({ notify: false }));
  });

  it('sends a space nothing when it would refuse everything', async () => {
    await expect(addFolderToCollections([space], ['a', 'b'], [])).resolves.toEqual([
      { collection: space, added: 0, alreadyThere: 0, refused: 2, failed: 0 },
    ]);
    expect(mockAddToSpace).not.toHaveBeenCalled();
  });

  it('splits a large folder and accounts for the part a failure left out', async () => {
    const assetIds = ids(FOLDER_ADD_BATCH_SIZE * 2 + 5);
    mockAddToAlbum
      .mockImplementationOnce((_, batch: string[]) => Promise.resolve({ ok: true, addedIds: batch, deniedIds: [] }))
      .mockResolvedValueOnce({ ok: false, addedIds: [], deniedIds: [] });
    mockAddToSpace.mockResolvedValue(true);

    const [inAlbum, inSpace] = await addFolderToCollections([album, space], assetIds, assetIds);

    expect(inAlbum).toMatchObject({ added: FOLDER_ADD_BATCH_SIZE, failed: FOLDER_ADD_BATCH_SIZE + 5 });
    expect(mockAddToAlbum).toHaveBeenCalledTimes(2);
    expect(inSpace).toMatchObject({ added: assetIds.length, failed: 0 });
    expect(mockAddToSpace.mock.calls.map(([, batch]) => batch.length)).toEqual([
      FOLDER_ADD_BATCH_SIZE,
      FOLDER_ADD_BATCH_SIZE,
      5,
    ]);
  });
});
