import { load } from './+page.ts';

vi.mock('#lib/utils/auth.ts', () => ({ authenticate: vi.fn() }));

it('has a title that can be translated', async () => {
  const { meta } = (await load({ url: new URL('http://localhost/admin/storage-migration') } as never)) as {
    meta: { title: string };
  };
  expect(meta.title).toBe('admin.storage_migration');
});
