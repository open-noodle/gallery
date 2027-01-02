import { queryClient } from '#lib/queries/client.ts';
import { Route } from '#lib/route.ts';
import { load } from './+page.ts';

vi.mock('#lib/utils/auth.ts', () => ({ authenticate: vi.fn() }));
vi.mock('#lib/utils/i18n.ts', () => ({ getFormatter: () => Promise.resolve((key: string) => key) }));

const query = vi.spyOn(queryClient, 'query');
const open = () => load({ url: new URL('http://localhost/private') } as Parameters<typeof load>[0]);
const toPhotos = expect.objectContaining({ status: 307, location: Route.photos() });

describe('the private photos page', () => {
  it('opens while private mode is on', async () => {
    query.mockResolvedValue({ enabled: true });
    await expect(open()).resolves.toEqual({ meta: { title: 'private_photos' } });
  });

  it('sends to the photos page while private mode is off', async () => {
    query.mockResolvedValue({ enabled: false });
    await expect(open()).rejects.toEqual(toPhotos);
  });

  it('sends to the photos page on a server without private mode', async () => {
    query.mockRejectedValue(new Error('Not Found'));
    await expect(open()).rejects.toEqual(toPhotos);
  });
});
