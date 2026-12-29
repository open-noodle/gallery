import {
  attachSpacePersonFace,
  createSpacePerson,
  deleteSpacePerson,
  getSpaceAssetFaces,
  type SharedSpacePersonResponseDto,
  type SpaceAssetFaceResponseDto,
} from '@immich/sdk';
import { expect } from 'vitest';
import { moveSpacePersonFaces } from './move-space-person-faces.ts';

vi.mock('@immich/sdk', async (orig) => ({
  ...(await orig<typeof import('@immich/sdk')>()),
  attachSpacePersonFace: vi.fn(),
  createSpacePerson: vi.fn(),
  deleteSpacePerson: vi.fn(),
  getSpaceAssetFaces: vi.fn(),
}));

const face = (id: string, spacePersonId: string | null) => ({ id, spacePersonId }) as SpaceAssetFaceResponseDto;

describe('moveSpacePersonFaces', () => {
  const right = { id: 'right' };
  const move = (to: { id: string } | { name: string }) =>
    moveSpacePersonFaces({ spaceId: 'space', personId: 'wrong', assetIds: ['photo-1', 'photo-2', 'photo-3'], to });
  const facesOf = (faces: Record<string, SpaceAssetFaceResponseDto[] | Error>) =>
    vi.mocked(getSpaceAssetFaces).mockImplementation(({ assetId }) => {
      const answer = faces[assetId];
      return answer instanceof Error ? Promise.reject(answer) : Promise.resolve(answer);
    });
  const attached = () =>
    vi.mocked(attachSpacePersonFace).mock.calls.map(([{ personId, assetFaceId }]) => [personId, assetFaceId]);

  beforeEach(() => {
    vi.resetAllMocks();
    vi.mocked(createSpacePerson).mockResolvedValue({ id: 'new' } as SharedSpacePersonResponseDto);
  });

  it('moves every face the person has on each photo, and nobody else', async () => {
    facesOf({
      'photo-1': [face('a', 'wrong'), face('b', 'somebody'), face('c', null)],
      // The person twice on one photo.
      'photo-2': [face('d', 'wrong'), face('e', 'wrong')],
      'photo-3': [face('f', 'wrong')],
    });

    await expect(move(right)).resolves.toEqual({ movedIds: ['photo-1', 'photo-2', 'photo-3'], error: undefined });

    expect(attached()).toEqual([
      ['right', 'a'],
      ['right', 'd'],
      ['right', 'e'],
      ['right', 'f'],
    ]);
    expect(createSpacePerson).not.toHaveBeenCalled();
    expect(deleteSpacePerson).not.toHaveBeenCalled();
  });

  it('does not count a photo without a face of the person', async () => {
    facesOf({ 'photo-1': [face('a', 'wrong')], 'photo-2': [], 'photo-3': [face('c', 'somebody')] });

    await expect(move(right)).resolves.toEqual({ movedIds: ['photo-1'], error: undefined });
  });

  it('goes on after a photo that fails and reports what moved', async () => {
    const error = new Error('gone');
    facesOf({ 'photo-1': [face('a', 'wrong')], 'photo-2': error, 'photo-3': [face('c', 'wrong')] });

    await expect(move(right)).resolves.toEqual({ movedIds: ['photo-1', 'photo-3'], error });
  });

  it('does not count a photo when only one of its two faces moved', async () => {
    const error = new Error('failed');
    facesOf({ 'photo-1': [face('a', 'wrong'), face('b', 'wrong')], 'photo-2': [], 'photo-3': [] });
    vi.mocked(attachSpacePersonFace).mockResolvedValueOnce({ acted: true }).mockRejectedValueOnce(error);

    await expect(move({ name: 'Sam' })).resolves.toEqual({ movedIds: [], error });

    // Sam has one face now, so stays.
    expect(deleteSpacePerson).not.toHaveBeenCalled();
  });

  it('creates somebody new once, without a face, and moves the faces to them', async () => {
    facesOf({ 'photo-1': [face('a', 'wrong')], 'photo-2': [face('b', 'wrong')], 'photo-3': [face('c', 'wrong')] });

    await move({ name: 'Sam' });

    expect(vi.mocked(createSpacePerson).mock.calls).toEqual([
      [{ id: 'space', sharedSpacePersonCreateDto: { name: 'Sam' } }],
    ]);
    expect(attached()).toEqual([
      ['new', 'a'],
      ['new', 'b'],
      ['new', 'c'],
    ]);
    expect(deleteSpacePerson).not.toHaveBeenCalled();
  });

  it('removes the new person again when no face moved to them', async () => {
    facesOf({ 'photo-1': [], 'photo-2': [], 'photo-3': [] });

    await expect(move({ name: 'Sam' })).resolves.toEqual({ movedIds: [], error: undefined });

    expect(deleteSpacePerson).toHaveBeenCalledWith({ id: 'space', personId: 'new' });
  });

  it('touches no photo when the new person cannot be created', async () => {
    vi.mocked(createSpacePerson).mockRejectedValue(new Error('no'));

    await expect(move({ name: 'Sam' })).rejects.toThrow('no');

    expect(getSpaceAssetFaces).not.toHaveBeenCalled();
  });
});
