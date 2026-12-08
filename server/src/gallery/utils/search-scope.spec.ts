import { assertGallerySearchScope } from 'src/gallery/utils/search-scope.js';
import { AccessRepository } from 'src/repositories/access.repository.js';
import { AuthFactory } from 'test/factories/auth.factory.js';

// The scope checks of the search endpoints (metadata, statistics, random, large assets, smart).
describe(assertGallerySearchScope.name, () => {
  const access = {} as AccessRepository;
  const auth = AuthFactory.create();

  it.each([{ withSharedFavorites: true }, { withSharedFavorites: true, isFavorite: false }])(
    'refuses %o: shared favorites widen the Favorites filter only (specs/2026-12-05-shared-favorites-design.md)',
    async (dto) => {
      await expect(assertGallerySearchScope(access, auth, dto)).rejects.toThrow(
        'withSharedFavorites requires isFavorite=true',
      );
    },
  );

  it('accepts shared favorites with the Favorites filter', async () => {
    await expect(
      assertGallerySearchScope(access, auth, { isFavorite: true, withSharedFavorites: true }),
    ).resolves.toBeUndefined();
  });
});
