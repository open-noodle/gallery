import { resolveRemovableTagIds } from 'src/gallery/utils/removable-tag-ids.js';
import { newAccessRepositoryMock } from 'test/repositories/access.repository.mock.js';
import { factory } from 'test/small.factory.js';

// specs/2026-12-12-tag-remove-own-on-others-photo-design.md: the tags on an asset the caller owns, and only those.
describe('resolveRemovableTagIds', () => {
  const tags = [{ id: 'tag-b' }, { id: 'tag-a' }, { id: 'tag-c' }];

  it('makes no query for an asset without tags', async () => {
    const access = newAccessRepositoryMock();

    await expect(resolveRemovableTagIds(access as any, factory.auth(), [])).resolves.toEqual([]);
    await expect(resolveRemovableTagIds(access as any, factory.auth(), undefined)).resolves.toEqual([]);
    expect(access.tag.checkOwnerAccess).not.toHaveBeenCalled();
  });

  it("returns only the caller's own tags, in the order of the asset's tags", async () => {
    const access = newAccessRepositoryMock();
    access.tag.checkOwnerAccess.mockResolvedValue(new Set(['tag-c', 'tag-b']));

    await expect(resolveRemovableTagIds(access as any, factory.auth(), tags)).resolves.toEqual(['tag-b', 'tag-c']);
  });

  it("asks the tag owner check with the caller's id and the asset's tag ids", async () => {
    const access = newAccessRepositoryMock();
    const auth = factory.auth();

    await resolveRemovableTagIds(access as any, auth, tags);

    expect(access.tag.checkOwnerAccess).toHaveBeenCalledExactlyOnceWith(
      auth.user.id,
      new Set(['tag-b', 'tag-a', 'tag-c']),
    );
  });

  it("gives the asset's owner only their own tags, too", async () => {
    const access = newAccessRepositoryMock();
    access.tag.checkOwnerAccess.mockResolvedValue(new Set(['tag-a']));

    await expect(resolveRemovableTagIds(access as any, factory.auth(), tags)).resolves.toEqual(['tag-a']);
  });

  it('is empty when the caller owns none of the tags', async () => {
    const access = newAccessRepositoryMock();

    await expect(resolveRemovableTagIds(access as any, factory.auth(), tags)).resolves.toEqual([]);
  });
});
