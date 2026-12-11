import { vitest } from 'vitest';
import { SearchService } from 'src/services/search.service.js';
import { authStub } from 'test/fixtures/auth.stub.js';
import { ServiceMocks, newTestService } from 'test/utils.js';

// Upstream removed `total` (immich-33591), `facets` and `albums` (immich-33988) from the search response.
// Installed Gallery apps (up to v5.11.1) and stock Immich apps at the base version decode all three as
// required, so a response without them fails every search in those apps.
describe(`${SearchService.name} (Gallery)`, () => {
  let sut: SearchService;
  let mocks: ServiceMocks;

  beforeEach(() => {
    ({ sut, mocks } = newTestService(SearchService));
    mocks.partner.getAll.mockResolvedValue([]);
    vitest.spyOn(sut, 'resolveViewerScope').mockResolvedValue({ visibility: 'not-locked' });
  });

  it('keeps the fields installed apps decode as required', async () => {
    mocks.search.searchMetadata.mockResolvedValue({ hasNextPage: false, items: [] });

    const result = await sut.searchMetadata(authStub.user1, { size: 250 });

    expect(result.albums).toEqual({ total: 0, count: 0, items: [], facets: [] });
    expect(result.assets).toMatchObject({ total: 0, count: 0, facets: [] });
  });
});
